import asyncio
from collections.abc import AsyncIterator, Iterator
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from uuid import UUID, uuid4

import httpx
import pytest
import pytest_asyncio
from sqlalchemy import select, text, update
from sqlalchemy.exc import DBAPIError

from app.api import admin as admin_api
from app.auth.models import User
from app.auth.settings import AuthSettings
from app.auth.types import Client
from app.catalogue.models import ProviderCredential, ProviderSecret
from app.catalogue.schemas import Capability
from app.catalogue.secrets import CredentialUnavailable, PostgresSecrets
from app.control.models import AuditEvent, RuntimeConfig
from app.core.config import Settings
from app.core.identifiers import new_uuid7
from app.credits.models import Wallet
from app.credits.service import Credits
from app.credits.wallet import CreditError
from app.live.protocol import LIVE_UNITS
from app.main import create_app
from app.observability.models import TraceSpan
from app.observability.service import record_backend_span
from tests.live_fixtures import MODEL, seed_device, seed_model
from tests.postgres_fixtures import alembic, seed_billing_policy

pytestmark = [pytest.mark.postgres, pytest.mark.asyncio]
ADMIN = "/api/v1/admin"
CONFIG = "/api/v1/config"


@dataclass(frozen=True)
class Account:
    id: UUID
    headers: dict[str, str]


@dataclass(frozen=True)
class Control:
    api: httpx.AsyncClient
    credits: Credits
    user: Account
    admin: Account
    super_admin: Account

    async def settings(self) -> dict:
        response = await self.api.get(f"{ADMIN}/settings", headers=self.super_admin.headers)
        assert response.status_code == 200, response.text
        return response.json()

    async def patch_settings(self, **changes: object) -> httpx.Response:
        current = await self.settings()
        return await self.api.patch(
            f"{ADMIN}/settings",
            headers=self.super_admin.headers,
            json={
                "version": current["version"],
                "reason": "update beta limits",
                "settings": current["settings"] | changes,
            },
        )


@pytest.fixture(scope="module")
def schema(integration_settings: Settings) -> Iterator[Settings]:
    alembic(integration_settings, "downgrade", "base")
    alembic(integration_settings, "upgrade", "head")
    yield integration_settings
    alembic(integration_settings, "downgrade", "base")
    alembic(integration_settings, "upgrade", "head")


@pytest_asyncio.fixture
async def control(schema: Settings, auth_settings: AuthSettings) -> AsyncIterator[Control]:
    settings = schema.model_copy(update={"auth": auth_settings})
    app = create_app(settings)
    async with (
        app.router.lifespan_context(app),
        httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as client,
    ):
        credits = app.state.credits
        await seed_model(credits)
        async with credits.sessions.begin() as db:
            row = await db.get(RuntimeConfig, 1)
            assert row is not None
            original = row.settings
            await seed_billing_policy(
                db, starter=10_000_000, global_cap_usd="10", provider_caps_usd={"gemini": "10"}
            )
        accounts = []
        for role in ("user", "admin", "super_admin"):
            account, _, token = await seed_device(credits, auth_settings)
            async with credits.sessions.begin() as db:
                await db.execute(update(User).where(User.id == account).values(role=role))
            accounts.append(Account(account, {"Authorization": f"Bearer {token}"}))
        yield Control(client, credits, *accounts)
        async with credits.sessions.begin() as db:
            await db.merge(
                RuntimeConfig(
                    id=1,
                    version=0,
                    flags={},
                    settings=original,
                    starter_microcredits=0,
                    starter_expiry_days=None,
                )
            )


async def reserve(control: Control) -> UUID:
    request_id = new_uuid7()
    await control.credits.reserve(
        user_id=control.user.id,
        request_id=request_id,
        model_id=MODEL,
        capability=Capability.LIVE,
        maximum=dict.fromkeys(LIVE_UNITS, 10),
        duration_seconds=60,
    )
    return request_id


