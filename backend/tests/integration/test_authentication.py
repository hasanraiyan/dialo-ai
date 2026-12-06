import asyncio
from contextlib import asynccontextmanager
from datetime import UTC, datetime, timedelta
from uuid import UUID, uuid4

import httpx
import pytest
import pytest_asyncio
from fastapi import Depends
from sqlalchemy import func, select, update

from app.auth.accounts import AccountHooks
from app.auth.google import GoogleVerifier
from app.auth.http import REFRESH_COOKIE, require_role
from app.auth.models import DeviceSession, RefreshCredential, User
from app.auth.tokens import Tokens, digest
from app.auth.types import Client, Role
from app.main import create_app
from tests.auth_fixtures import WEB_HEADERS, WEB_ORIGIN
from tests.postgres_fixtures import alembic, seed_billing_policy

pytestmark = [pytest.mark.postgres, pytest.mark.asyncio]


class Hooks(AccountHooks):
    def __init__(self) -> None:
        self.created = []
        self.erased = []
        self.fail_initialize = False
        self.fail_erase = False

    async def initialize(self, db, user_id):
        assert db.in_transaction()
        assert await db.get(User, user_id) is not None
        if self.fail_initialize:
            raise RuntimeError("registration-test-only-canary")
        self.created.append(user_id)

    async def erase(self, db, user_id):
        assert db.in_transaction()
        user = await db.get(User, user_id)
        assert user.status == "deleted" and user.email is None
        if self.fail_erase:
            raise RuntimeError("erasure-test-only-canary")
        self.erased.append(user_id)


@pytest.fixture(scope="module")
def migrated_postgres(integration_settings):
    alembic(integration_settings, "upgrade", "head")
    return integration_settings


@asynccontextmanager
async def running_app(settings, google, hooks, *, roles=False):
    async with httpx.AsyncClient(transport=httpx.MockTransport(google.fetch)) as provider:
        app = create_app(
            settings,
            identity_verifier=GoogleVerifier(settings.auth, provider),
            account_hooks=hooks,
        )
        if roles:

            @app.get(
                "/test-admin", dependencies=[Depends(require_role(Role.ADMIN, Role.SUPER_ADMIN))]
            )
            async def admin():
                return {"ok": True}

            @app.get("/test-super-admin", dependencies=[Depends(require_role(Role.SUPER_ADMIN))])
            async def super_admin():
                return {"ok": True}

        async with (
            app.router.lifespan_context(app),
            httpx.AsyncClient(
                transport=httpx.ASGITransport(app=app), base_url="https://api.dialo.example.test"
            ) as client,
        ):
            yield client, app.state.database


@pytest_asyncio.fixture
async def services(migrated_postgres, auth_settings, google):
    settings = migrated_postgres.model_copy(
        update={
            "auth": auth_settings,
            "db_command_timeout": 5,
            "db_lock_timeout": 4,
        }
    )
    hooks = Hooks()
    async with (
        running_app(settings, google, hooks, roles=True) as (first, database),
        running_app(settings, google, hooks) as (second, _),
    ):
        async with database.sessions.begin() as db:
            await seed_billing_policy(db, starter=15_000_000)
        yield first, second, database, hooks


