import asyncio
import base64
import hashlib
import os
from collections.abc import AsyncIterator
from datetime import UTC, datetime, timedelta
from unittest.mock import AsyncMock
from uuid import UUID

import pytest
import pytest_asyncio
from sqlalchemy import text
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.models import User
from app.auth.tokens import digest
from app.core.config import Settings
from app.core.identifiers import new_uuid7
from app.db.session import Database
from app.gateway.schemas import DeviceHeartbeatRequest, DeviceRegisterRequest, DeviceSimInput
from app.gateway.service import (
    DeviceConnectionHub,
    authenticate_device,
    list_pending_jobs_for_device,
    register_device,
    sync_device_readiness,
)
from app.mcp_oauth.schemas import ConsentRequest, DynamicClientRegisterRequest
from app.mcp_oauth.service import (
    exchange_authorization_code,
    issue_consent_and_code,
    refresh_access_token,
    register_dcr_client,
    revoke_token_or_grant,
)
from app.mcp_oauth.verifier import verify_mcp_access_token
from app.mcp_server.tools import (
    tool_cancel_call,
    tool_get_call_result,
    tool_get_call_status,
    tool_get_call_transcript,
    tool_get_device_status,
    tool_list_calls,
    tool_list_devices,
    tool_make_call,
    tool_schedule_call,
)
from app.telephony import service as telephony
from tests.postgres_fixtures import alembic, isolated_url

pytestmark = pytest.mark.postgres


def _test_settings() -> Settings:
    raw_url = os.environ.get("DIALO_TEST_DATABASE_URL")
    if not raw_url:
        pytest.skip("DIALO_TEST_DATABASE_URL is unset.")
    return Settings(
        environment="test",
        database_url=isolated_url(raw_url),
        database_tls="disable",
    )


@pytest_asyncio.fixture
async def mcp_db() -> AsyncIterator[Database]:
    settings = _test_settings()
    alembic(settings, "upgrade", "head")
    db = Database(settings)
    try:
        async with db.engine.begin() as conn:
            await conn.execute(text("TRUNCATE TABLE users CASCADE"))
        yield db
    finally:
        await db.close()