async def test_admin_access_and_suspension(control: Control) -> None:
    api, admin, user, super_admin = control.api, control.admin, control.user, control.super_admin
    assert (await api.get(f"{ADMIN}/overview")).status_code == 401
    assert (await api.get(f"{ADMIN}/overview", headers=user.headers)).status_code == 403
    overview = await api.get(f"{ADMIN}/overview", headers=admin.headers)
    assert overview.status_code == 200, overview.text
    assert overview.json()["database_ready"]
    assert (await api.get(f"{ADMIN}/settings", headers=admin.headers)).status_code == 403
    body = {"role": "super_admin", "reason": "test attempted escalation"}
    assert (
        await api.patch(f"{ADMIN}/users/{admin.id}/role", headers=admin.headers, json=body)
    ).status_code == 403
    assert (
        await api.patch(
            f"{ADMIN}/users/{super_admin.id}/role", headers=super_admin.headers, json=body
        )
    ).status_code == 403
    user_search = await api.get(f"{ADMIN}/users", params={"q": str(user.id)}, headers=admin.headers)
    assert [row["id"] for row in user_search.json()] == [str(user.id)]
    held = await reserve(control)
    path = f"{ADMIN}/users/{user.id}/status"
    assert (
        await api.patch(
            path, headers=admin.headers, json={"suspended": True, "reason": "policy violation"}
        )
    ).status_code == 200
    assert (await api.get(CONFIG, headers=user.headers)).status_code == 401
    with pytest.raises(CreditError, match="inactive_user"):
        await control.credits.start(user.id, held)
    assert (
        await api.patch(
            path, headers=admin.headers, json={"suspended": False, "reason": "review complete"}
        )
    ).status_code == 200
    assert (await api.get(CONFIG, headers=user.headers)).status_code == 401
    await control.credits.cancel_before_start(user.id, held)


async def test_adjustment_reconciliation_and_audit_are_atomic(
    control: Control, monkeypatch
) -> None:
    api, admin, user = control.api, control.admin, control.user
    credits = control.credits
    endpoint = f"{ADMIN}/users/{user.id}/credits"
    invalid = await api.post(endpoint, headers=admin.headers, json={"amount_microcredits": 1})
    assert invalid.status_code == 422
    held = await reserve(control)

    async def balance() -> int:
        async with credits.sessions() as db:
            wallet = await db.get(Wallet, user.id)
            return wallet.available

    before = await balance()
    invalid = await api.post(
        endpoint,
        headers=admin.headers,
        json={"amount_microcredits": -before - 1, "reason": "held funds"},
    )
    assert invalid.status_code == 409

    def fail_audit(*args) -> None:
        raise RuntimeError("test audit write failure")

    with monkeypatch.context() as patch:
        patch.setattr(admin_api, "audit", fail_audit)
        failed = await api.post(
            endpoint,
            headers=admin.headers,
            json={"amount_microcredits": 1, "reason": "rolled back"},
        )
        assert failed.status_code == 500
    assert await balance() == before
    for result in await asyncio.gather(
        *[
            api.post(
                endpoint,
                headers=admin.headers,
                json={"amount_microcredits": 11, "reason": "support password=private-canary"},
            )
            for _ in range(2)
        ]
    ):
        assert result.status_code == 204, result.text
    assert await balance() == before + 22

    await credits.start(user.id, held)
    await credits.mark_live_pending(user.id, held)
    usage = {unit.value: 1 for unit in LIVE_UNITS}
    for _ in range(2):
        result = await api.post(
            f"{ADMIN}/usage/{held}/reconcile",
            headers=admin.headers,
            json={"usage": usage, "reason": "verified provider totals"},
        )
        assert result.status_code == 200, result.text
        assert result.json()["charged_microcredits"] == "4"

    audit = await api.get(
        f"{ADMIN}/audit", params={"actor_id": str(admin.id)}, headers=admin.headers
    )
    assert audit.status_code == 200
    records = audit.json()
    assert [entry["action"] for entry in records].count("credit.reconcile") == 1
    assert [entry["action"] for entry in records].count("credit.adjust") == 2
    assert all(entry["target"] == str(user.id) for entry in records)
    assert "private-canary" not in audit.text
    assert "rolled back" not in audit.text
    assert "[REDACTED]" in audit.text

    for command in (
        "UPDATE admin_audit_events SET action = 'forged'",
        "DELETE FROM admin_audit_events",
        "TRUNCATE admin_audit_events",
    ):
        with pytest.raises(DBAPIError, match="append-only"):
            async with credits.sessions.begin() as db:
                await db.execute(text(command))


