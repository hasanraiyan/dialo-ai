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
from app.observability.models import (
    Conversation,
    TraceContent,
    TraceContentAudit,
    TraceSpan,
)
from app.observability.schemas import TraceBatch
from app.observability.service import ingest_spans, purge_expired, record_backend_span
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
    assert (
        await first.patch("/api/v1/preferences", json={"history_enabled": True}, headers=headers)
    ).status_code == 200
    saved = await first.post(
        "/api/v1/conversations",
        json={
            "title": "Account erasure test",
            "messages": [{"role": "user", "content": "delete this history"}],
        },
        headers=headers,
    )
    trace_id = uuid4()
    span_id = uuid4()
    ingested = await first.post(
        "/api/v1/traces/ingest",
        json={
            "spans": [
                {
                    "trace_id": str(trace_id),
                    "span_id": str(span_id),
                    "name": "agent.run",
                    "status": "ok",
                }
            ]
        },
        headers=headers,
    )
    assert saved.status_code == 201 and ingested.json()["accepted"] == 1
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
    assert (
        await first.get(f"/api/v1/conversations/{saved.json()['id']}", headers=headers)
    ).status_code == 200
    assert (await first.get(f"/api/v1/traces/{trace_id}", headers=headers)).status_code == 200
    who = await second.get("/api/v1/me", headers=bearer(other))
    user_id = UUID(who.json()["id"])
    assert who.json()["email"] == "profile@example.test"
    hooks.fail_erase = False
    assert (
        await first.request("DELETE", "/api/v1/me", json=proof, headers=headers)
    ).status_code == 204
    assert hooks.erased == [user_id]
    # A gateway task can finish after account erasure even though its request was authenticated.
    delayed_span = uuid4()
    now = datetime.now(UTC)
    await record_backend_span(
        database.sessions,
        user_id,
        trace_id,
        delayed_span,
        span_id,
        "chat.inference",
        now,
        now,
        "ok",
        None,
        None,
        None,
        None,
    )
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
        assert await db.get(Conversation, UUID(saved.json()["id"])) is None
        assert await db.get(TraceSpan, (user_id, delayed_span)) is None
        assert (
            await db.scalar(
                select(TraceSpan.id).where(TraceSpan.user_id == user_id, TraceSpan.id == span_id)
            )
            is None
        )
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