def bearer(session: dict, **other: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {session['access_token']}", **other}


async def google_login_request(client, google, subject, transport=Client.ANDROID, **claims):
    headers = WEB_HEADERS if transport is Client.WEB else {}
    response = await client.post(
        "/api/v1/auth/challenge", json={"client": transport}, headers=headers
    )
    assert response.status_code == 200, response.text
    token = google.issue(response.json()["nonce"], subject, transport, overrides=claims)
    return {"id_token": token, "client": transport, "device_label": "Test device"}


async def sign_in(client, google, subject, transport=Client.ANDROID, **claims):
    body = await google_login_request(client, google, subject, transport, **claims)
    headers = WEB_HEADERS if transport is Client.WEB else {}
    response = await client.post("/api/v1/auth/google", json=body, headers=headers)
    assert response.status_code == 200, response.text
    return response.json()


async def refresh(client, session):
    return await client.post(
        "/api/v1/auth/refresh",
        json={"client": "android", "refresh_token": session["refresh_token"]},
    )


async def test_concurrent_registration_creates_one_user_and_calls_hook_once(services, google):
    first, second, _, hooks = services
    subject = uuid4().hex
    requests = [
        (client, await google_login_request(client, google, subject))
        for client in [first, second] * 3
    ]
    responses = await asyncio.gather(
        *(client.post("/api/v1/auth/google", json=body) for client, body in requests)
    )
    assert all(response.status_code == 200 for response in responses)
    sessions = [response.json() for response in responses]
    assert len({entry["session_id"] for entry in sessions}) == len(responses)
    profiles = [
        (await second.get("/api/v1/me", headers=bearer(session))).json() for session in sessions
    ]
    assert len({profile["id"] for profile in profiles}) == 1
    assert {profile["role"] for profile in profiles} == {"user"}
    assert hooks.created == [UUID(profiles[0]["id"])]
    browser = await sign_in(second, google, subject, Client.WEB, email="changed@example.test")
    linked = await second.get("/api/v1/me", headers=bearer(browser))
    assert linked.json()["id"] == profiles[0]["id"]
    assert linked.json()["email"] == "changed@example.test"
    assert len(hooks.created) == 1
    wallet = await first.get("/api/v1/wallet", headers=bearer(sessions[0]))
    assert wallet.json() == {"available_microcredits": "15000000", "reserved_microcredits": "0"}
    history = await second.get("/api/v1/credit-transactions", headers=bearer(browser))
    assert [item["kind"] for item in history.json()["items"]] == ["starter"]
    assert history.json()["items"][0]["amount_microcredits"] == "15000000"
    assert history.headers["Cache-Control"] == "no-store"
    another = await sign_in(first, google, uuid4().hex)
    own_history = await first.get("/api/v1/credit-transactions", headers=bearer(another))
    assert own_history.json()["items"][0]["id"] != history.json()["items"][0]["id"]
    assert (await first.get("/api/v1/usage", headers=bearer(another))).json()["items"] == []
    assert (await first.get("/api/v1/wallet")).status_code == 401


async def test_nonce_consumption_and_registration_rollback(services, google, auth_settings):
    first, second, database, hooks = services
    subject = uuid4().hex
    body = await google_login_request(first, google, subject)
    hooks.fail_initialize = True
    error = await first.post("/api/v1/auth/google", json=body)
    assert error.status_code == 500 and "registration-test-only-canary" not in error.text
    value = Tokens(auth_settings).google_subject("https://accounts.google.com", subject)
    async with database.sessions() as db:
        assert await db.scalar(select(User).where(User.google_subject_digest == value)) is None
    hooks.fail_initialize = False
    results = await asyncio.gather(
        *(client.post("/api/v1/auth/google", json=body) for client in (first, second))
    )
    assert sorted(response.status_code for response in results) == [200, 401]
    assert len(hooks.created) == 1


async def test_invalid_google_proof_does_not_create_user(services, google, auth_settings):
    first, _, database, hooks = services
    subject = uuid4().hex
    unrecognized = google.issue("arbitrary-client-nonce", subject)
    request_id = str(uuid4())
    response = await first.post(
        "/api/v1/auth/google",
        json={"id_token": unrecognized, "client": "android"},
        headers={"X-Request-ID": request_id},
    )
    assert response.status_code == 401
    assert response.json() == {
        "error": {"code": "unauthorized", "message": "Unauthorized", "request_id": request_id}
    }
    body = await google_login_request(first, google, subject)
    escalation = await first.post("/api/v1/auth/google", json=body | {"role": "super_admin"})
    assert escalation.status_code == 422
    assert escalation.json()["error"]["code"] == "validation_error"
    subject_digest = Tokens(auth_settings).google_subject("https://accounts.google.com", subject)
    async with database.sessions() as db:
        assert (
            await db.scalar(select(User).where(User.google_subject_digest == subject_digest))
            is None
        )
    assert hooks.created == []


async def test_concurrent_refresh_revokes_only_replayed_family_across_instances(services, google):
    first, second, database, _ = services
    subject = uuid4().hex
    original = await sign_in(first, google, subject)
    independent = await sign_in(second, google, subject)
    results = await asyncio.gather(refresh(first, original), refresh(second, original))
    assert sorted(result.status_code for result in results) == [200, 401]
    rotated = next(result.json() for result in results if result.status_code == 200)
    assert original["refresh_token"] != rotated["refresh_token"]
    assert rotated["session_id"] == original["session_id"]
    assert (await first.get("/api/v1/me", headers=bearer(rotated))).status_code == 401
    assert (await second.get("/api/v1/me", headers=bearer(original))).status_code == 401
    assert (await second.get("/api/v1/me", headers=bearer(independent))).status_code == 200
    assert (await refresh(first, independent)).status_code == 200
    async with database.sessions() as db:
        sid = UUID(original["session_id"])
        session = await db.get(DeviceSession, sid)
        assert session.revocation_reason == "replay" and session.revoked_at
        found = set(
            await db.scalars(
                select(RefreshCredential.token_digest).where(RefreshCredential.session_id == sid)
            )
        )
        assert found == {digest(original["refresh_token"]), digest(rotated["refresh_token"])}
        assert all(len(value) == 32 for value in found)


async def test_session_management_enforces_ownership_and_expiration(services, google):
    first, second, database, _ = services
    subject = uuid4().hex
    owner = await sign_in(first, google, subject)
    owned = await sign_in(first, google, subject)
    foreign = await sign_in(second, google, uuid4().hex)
    own_list = await second.get("/api/v1/sessions?limit=2", headers=bearer(owner))
    assert {session["id"] for session in own_list.json()} == {
        owner["session_id"],
        owned["session_id"],
    }
    for sid in (foreign["session_id"], str(uuid4())):
        assert (
            await first.delete(f"/api/v1/sessions/{sid}", headers=bearer(owner))
        ).status_code == 404
    assert (await first.delete("/api/v1/sessions/no-id", headers=bearer(owner))).status_code == 422
    for _ in range(2):
        assert (
            await first.delete(f"/api/v1/sessions/{owned['session_id']}", headers=bearer(owner))
        ).status_code == 204
    assert (await second.get("/api/v1/me", headers=bearer(owned))).status_code == 401
    assert (await refresh(second, owned)).status_code == 401
    assert (await first.get("/api/v1/me", headers=bearer(foreign))).status_code == 200
    assert (await second.post("/api/v1/auth/logout", headers=bearer(owner))).status_code == 204
    assert (await refresh(first, owner)).status_code == 401
    async with database.sessions.begin() as db:
        now = datetime.now(UTC)
        await db.execute(
            update(DeviceSession)
            .where(DeviceSession.id == UUID(foreign["session_id"]))
            .values(created_at=now - timedelta(days=2), expires_at=now - timedelta(days=1))
        )
    assert (await refresh(first, foreign)).status_code == 401


async def test_rbac_reads_current_role_and_status_from_database(services, google):
    first, second, database, _ = services
    subject = uuid4().hex
    session = await sign_in(first, google, subject)
    headers = bearer(session)
    profile = await first.get("/api/v1/me", headers=headers)
    user_id = UUID(profile.json()["id"])
    assert (await first.get("/test-admin")).status_code == 401
    assert (await first.get("/test-admin", headers=headers)).status_code == 403
    for role, super_status in ((Role.ADMIN, 403), (Role.SUPER_ADMIN, 200)):
        async with database.sessions.begin() as db:
            await db.execute(update(User).where(User.id == user_id).values(role=role))
        assert (await first.get("/test-admin", headers=headers)).status_code == 200
        assert (await first.get("/test-super-admin", headers=headers)).status_code == super_status
    async with database.sessions.begin() as db:
        await db.execute(update(User).where(User.id == user_id).values(status="suspended"))
    assert (await first.get("/test-admin", headers=headers)).status_code == 401
    assert (await second.get("/api/v1/me", headers=headers)).status_code == 401
    assert (await refresh(second, session)).status_code == 401
    suspended = await google_login_request(first, google, subject)
    assert (await first.post("/api/v1/auth/google", json=suspended)).status_code == 401


async def test_delete_requires_fresh_matching_proof_and_erasure_is_atomic(services, google):
    first, second, database, hooks = services
    subject = uuid4().hex
    current = await sign_in(first, google, subject)
    other = await sign_in(second, google, subject)
    headers = bearer(current)
    challenge = await first.post("/api/v1/auth/deletion-challenge", headers=headers)
    nonce = challenge.json()["nonce"]
    wrong_id = google.issue(nonce, uuid4().hex)
    normal_sign_in = await google_login_request(first, google, subject)
    for proof in (wrong_id, normal_sign_in["id_token"]):
        denied = await first.request(
            "DELETE", "/api/v1/me", json={"id_token": proof}, headers=headers
        )
        assert denied.status_code == 401
    proof = {"id_token": google.issue(nonce, subject)}
    wrong_session = await first.request("DELETE", "/api/v1/me", json=proof, headers=bearer(other))
    assert wrong_session.status_code == 401
    hooks.fail_erase = True
    failed = await first.request("DELETE", "/api/v1/me", json=proof, headers=headers)
    assert failed.status_code == 500 and "erasure-test-only-canary" not in failed.text
    who = await second.get("/api/v1/me", headers=bearer(other))
    user_id = UUID(who.json()["id"])
    assert who.json()["email"] == "profile@example.test"
    hooks.fail_erase = False
    assert (
        await first.request("DELETE", "/api/v1/me", json=proof, headers=headers)
    ).status_code == 204
    assert hooks.erased == [user_id]
    assert (
        await first.request("DELETE", "/api/v1/me", json=proof, headers=headers)
    ).status_code == 401
    assert (await second.get("/api/v1/me", headers=bearer(other))).status_code == 401
    assert (await refresh(second, other)).status_code == 401
    relogin = await google_login_request(first, google, subject)
    assert (await first.post("/api/v1/auth/google", json=relogin)).status_code == 401
    async with database.sessions() as db:
        erased = await db.get(User, user_id)
        assert erased.status == "deleted" and erased.deleted_at
        assert erased.email is erased.picture_url is erased.display_name is None
        records = list(
            await db.scalars(select(DeviceSession).where(DeviceSession.user_id == user_id))
        )
        assert all(
            record.revocation_reason == "account_deleted" and record.device_label is None
            for record in records
        )
        assert (
            await db.scalar(
                select(func.count())
                .select_from(RefreshCredential)
                .where(RefreshCredential.session_id.in_([record.id for record in records]))
            )
            == 0
        )


async def test_browser_cookie_csrf_and_logout(services, google):
    first, _, _, _ = services
    subject = uuid4().hex
    browser = await google_login_request(first, google, subject, Client.WEB)
    request = {"json": browser, "headers": WEB_HEADERS}
    assert (await first.post("/api/v1/auth/google", json=browser)).status_code == 403
    login = await first.post("/api/v1/auth/google", **request)
    assert login.status_code == 200
    assert "refresh_token" not in login.json()
    assert login.headers["Cache-Control"] == "no-store"
    cookie = login.headers["Set-Cookie"]
    for option in ("HttpOnly", "Secure", "Path=/", "SameSite=strict"):
        assert option in cookie
    assert cookie.startswith(f"{REFRESH_COOKIE}=") and "Domain=" not in cookie
    old = first.cookies[REFRESH_COOKIE]
    refresh_request = {"client": "web"}
    assert (
        await first.post(
            "/api/v1/auth/refresh", json=refresh_request, headers={"Origin": WEB_ORIGIN}
        )
    ).status_code == 403
    assert (
        await first.post(
            "/api/v1/auth/refresh",
            json=refresh_request,
            headers=WEB_HEADERS | {"Origin": "https://foreign.test"},
        )
    ).status_code == 403
    options = {
        "Access-Control-Request-Method": "POST",
        "Access-Control-Request-Headers": "X-Dialo-CSRF, Content-Type",
    }
    denied = await first.options(
        "/api/v1/auth/refresh", headers=options | {"Origin": "https://foreign.test"}
    )
    assert denied.status_code == 400 and "Access-Control-Allow-Origin" not in denied.headers
    allowed = await first.options("/api/v1/auth/refresh", headers=options | {"Origin": WEB_ORIGIN})
    assert (
        allowed.status_code == 200 and allowed.headers["Access-Control-Allow-Origin"] == WEB_ORIGIN
    )
    rotated = await first.post("/api/v1/auth/refresh", json=refresh_request, headers=WEB_HEADERS)
    assert rotated.status_code == 200 and old != first.cookies[REFRESH_COOKIE]
    assert "refresh_token" not in rotated.json()
    assert (
        await first.post("/api/v1/auth/logout", headers=bearer(rotated.json()))
    ).status_code == 403
    logged_out = await first.post(
        "/api/v1/auth/logout", headers=bearer(rotated.json(), **WEB_HEADERS)
    )
    assert logged_out.status_code == 204 and "Max-Age=0" in logged_out.headers["Set-Cookie"]
    assert REFRESH_COOKIE not in first.cookies
    assert (await first.get("/api/v1/me", headers=bearer(rotated.json()))).status_code == 401


@pytest.mark.asyncio
async def test_developer_key_voice_api(services, google):
    client, _, _, _ = services
    owner = bearer(await sign_in(client, google, "voice-developer-owner"))
    outsider = bearer(await sign_in(client, google, "voice-developer-outsider"))

    project = await client.post("/api/v1/projects", json={"name": "Voice"}, headers=owner)
    assert project.status_code == 201, project.text
    path = f"/api/v1/projects/{project.json()['id']}"
    dev = await client.post(
        "/api/v1/gateway/devices/register",
        json={"name": "Test Android", "sims": [{"sim_id": "sim_001"}]},
        headers=owner,
    )
    assert dev.status_code == 201, dev.text
    device_id = dev.json()["device_id"]
    hb = await client.post(
        "/api/v1/gateway/device/heartbeat",
        json={"default_dialer": True, "remote_calling_enabled": True},
        headers={"X-Device-Token": dev.json()["device_token"]},
    )
    assert hb.status_code == 200, hb.text

    grant = f"{path}/devices/{device_id}"
    assert (await client.put(grant, headers=outsider)).status_code == 404
    assert (await client.put(grant, headers=owner)).status_code == 204
    key_payload = {
        "name": "CI key",
        "device_id": device_id,
        "scopes": ["devices:read", "calls:create", "calls:read", "calls:control"],
    }
    issued = await client.post(f"{path}/api-keys", json=key_payload, headers=owner)
    assert issued.status_code == 201, issued.text
    assert issued.headers["cache-control"] == "no-store"
    secret = issued.json()["secret"]
    headers = {"Authorization": f"Bearer {secret}", "Idempotency-Key": "integration-call"}
    assert (await client.get("/api/v1/devices", headers=owner)).status_code == 401
    devices = await client.get("/api/v1/devices", headers=headers)
    assert [device["device_id"] for device in devices.json()] == [device_id]
    summary = await client.get(f"{path}/api-keys", headers=owner)
    assert "secret" not in summary.json()[0] and summary.json()[0]["last_used_at"] is not None

    request = {
        "to": "+919876543210",
        "device_id": device_id,
        "sim_id": "sim_001",
        "mode": "managed_ai",
        "agent": {"instructions": "Confirm the appointment."},
    }
    created = await client.post("/api/v1/calls", json=request, headers=headers)
    assert created.status_code == 202, created.text
    call_id = created.json()["id"]
    retry = await client.post("/api/v1/calls", json=request, headers=headers)
    assert retry.json()["id"] == call_id
    conflict = await client.post(
        "/api/v1/calls", json={**request, "to": "+919876543211"}, headers=headers
    )
    assert conflict.status_code == 409
    calls = await client.get("/api/v1/calls", headers=headers)
    assert [call["id"] for call in calls.json()["calls"]] == [call_id]

    other = await client.post("/api/v1/projects", json={"name": "Other"}, headers=owner)
    other_path = f"/api/v1/projects/{other.json()['id']}"
    assert (await client.put(f"{other_path}/devices/{device_id}", headers=owner)).status_code == 204
    other_key = await client.post(f"{other_path}/api-keys", json=key_payload, headers=owner)
    other_headers = {**headers, "Authorization": f"Bearer {other_key.json()['secret']}"}
    assert (await client.get(f"/api/v1/calls/{call_id}", headers=other_headers)).status_code == 404
    second_call = await client.post("/api/v1/calls", json=request, headers=other_headers)
    assert second_call.status_code == 202 and second_call.json()["id"] != call_id

    cancelled = await client.post(f"/api/v1/calls/{call_id}/cancel", headers=headers)
    assert cancelled.json()["status"] == "cancelled"
    assert (await client.get(f"/api/v1/calls/{call_id}/events", headers=headers)).json() == []
    late_event = await client.post(
        f"/api/v1/gateway/device/jobs/{call_id}/events",
        json={
            "seq": 1,
            "event_type": "state_changed",
            "status": "dialing",
            "phone_state": "dialing",
            "agent_state": "idle",
        },
        headers={"X-Device-Token": dev.json()["device_token"]},
    )
    assert late_event.status_code == 200 and late_event.json()["status"] == "cancelled"

    key_path = f"{path}/api-keys/{issued.json()['id']}"
    rotated = await client.post(f"{key_path}/rotate", headers=owner)
    assert rotated.status_code == 201, rotated.text
    assert (await client.get("/api/v1/devices", headers=headers)).status_code == 401
    new_headers = {"Authorization": f"Bearer {rotated.json()['secret']}"}
    res = await client.get(f"/api/v1/devices/{device_id}", headers=new_headers)
    assert res.status_code == 200
    assert (await client.delete(grant, headers=owner)).status_code == 204
    res = await client.get(f"/api/v1/devices/{device_id}", headers=new_headers)
    assert res.status_code == 404


@pytest.mark.asyncio
async def test_sandbox_and_transactional_webhook_delivery(services, google, monkeypatch):
    from hmac import compare_digest
    from hmac import digest as hmac_digest
    from json import loads

    from pydantic import SecretStr

    from app.api import webhooks as webhook_api
    from app.core.identifiers import new_uuid7
    from app.gateway.models import CallJob, Device
    from app.webhooks import delivery as worker
    from app.webhooks.models import WebhookDelivery

    client, _, database, _ = services
    master = SecretStr("x" * 48)
    monkeypatch.setattr(webhook_api, "_master", lambda request: master)

    async def public_destination(url, **options):
        return None

    monkeypatch.setattr(webhook_api, "resolve_public_endpoint", public_destination)
    user = bearer(await sign_in(client, google, "webhook-owner"))
    outsider = bearer(await sign_in(client, google, "webhook-outsider"))
    project = await client.post("/api/v1/projects", json={"name": "Webhooks"}, headers=user)
    assert project.status_code == 201
    project_id = UUID(project.json()["id"])
    prefix = f"/api/v1/projects/{project_id}"
    device = await client.post(
        "/api/v1/gateway/devices/register", json={"name": "Android"}, headers=user
    )
    device_id = UUID(device.json()["device_id"])

    sandbox_404 = await client.post(f"{prefix}/sandbox/calls", json={}, headers=outsider)
    assert sandbox_404.status_code == 404
    sandbox = await client.post(f"{prefix}/sandbox/calls", json={"scenario": "busy"}, headers=user)
    assert sandbox.status_code == 201 and sandbox.json()["simulated"] is True
    assert sandbox.json()["status"] == "recipient_busy"
    assert (await client.get(f"{prefix}/calls", headers=user)).json() == []

    created = await client.post(
        f"{prefix}/webhooks", json={"url": "https://example.test/dialo"}, headers=user
    )
    assert created.status_code == 201, created.text
    assert created.headers["cache-control"] == "no-store"
    endpoint = created.json()
    deliveries = f"{prefix}/webhooks/{endpoint['id']}/deliveries"
    assert (await client.get(deliveries, headers=outsider)).status_code == 404
    assert "secret" not in (await client.get(f"{prefix}/webhooks", headers=user)).json()[0]

    async with database.sessions() as db:
        registered = await db.get(Device, device_id)
        assert registered is not None
        owner_id = registered.user_id
        job = CallJob(
            call_id=new_uuid7(),
            user_id=owner_id,
            device_id=device_id,
            project_id=project_id,
            phone_number="+12025550123",
            mode="native",
            objective="",
            status="accepted",
            created_at=datetime.now(UTC),
        )
        db.add(job)
        await db.commit()
        job.status = "dialing"
        await db.flush()
        await db.rollback()
    assert len((await client.get(deliveries, headers=user)).json()) == 1

    sent = []

    async def capture(url, raw, headers):
        assert url == endpoint["url"]
        timestamp, received = headers["X-Dialo-Signature"].split(",")
        expected = hmac_digest(
            endpoint["secret"].encode(), timestamp[2:].encode() + b"." + raw, "sha256"
        ).hex()
        assert compare_digest(received[3:], expected)
        assert b"+12025550123" not in raw
        sent.append((headers["X-Dialo-Delivery"], loads(raw)))
        return len(sent) > 1

    monkeypatch.setattr(worker, "post_endpoint", capture)
    assert await worker.deliver_batch(database, master) == 1
    first = (await client.get(deliveries, headers=user)).json()[0]
    assert first["attempts"] == 1 and first["next_attempt_at"] is not None
    async with database.sessions.begin() as db:
        await db.execute(update(WebhookDelivery).values(next_attempt_at=datetime.now(UTC)))
    assert await worker.deliver_batch(database, master) == 1
    assert sent[0] == sent[1]
    assert sent[0][1]["type"] == "call.accepted"
    assert (await client.get(deliveries, headers=user)).json()[0]["delivered_at"] is not None