async def test_remote_settings_apply_to_reservations_and_live_rechecks(control: Control) -> None:
    credits, user, api, super_admin = (
        control.credits,
        control.user,
        control.api,
        control.super_admin,
    )
    already_held = await reserve(control)
    started = await reserve_after_cancel(control, already_held)
    await credits.start(user.id, started)
    assert (await control.patch_settings(global_cap_usd="0")).status_code == 200
    with pytest.raises(CreditError, match="spending_cap"):
        await credits.check_live(user.id, started)
    await credits.mark_live_pending(user.id, started)

    assert (
        await control.patch_settings(global_cap_usd="10", user_requests_per_minute=20)
    ).status_code == 200
    held = await reserve(control)
    assert (await control.patch_settings(user_requests_per_minute=1)).status_code == 200
    with pytest.raises(CreditError, match="rate_limited"):
        await credits.start(user.id, held)
    assert (await control.patch_settings(user_requests_per_minute=20)).status_code == 200
    assert (
        await api.request(
            "DELETE",
            f"{ADMIN}/models/{MODEL}",
            headers=super_admin.headers,
            json={"reason": "maintenance"},
        )
    ).status_code == 204
    with pytest.raises(CreditError, match="model_not_found"):
        await credits.start(user.id, held)
    await credits.cancel_before_start(user.id, held)


async def reserve_after_cancel(control: Control, held: UUID) -> UUID:
    await control.credits.cancel_before_start(control.user.id, held)
    return await reserve(control)


async def test_flags_versioning_and_trace_audit(control: Control) -> None:
    api, user, admin, super_admin = control.api, control.user, control.admin, control.super_admin
    config = (await api.get(CONFIG, headers=user.headers)).json()
    assert config["version"] == 0 and config["flags"]["tracing"]
    assert "global_cap_usd" not in config
    invalid_settings = await control.patch_settings(history_retention_days=0)
    assert invalid_settings.status_code == 422
    trace_id = uuid4()
    ingest = {"spans": [{"trace_id": str(trace_id), "span_id": str(uuid4()), "name": "agent.run"}]}
    assert (
        await api.post("/api/v1/traces/ingest", headers=user.headers, json=ingest)
    ).status_code == 200
    route = f"{ADMIN}/users/{user.id}/traces/{trace_id}/metadata-access"
    assert (await api.post(route, headers=user.headers, json={"reason": "test"})).status_code == 403
    assert (
        await api.post(route, headers=admin.headers, json={"reason": "diagnosis"})
    ).status_code == 200

    flags = config["flags"] | {"live": False, "tracing": False}
    change = {"version": config["version"], "flags": flags, "reason": "maintenance"}
    changed = await api.put(f"{ADMIN}/flags", headers=super_admin.headers, json=change)
    assert changed.status_code == 200, changed.text
    assert changed.json()["version"] == config["version"] + 1
    assert (
        await api.put(f"{ADMIN}/flags", headers=super_admin.headers, json=change)
    ).status_code == 409
    change["version"] += 1
    change["flags"] = flags | {"tracing": "true"}
    assert (
        await api.put(f"{ADMIN}/flags", headers=super_admin.headers, json=change)
    ).status_code == 422
    assert (
        await api.post("/api/v1/traces/ingest", headers=user.headers, json=ingest)
    ).status_code == 403
    with pytest.raises(CreditError, match="feature_disabled"):
        await reserve(control)

    async with control.credits.sessions.begin() as db:
        await db.execute(
            update(TraceSpan)
            .where(TraceSpan.trace_id == trace_id)
            .values(created_at=datetime.now(UTC) - timedelta(days=2))
        )
        event = await db.scalar(select(AuditEvent).where(AuditEvent.actor_id == admin.id))
        assert event is not None and event.change == {"trace_id": str(trace_id)}
    assert (await control.patch_settings(trace_retention_days=1)).status_code == 200
    assert (await control.patch_settings(trace_retention_days=30)).status_code == 200
    assert (
        await api.post(route, headers=admin.headers, json={"reason": "diagnosis"})
    ).status_code == 404