async def test_history_trace_consent_ownership_redaction_and_retention(services, google):
    first, second, database, _ = services
    owner = await sign_in(first, google, uuid4().hex)
    other = await sign_in(second, google, uuid4().hex)
    owner_headers = bearer(owner)
    other_headers = bearer(other)

    defaults = (await first.get("/api/v1/preferences", headers=owner_headers)).json()
    assert defaults["history_enabled"] is False
    assert defaults["metadata_tracing_enabled"] is True
    assert defaults["trace_content_enabled"] is False
    assert defaults["history_retention_days"] == defaults["trace_retention_days"] == 30
    disabled_save = await first.post(
        "/api/v1/conversations",
        json={"title": "not opted in", "messages": [{"role": "user", "content": "text"}]},
        headers=owner_headers,
    )
    assert disabled_save.status_code == 403

    enabled = await first.patch(
        "/api/v1/preferences", json={"history_enabled": True}, headers=owner_headers
    )
    assert enabled.json()["metadata_tracing_enabled"] is True
    conversation = await first.post(
        "/api/v1/conversations",
        json={
            "title": "History",
            "messages": [
                {"role": "user", "content": "My OTP: 123456"},
                {"role": "assistant", "content": "Bearer abc.def"},
            ],
        },
        headers=owner_headers,
    )
    assert conversation.status_code == 201
    assert "[REDACTED]" in conversation.json()["messages"][0]["content"]
    assert "[REDACTED]" in conversation.json()["messages"][1]["content"]
    conversation_id = conversation.json()["id"]
    assert (
        await second.get(f"/api/v1/conversations/{conversation_id}", headers=other_headers)
    ).status_code == 404
    assert (
        await second.delete(f"/api/v1/conversations/{conversation_id}", headers=other_headers)
    ).status_code == 404

    trace_id = uuid4()
    child_id = uuid4()
    parent_id = uuid4()
    now = datetime.now(UTC)
    initial = await first.post(
        "/api/v1/traces/ingest",
        headers=owner_headers,
        json={
            "spans": [
                {
                    "trace_id": str(trace_id),
                    "span_id": str(child_id),
                    "parent_span_id": str(parent_id),
                    "name": "agent.inference",
                    "status": "ok",
                    "started_at": (now - timedelta(seconds=2)).isoformat(),
                    "ended_at": now.isoformat(),
                    "content": "secret=not-stored",
                },
                {
                    "trace_id": str(trace_id),
                    "span_id": str(uuid4()),
                    "name": "clock.skew",
                    "started_at": now.isoformat(),
                    "ended_at": (now - timedelta(seconds=1)).isoformat(),
                },
            ]
        },
    )
    assert initial.json() == {"accepted": 2, "duplicates": 0}
    retry = await first.post(
        "/api/v1/traces/ingest",
        headers=owner_headers,
        json={
            "spans": [
                {
                    "trace_id": str(trace_id),
                    "span_id": str(child_id),
                    "parent_span_id": str(parent_id),
                    "name": "agent.inference",
                    "status": "ok",
                    "started_at": (now - timedelta(seconds=2)).isoformat(),
                    "ended_at": now.isoformat(),
                }
            ]
        },
    )
    assert retry.json() == {"accepted": 0, "duplicates": 1}
    assert (
        await second.get(f"/api/v1/traces/{trace_id}", headers=other_headers)
    ).status_code == 404
    assert (
        await second.delete(f"/api/v1/traces/{trace_id}", headers=other_headers)
    ).status_code == 404
    trace = (await first.get(f"/api/v1/traces/{trace_id}", headers=owner_headers)).json()
    assert trace["partial"] is True
    assert trace["spans"][0]["duration_ms"] == 2000
    assert any(span["clock_skewed"] and span["duration_ms"] is None for span in trace["spans"])

    parent = await first.post(
        "/api/v1/traces/ingest",
        headers=owner_headers,
        json={
            "spans": [
                {
                    "trace_id": str(trace_id),
                    "span_id": str(parent_id),
                    "name": "agent.run",
                    "status": "ok",
                    "started_at": (now - timedelta(seconds=4)).isoformat(),
                    "ended_at": (now - timedelta(seconds=3)).isoformat(),
                }
            ]
        },
    )
    assert parent.json()["accepted"] == 1
    resolved = await first.get(f"/api/v1/traces/{trace_id}", headers=owner_headers)
    assert resolved.json()["partial"] is False
    assert (
        await first.delete(f"/api/v1/traces/{trace_id}/content", headers=owner_headers)
    ).status_code == 204
    content_opt_in = await first.patch(
        "/api/v1/preferences",
        json={"trace_content_enabled": True},
        headers=owner_headers,
    )
    assert content_opt_in.json()["history_enabled"] is True

    protected_trace_id = uuid4()
    protected_span_id = uuid4()
    await first.post(
        "/api/v1/traces/ingest",
        headers=owner_headers,
        json={
            "spans": [
                {
                    "trace_id": str(protected_trace_id),
                    "span_id": str(protected_span_id),
                    "name": "diagnostic.content",
                    "content": "OTP=123456; password=hunter2",
                }
            ]
        },
    )
    owner_id = UUID((await first.get("/api/v1/me", headers=owner_headers)).json()["id"])
    async with database.sessions.begin() as db:
        await db.execute(update(User).where(User.id == owner_id).values(role=Role.ADMIN))
        assert (
            await db.scalar(
                select(TraceContent.span_id).where(
                    TraceContent.user_id == owner_id, TraceContent.span_id == child_id
                )
            )
            is None
        )
    assert (
        await first.post(
            f"/api/v1/admin/users/{owner_id}/traces/{trace_id}/content-access",
            headers=owner_headers,
            json={"reason": "support request"},
        )
    ).status_code == 404
    accessed = await first.post(
        f"/api/v1/admin/users/{owner_id}/traces/{protected_trace_id}/content-access",
        headers=owner_headers,
        json={"reason": "customer-approved diagnostic investigation"},
    )
    assert accessed.status_code == 200
    assert "[REDACTED]" in accessed.json()[0]["redacted_content"]
    async with database.sessions() as db:
        assert (
            await db.scalar(
                select(func.count(TraceContentAudit.id)).where(
                    TraceContentAudit.owner_id == owner_id
                )
            )
            == 1
        )

    disabled = await first.patch(
        "/api/v1/preferences",
        json={"metadata_tracing_enabled": False, "history_enabled": False},
        headers=owner_headers,
    )
    assert disabled.json()["trace_content_enabled"] is True
    rejected = await first.post(
        "/api/v1/traces/ingest",
        headers=owner_headers,
        json={"spans": [{"trace_id": str(uuid4()), "span_id": str(uuid4()), "name": "disabled"}]},
    )
    assert rejected.status_code == 403
    assert (
        await first.post(
            "/api/v1/conversations",
            json={"title": "disabled", "messages": [{"role": "user", "content": "new text"}]},
            headers=owner_headers,
        )
    ).status_code == 403
    assert (
        await first.get(f"/api/v1/conversations/{conversation_id}", headers=owner_headers)
    ).status_code == 200

    async with database.sessions.begin() as db:
        await db.execute(
            update(Conversation)
            .where(Conversation.id == UUID(conversation_id))
            .values(expires_at=now - timedelta(seconds=1))
        )
        await db.execute(
            update(TraceSpan)
            .where(TraceSpan.user_id == owner_id, TraceSpan.trace_id == protected_trace_id)
            .values(expires_at=now - timedelta(seconds=1))
        )
    async with database.sessions() as db:
        await purge_expired(db, now)
    assert (
        await first.get(f"/api/v1/conversations/{conversation_id}", headers=owner_headers)
    ).status_code == 404
    assert (
        await first.get(f"/api/v1/traces/{protected_trace_id}", headers=owner_headers)
    ).status_code == 404


