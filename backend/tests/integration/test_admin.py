import asyncio
from collections.abc import AsyncIterator, Iterator
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from uuid import UUID, uuid4

import httpx
import pytest
import pytest_asyncio
from pydantic import SecretStr
from sqlalchemy import select, text, update
from sqlalchemy.exc import DBAPIError

from app.api import admin as admin_api
from app.auth.models import User
from app.auth.settings import AuthSettings
from app.catalogue.schemas import Capability
from app.control.models import AuditEvent
from app.core.config import Settings
from app.core.identifiers import new_uuid7
from app.credits.config import CreditSettings
from app.credits.models import Wallet
from app.credits.service import Credits
from app.credits.wallet import CreditError
from app.live.protocol import LIVE_UNITS
from app.main import create_app
from app.observability.models import TraceSpan
from app.observability.service import record_backend_span
from tests.live_fixtures import MODEL, seed_device, seed_model
from tests.postgres_fixtures import alembic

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
    settings = schema.model_copy(
        update={
            "auth": auth_settings,
            "gemini_api_key": SecretStr("live-mock-key"),
            "credits": CreditSettings(
                starter_microcredits=10_000_000,
                global_cap_usd=Decimal("10"),
                provider_caps_usd={"gemini": Decimal("10")},
            ),
        }
    )
    app = create_app(settings)
    async with (
        app.router.lifespan_context(app),
        httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as client,
    ):
        credits = app.state.credits
        await seed_model(credits)
        accounts = []
        for role in ("user", "admin", "super_admin"):
            account, _, token = await seed_device(credits, auth_settings)
            async with credits.sessions.begin() as db:
                await db.execute(update(User).where(User.id == account).values(role=role))
            accounts.append(Account(account, {"Authorization": f"Bearer {token}"}))
        yield Control(client, credits, *accounts)
        async with credits.sessions.begin() as db:
            await db.execute(
                text("UPDATE runtime_config SET version = 0, flags = '{}', settings = '{}'")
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
    body = {"reason": "verify reference", "config": config | {"secret_ref": "env:gemini"}}
    assert (await api.put(provider, headers=admin.headers, json=body)).status_code == 403
    invalid = body | {"config": config | {"secret_ref": "https://private.example"}}
    denied = await api.put(provider, headers=super_admin.headers, json=invalid)
    assert denied.status_code == 422 and "private.example" not in denied.text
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
            "limits": {"max_output_tokens": 50},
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
    assert "env:gemini" not in records.text
    assert "private.example" not in records.text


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
            30,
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