async def test_catalogue_and_starter_policy(control: Control, auth_settings: AuthSettings) -> None:
    api, admin, super_admin = control.api, control.admin, control.super_admin
    provider = f"{ADMIN}/providers/gemini"
    config = {"adapter": "gemini", "display_name": "Gemini", "enabled": True}
    config |= {
        "base_url": "https://gemini.example.test/v1beta",
        "live_url": "wss://gemini.example.test/ws/gemini-live",
    }
    body = {"reason": "verify endpoint", "config": config}
    assert (await api.put(provider, headers=admin.headers, json=body)).status_code == 403
    invalid = body | {"config": config | {"base_url": "https://127.0.0.1"}}
    denied = await api.put(provider, headers=super_admin.headers, json=invalid)
    assert denied.status_code == 422 and "127.0.0.1" not in denied.text
    assert (await api.put(provider, headers=super_admin.headers, json=body)).status_code == 200
    assert "secret_ref" not in (await api.get(f"{ADMIN}/providers", headers=admin.headers)).text

    model = f"{ADMIN}/models/chat-test"
    payload = {
        "reason": "add beta model",
        "provider_id": "gemini",
        "config": {
            "upstream_id": "gemini-chat-test",
            "display_name": "Chat Test",
            "capabilities": ["chat"],
            "limits": {"max_input_tokens": 512, "max_output_tokens": 50},
        },
    }
    response = await api.put(model, headers=admin.headers, json=payload)
    assert response.status_code == 200, response.text
    rate = {"credits_per_unit": "0.01", "provider_cost_usd": "0.001", "markup_multiplier": "1"}
    for version in (1, 2):
        response = await api.post(
            f"{model}/pricing",
            headers=admin.headers,
            json={
                "reason": "publish prices",
                "pricing": {"rates": {"input_token": rate, "output_token": rate}},
            },
        )
        assert response.status_code == 201, response.text
        assert response.json()["version"] == version
    response = await api.get(f"{model}/pricing", headers=admin.headers)
    assert [price["version"] for price in response.json()] == [2, 1]

    settings = await control.settings()
    response = await api.patch(
        f"{ADMIN}/settings",
        headers=super_admin.headers,
        json={
            "version": settings["version"],
            "reason": "change registration grant",
            "starter": {"amount_microcredits": 123, "expiry_days": 30},
        },
    )
    assert response.status_code == 200, response.text
    new_user, _, _ = await seed_device(control.credits, auth_settings)
    async with control.credits.sessions() as db:
        wallet = await db.get(Wallet, new_user)
        assert wallet is not None and wallet.available == 123
    records = await api.get(
        f"{ADMIN}/audit", params={"actor_id": str(super_admin.id)}, headers=super_admin.headers
    )
    assert "secret_ref" not in records.text
    assert "127.0.0.1" not in records.text


async def test_concurrent_super_admin_role_changes_recheck_the_actor(control: Control) -> None:
    api, first, second = control.api, control.super_admin, control.admin
    async with control.credits.sessions.begin() as db:
        await db.execute(update(User).where(User.id == second.id).values(role="super_admin"))
    body = {"role": "admin", "reason": "transfer administrative responsibility"}
    responses = await asyncio.gather(
        api.patch(f"{ADMIN}/users/{second.id}/role", headers=first.headers, json=body),
        api.patch(f"{ADMIN}/users/{first.id}/role", headers=second.headers, json=body),
    )
    assert sorted(response.status_code for response in responses) == [200, 403]