async def test_ingestion_bounds_cross_batch_cycles_and_metadata_only_retries(services, google):
    client, _, database, _ = services
    user = await sign_in(client, google, uuid4().hex)
    headers = bearer(user)
    trace_id = str(uuid4())
    first, second, third = (str(uuid4()) for _ in range(3))
    endpoint = "/api/v1/traces/ingest"
    assert (
        await client.post(
            endpoint,
            content=b" " * (2_097_152 + 1),
            headers={
                **headers,
                "Content-Type": "application/json",
            },
        )
    ).status_code == 413
    initial = {
        "trace_id": trace_id,
        "span_id": first,
        "parent_span_id": second,
        "name": "agent.run",
    }
    assert (
        await client.post(endpoint, json={"spans": [initial]}, headers=headers)
    ).status_code == 200
    assert (
        await client.patch(
            "/api/v1/preferences", json={"trace_content_enabled": True}, headers=headers
        )
    ).status_code == 200
    body = {
        "spans": [
            {
                "trace_id": trace_id,
                "span_id": second,
                "parent_span_id": first,
                "name": "agent.model",
            },
            {
                "trace_id": trace_id,
                "span_id": third,
                "parent_span_id": second,
                "name": "agent.tool",
            },
        ]
    }
    # The submitted batch is acyclic by itself. The earlier batch supplied the edge back to second.
    mixed = await client.post(endpoint, json=body, headers=headers)
    assert mixed.json() == {"accepted": 2, "duplicates": 0}
    retry = await client.post(
        endpoint,
        json={
            "spans": [
                initial | {"content": "do not backfill"},
                {
                    "trace_id": trace_id,
                    "span_id": str(uuid4()),
                    "name": "agent.tool",
                },
            ]
        },
        headers=headers,
    )
    assert retry.json() == {"accepted": 1, "duplicates": 1}

    trace = (await client.get(f"/api/v1/traces/{trace_id}", headers=headers)).json()
    parents = {span["span_id"]: span["parent_span_id"] for span in trace["spans"]}
    assert trace["partial"] is True
    assert parents[first] is None or parents[second] is None
    owner_id = UUID((await client.get("/api/v1/me", headers=headers)).json()["id"])
    async with database.sessions() as db:
        assert await db.get(TraceContent, (owner_id, UUID(first))) is None


async def test_sampling_drops_entire_trace_without_persisting_spans(services, google):
    client, _, database, _ = services
    headers = bearer(await sign_in(client, google, uuid4().hex))
    owner_id = UUID((await client.get("/api/v1/me", headers=headers)).json()["id"])
    span_id = uuid4()
    batch = TraceBatch.model_validate(
        {
            "spans": [{"trace_id": uuid4(), "span_id": span_id, "name": "agent.run"}],
        }
    )
    async with database.sessions() as db:
        assert await ingest_spans(db, owner_id, batch, 30, 0) == (0, 0, 1, True)
        assert await db.get(TraceSpan, (owner_id, span_id)) is None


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