@pytest.mark.asyncio
async def test_mcp_oauth_and_nine_tools_postgres(
    mcp_db: Database, monkeypatch: pytest.MonkeyPatch
) -> None:
    async with mcp_db.sessions() as session:
        user = User(
            id=new_uuid7(),
            google_issuer="https://accounts.google.com",
            google_subject_digest=digest("sub_mcp_test"),
            email="mcp@example.test",
            created_at=datetime.now(UTC),
        )
        session.add(user)
        await session.commit()

        # 1. Register a device and mark it online & ready
        reg_dev = await register_device(
            session,
            user.id,
            DeviceRegisterRequest(
                name="Galaxy S25",
                is_default=True,
                sims=[
                    DeviceSimInput(
                        sim_id="sim_1", carrier="Jio", label="SIM 1", is_default=True
                    )
                ],
            ),
        )
        dev = await authenticate_device(session, reg_dev.device_token)
        assert dev is not None
        await sync_device_readiness(
            session,
            dev,
            DeviceHeartbeatRequest(
                call_state="idle",
                ai_enabled=True,
                voice_model_ready=True,
                audio_helper_ready=True,
                default_dialer=True,
                remote_calling_enabled=True,
            ),
        )

        # 2. OAuth DCR + Consent + PKCE Token Exchange + Refresh + Verify
        dcr = await register_dcr_client(
            session,
            DynamicClientRegisterRequest(
                client_name="ChatGPT",
                redirect_uris=["https://chatgpt.com/connector_platform_oauth_redirect"],
                scope="devices:read calls:read calls:write calls:schedule transcripts:read",
            ),
        )
        verifier = "verifier_" + "x" * 40
        challenge = (
            base64.urlsafe_b64encode(hashlib.sha256(verifier.encode("ascii")).digest())
            .rstrip(b"=")
            .decode("ascii")
        )
        consent = await issue_consent_and_code(
            session,
            user.id,
            ConsentRequest(
                client_id=dcr.client_id,
                redirect_uri="https://chatgpt.com/connector_platform_oauth_redirect",
                code_challenge=challenge,
                scopes=[
                    "devices:read",
                    "calls:read",
                    "calls:write",
                    "calls:schedule",
                    "transcripts:read",
                ],
                require_call_approval=False,
            ),
        )
        assert consent.code is not None
        tokens = await exchange_authorization_code(
            session,
            code=consent.code,
            client_id=dcr.client_id,
            redirect_uri="https://chatgpt.com/connector_platform_oauth_redirect",
            code_verifier=verifier,
        )
        assert tokens.refresh_token is not None

        refreshed = await refresh_access_token(
            session, refresh_token=tokens.refresh_token, client_id=dcr.client_id
        )
        verified = await verify_mcp_access_token(session, refreshed.access_token)
        assert verified is not None
        assert verified.claims is not None

        scopes = set(verified.scopes)
        grant_id = verified.claims["grant_id"]

        # 3. Exercise all 9 MCP telephony tools
        hub = DeviceConnectionHub()
        ws = AsyncMock()
        await hub.register(dev.id, ws)

        devs = await tool_list_devices(session, user_id=user.id, scopes=scopes)
        assert len(devs["devices"]) == 1  # type: ignore[arg-type]

        dev_status = await tool_get_device_status(session, user_id=user.id, scopes=scopes)
        assert dev_status["can_make_call"] is True

        # Both requests must reach the create path before either can insert.
        barrier = asyncio.Barrier(2)
        enforce_quota = telephony.enforce_daily_quota

        async def synchronized_quota(
            db: AsyncSession, user_id: UUID, now: datetime
        ) -> None:
            await enforce_quota(db, user_id, now)
            await asyncio.wait_for(barrier.wait(), timeout=5)

        async def create() -> dict[str, object]:
            async with mcp_db.sessions() as request_db:
                return await tool_make_call(
                    request_db,
                    hub,
                    user_id=user.id,
                    client_id=dcr.client_id,
                    grant_id=grant_id,
                    scopes=scopes,
                    require_call_approval=False,
                    phone_number="+919876543210",
                    objective="Ask about appointment availability",
                    idempotency_key="idem_mcp_1",
                )

        with monkeypatch.context() as patch:
            patch.setattr(telephony, "enforce_daily_quota", synchronized_quota)
            made, concurrent_retry = await asyncio.gather(create(), create())

        assert made["status"] == "accepted"
        call_id = str(made["call_id"])
        assert concurrent_retry["call_id"] == call_id
        ws.send_json.assert_awaited_once()

        # Idempotent retry returns same call_id
        retried = await tool_make_call(
            session,
            hub,
            user_id=user.id,
            client_id=dcr.client_id,
            grant_id=grant_id,
            scopes=scopes,
            require_call_approval=False,
            phone_number="+919876543210",
            objective="Ask about appointment availability",
            idempotency_key="idem_mcp_1",
        )
        assert retried["call_id"] == call_id

        status = await tool_get_call_status(
            session, user_id=user.id, scopes=scopes, call_id=call_id
        )
        assert status["status"] == "accepted"

        result = await tool_get_call_result(
            session, user_id=user.id, scopes=scopes, call_id=call_id
        )
        assert result["status"] == "result_pending"

        transcript = await tool_get_call_transcript(
            session, user_id=user.id, scopes=scopes, call_id=call_id
        )
        assert transcript["transcript"] == []

        future_time = (datetime.now(UTC) + timedelta(hours=2)).isoformat()
        scheduled = await tool_schedule_call(
            session,
            user_id=user.id,
            client_id=dcr.client_id,
            grant_id=grant_id,
            scopes=scopes,
            phone_number="+919876543211",
            objective="Check order status",
            scheduled_at=future_time,
        )
        assert scheduled["status"] == "scheduled"

        listed = await tool_list_calls(
            session, user_id=user.id, client_id=dcr.client_id, scopes=scopes
        )
        assert len(listed["calls"]) == 2  # type: ignore[arg-type]

        cancelled = await tool_cancel_call(
            session, hub, user_id=user.id, scopes=scopes, call_id=call_id
        )
        assert cancelled["status"] == "cancelled"

        async def native_call() -> dict[str, object]:
            return await tool_make_call(
                session,
                hub,
                user_id=user.id,
                client_id=dcr.client_id,
                grant_id=grant_id,
                scopes=scopes,
                require_call_approval=True,
                phone_number="+919876543210",
                mode="native",
                sim_id="sim_1",
                idempotency_key="native_mcp_1",
            )

        with pytest.raises(ValueError, match="native call support"):
            await native_call()

        await sync_device_readiness(
            session,
            dev,
            DeviceHeartbeatRequest(default_dialer=True, remote_calling_enabled=True),
        )
        await hub.register(dev.id, ws, native_calls=True)
        status = await tool_get_device_status(session, user_id=user.id, scopes=scopes, hub=hub)
        assert status["supports_native_calls"] is True
        assert status["can_make_call"] is False

        ws.reset_mock()
        native = await native_call()
        assert native["status"] == "awaiting_approval"
        native_id = UUID(str(native["call_id"]))
        command = ws.send_json.await_args.args[0]
        assert command["type"] == "approval_required"
        assert command["call"]["mode"] == "native"
        assert command["call"]["sim_id"] == "sim_1"

        assert not await list_pending_jobs_for_device(session, dev.id)
        pending = await list_pending_jobs_for_device(session, dev.id, native_calls=True)
        assert [(job.call_id, job.mode, job.requires_approval) for job in pending] == [
            (native_id, "native", True)
        ]

        legacy_ws = AsyncMock()
        await hub.register(dev.id, legacy_ws)
        assert not await hub.send_command(dev.id, command, require_native=True)
        legacy_ws.send_json.assert_not_awaited()

        await hub.register(dev.id, ws, native_calls=True)
        cancelled = await tool_cancel_call(
            session, hub, user_id=user.id, scopes=scopes, call_id=str(native_id)
        )
        assert cancelled["cancelled"] is True
        assert ws.send_json.await_args.args[0]["type"] == "cancel_call"
        assert not await list_pending_jobs_for_device(session, dev.id, native_calls=True)

        # 4. Revoke token and verify rejection
        await revoke_token_or_grant(session, token=refreshed.access_token)
        assert await verify_mcp_access_token(session, refreshed.access_token) is None