async def test_billing_settings_are_versioned_and_audited_across_instances(
    control: Control, schema: Settings, auth_settings: AuthSettings
) -> None:
    path = f"{ADMIN}/settings"
    original = await control.settings()
    payload = {
        "version": original["version"],
        "settings": original["settings"] | {"global_cap_usd": "0.0000000001"},
        "starter": {"amount_microcredits": "9000000000000000000", "expiry_days": 7},
        "reason": "Approve a bounded rollout",
    }
    headers = control.super_admin.headers
    assert (
        await control.api.patch(path, headers=control.admin.headers, json=payload)
    ).status_code == 403
    assert (
        await control.api.patch(path, headers=headers, json=payload | {"reason": " "})
    ).status_code == 422
    assert (await control.patch_settings(provider_caps_usd={"unknown": "1"})).status_code == 422
    assert (await control.patch_settings(global_cap_usd=0.25)).status_code == 422

    replica = create_app(schema.model_copy(update={"auth": auth_settings}))
    async with (
        replica.router.lifespan_context(replica),
        httpx.AsyncClient(
            transport=httpx.ASGITransport(app=replica), base_url="http://test"
        ) as client,
    ):
        first, second = await asyncio.gather(
            control.api.patch(path, headers=headers, json=payload),
            client.patch(path, headers=headers, json=payload),
        )
        assert sorted([first.status_code, second.status_code]) == [200, 409]
        other = await client.get(path, headers=headers)
        assert other.json() == await control.settings()
        saved = other.json()
        assert saved["version"] == original["version"] + 1
        assert saved["settings"]["global_cap_usd"] == "0.0000000001"
        assert saved["starter"]["amount_microcredits_exact"] == "9000000000000000000"

    events = await control.api.get(
        f"{ADMIN}/audit",
        headers=headers,
        params={"action": "settings.configure", "actor_id": str(control.super_admin.id)},
    )
    assert events.status_code == 200
    [event] = events.json()
    assert event["change"]["before"] == original["settings"]
    assert event["change"]["after"] == saved["settings"]
    assert event["change"]["changed_fields"] == ["global_cap_usd", "starter"]
    assert event["reason"] == payload["reason"]
    assert event["request_id"] and event["created_at"]

    async with control.credits.sessions.begin() as db:
        await db.execute(text("DELETE FROM runtime_config"))
    missing = await control.api.get(path, headers=headers)
    assert missing.status_code == 503
    assert missing.json()["error"]["code"] == "billing_policy_unavailable"


async def test_trace_settlement_is_scoped_to_backend_spans_and_owner(control: Control) -> None:
    request_id = await reserve(control)
    trace_id, span_id, native_span_id, foreign_span_id = (uuid4() for _ in range(4))
    now = datetime.now(UTC)
    await control.credits.start(control.user.id, request_id)
    usage = dict.fromkeys(LIVE_UNITS, 2)
    charge = await control.credits.settle(control.user.id, request_id, usage)
    assert charge is not None
    for account, item in ((control.user, span_id), (control.admin, foreign_span_id)):
        await record_backend_span(
            control.credits.sessions,
            account.id,
            trace_id,
            item,
            None,
            "live.inference",
            now,
            now + timedelta(seconds=1),
            "ok",
            MODEL,
            "gemini",
            None,
            None,
            request_id,
        )
    native = await control.api.post(
        "/api/v1/traces/ingest",
        headers=control.user.headers,
        json={
            "spans": [
                {
                    "trace_id": str(trace_id),
                    "span_id": str(native_span_id),
                    "name": "local diagnostics",
                    "correlation_id": str(request_id),
                }
            ]
        },
    )
    assert native.status_code == 200
    detail = f"/api/v1/traces/{trace_id}"
    response = await control.api.get(detail, headers=control.user.headers)
    assert response.status_code == 200
    spans = {span["span_id"]: span for span in response.json()["spans"]}
    assert spans[str(span_id)]["verified_usage"] == usage
    assert spans[str(span_id)]["charged_microcredits"] == str(charge)
    assert spans[str(native_span_id)]["verified_usage"] is None
    assert spans[str(native_span_id)]["charged_microcredits"] is None
    foreign = await control.api.get(detail, headers=control.admin.headers)
    assert foreign.status_code == 200
    assert foreign.json()["spans"][0]["charged_microcredits"] is None


async def test_runtime_provider_instances_and_credential_failure_paths(
    control: Control,
    auth_settings: AuthSettings,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    api, credits = control.api, control.credits
    browser_id, _, browser_token = await seed_device(credits, auth_settings, Client.WEB)
    async with credits.sessions.begin() as db:
        await db.execute(update(User).where(User.id == browser_id).values(role="super_admin"))
    auth = {"Authorization": f"Bearer {browser_token}"}
    browser = auth | {"Origin": auth_settings.browser_origins[0], "X-Dialo-CSRF": "1"}
    catalogue = credits.catalogue
    catalogue.secrets = PostgresSecrets(1, {1: bytes(range(32))})
    routes = {}

    for instance in ("alpha", "beta", "compat-alpha", "compat-beta"):
        compatible = instance.startswith("compat-")
        adapter = "openai-compatible" if compatible else "gemini"
        version = "v1" if compatible else "v1beta"
        path = f"{ADMIN}/providers/{adapter}-{instance}"
        body = {
            "reason": "Set up isolated fixture provider",
            "config": {
                "adapter": adapter,
                "display_name": instance.title(),
                "base_url": f"https://{instance}.example.test/prefix/{version}/",
            },
        }
        assert (await api.put(path, headers=auth, json=body)).status_code == 403
        row = await api.put(path, headers=browser, json=body)
        assert row.status_code == 200, row.text
        assert row.json()["enabled"] is False
        assert row.json()["base_url"] == f"https://{instance}.example.test/prefix/{version}"
        key = f"not-a-real-{instance}-fixture-key"
        config = {"reason": f"Add {key}", "key": key, "label": "First", "priority": 10}
        if instance == "alpha":
            with monkeypatch.context() as patch:

                async def failed(*args: object) -> str:
                    raise CredentialUnavailable()

                patch.setattr(catalogue.secrets, "create", failed)
                rejected = await api.post(path + "/credentials", headers=browser, json=config)
                assert rejected.status_code == 503 and key not in rejected.text
            assert (await api.get(path + "/credentials", headers=browser)).json() == []
        assert (
            await api.post(path + "/credentials", headers=control.admin.headers, json=config)
        ).status_code == 403
        created = await api.post(path + "/credentials", headers=browser, json=config)
        assert created.status_code == 201, created.text
        assert key not in created.text and "secret_ref" not in created.text
        config["reason"] = "Add backup credential"
        config["label"] = "Second"
        config["priority"] = 20
        config["key"] = f"secondary-{key}"
        backup = await api.post(path + "/credentials", headers=browser, json=config)
        assert backup.status_code == 201
        async with credits.sessions() as db:
            encrypted = list(
                await db.scalars(
                    select(ProviderSecret).where(
                        ProviderSecret.credential_id.in_(
                            (UUID(created.json()["id"]), UUID(backup.json()["id"]))
                        )
                    )
                )
            )
        assert len(encrypted) == 2
        assert all(
            secret not in row.nonce + row.ciphertext
            for secret in (key.encode(), config["key"].encode())
            for row in encrypted
        )
        denied = await api.put(
            path,
            headers=browser,
            json=body | {"config": body["config"] | {"base_url": "https://changed.example.test"}},
        )
        assert denied.status_code == 422
        routes[instance] = (path, key, created.json()["id"])

    observed = []

    async def upstream(request: httpx.Request) -> httpx.Response:
        instance = request.url.host.split(".")[0]
        if instance.startswith("compat-"):
            assert request.url.path == "/prefix/v1/models"
            observed.append((instance, request.headers["Authorization"].removeprefix("Bearer ")))
            return httpx.Response(200, json={"data": [{"id": "shared-model"}]})
        observed.append((instance, request.headers.get("x-goog-api-key")))
        assert request.url.path == "/prefix/v1beta/models"
        return httpx.Response(200, json={"models": [{"name": "models/shared-model"}]})

    async with httpx.AsyncClient(transport=httpx.MockTransport(upstream)) as http:
        monkeypatch.setattr(catalogue, "http", http)
        replies = await asyncio.gather(
            *(
                api.post(path + "/discover", headers=control.admin.headers, json={})
                for path, _, _ in routes.values()
            )
        )
        assert all(reply.status_code == 200 for reply in replies)
        assert all(reply.json()["models"][0]["upstream_id"] == "shared-model" for reply in replies)
        assert set(observed) == {(name, key) for name, (_, key, _) in routes.items()}

        for instance, (provider_path, _, _) in routes.items():
            draft = {
                "reason": "Import the shared upstream model",
                "models": [
                    {
                        "id": f"{instance}-shared",
                        "upstream_id": "shared-model",
                        "display_name": "Shared",
                    }
                ],
            }
            imported = await api.post(provider_path + "/import", headers=browser, json=draft)
            assert imported.status_code == 201
            assert imported.json()[0]["published"] is False
            assert imported.json()[0]["capabilities"] == []
            assert (
                await api.post(provider_path + "/import", headers=browser, json=draft)
            ).json() == []
            assert (await api.get(f"/api/v1/models/{instance}-shared")).status_code == 404

        path, original, identifier = routes["alpha"]
        rotates_to = "rotated-fake-key"
        rotated = await api.post(
            path + f"/credentials/{identifier}/rotate",
            headers=browser,
            json={"reason": f"Rotate {rotates_to}", "key": rotates_to},
        )
        assert rotated.status_code == 200 and rotates_to not in rotated.text
        tested = await api.post(path + "/test-connection", headers=control.admin.headers)
        assert tested.json() == {"status": "ok", "count": 1}
        assert observed[-1] == ("alpha", rotates_to)

        target = path + f"/credentials/{identifier}"
        disabled = await api.patch(
            target, headers=browser, json={"reason": "Disable", "enabled": False}
        )
        assert disabled.status_code == 200 and not disabled.json()["enabled"]
        assert (
            await api.post(path + "/test-connection", headers=control.admin.headers)
        ).status_code == 200
        assert observed[-1] == ("alpha", f"secondary-{original}")
        revoked = await api.request("DELETE", target, headers=browser, json={"reason": "Revoke"})
        assert revoked.json()["revoked"] and not revoked.json()["cleanup_pending"]

    for provider_path, _, _ in routes.values():
        credentials = await api.get(provider_path + "/credentials", headers=browser)
        assert credentials.status_code == 200
        for credential in credentials.json():
            if not credential["revoked"]:
                removed = await api.request(
                    "DELETE",
                    provider_path + f"/credentials/{credential['id']}",
                    headers=browser,
                    json={"reason": "Clean up integration fixture"},
                )
                assert removed.status_code == 200 and removed.json()["revoked"]

    async with credits.sessions() as db:
        row = await db.get(ProviderCredential, UUID(identifier))
        assert row is not None and row.secret_ref is None and row.retired_refs == []
    audit = await api.get(f"{ADMIN}/audit", headers=browser)
    assert audit.status_code == 200
    assert all(
        value in audit.text
        for value in ("credential.create", "credential.rotate", "credential.revoke")
    )
    assert all(key not in audit.text for key in (original, f"secondary-{original}", rotates_to))
