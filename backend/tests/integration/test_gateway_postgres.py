import os
from collections.abc import AsyncIterator
from datetime import UTC, datetime

import pytest
import pytest_asyncio
from sqlalchemy import text

from app.auth.models import User
from app.auth.tokens import digest
from app.core.config import Settings
from app.core.identifiers import new_uuid7
from app.db.session import Database
from app.gateway.models import CallJob
from app.gateway.schemas import (
    CallEventIn,
    CallResultIn,
    DeviceHeartbeatRequest,
    DeviceRegisterRequest,
    DeviceSimInput,
)
from app.gateway.service import (
    authenticate_device,
    get_device_status,
    list_user_devices,
    record_call_event,
    register_device,
    revoke_device,
    store_call_result,
    sync_device_readiness,
)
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
async def gateway_db() -> AsyncIterator[Database]:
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
async def test_gateway_end_to_end_postgres(gateway_db: Database) -> None:
    async with gateway_db.sessions() as session:
        user = User(
            id=new_uuid7(),
            google_issuer="https://accounts.google.com",
            google_subject_digest=digest("sub_gateway_test"),
            email="gateway@example.test",
            created_at=datetime.now(UTC),
        )
        session.add(user)
        await session.commit()

        reg = await register_device(
            session,
            user.id,
            DeviceRegisterRequest(
                name="Pixel 9 Pro",
                is_default=True,
                sims=[
                    DeviceSimInput(
                        sim_id="sim_001", carrier="Jio", label="SIM 1", is_default=True
                    )
                ],
            ),
        )
        assert reg.device_token.startswith("dloc_")

        authed = await authenticate_device(session, reg.device_token)
        assert authed is not None
        assert authed.id == reg.device_id

        job = CallJob(
            call_id=new_uuid7(),
            user_id=user.id,
            device_id=reg.device_id,
            phone_number="+919876543210",
            objective="Ask appointment availability",
            created_at=datetime.now(UTC),
        )
        session.add(job)
        await session.commit()

        _, pending = await sync_device_readiness(
            session,
            authed,
            DeviceHeartbeatRequest(
                call_state="idle",
                ai_enabled=True,
                voice_model_ready=True,
                audio_helper_ready=True,
                default_dialer=True,
                remote_calling_enabled=True,
                queued_calls=0,
            ),
        )
        assert len(pending) == 1
        assert pending[0].call_id == job.call_id

        devices = await list_user_devices(session, user.id)
        assert len(devices) == 1
        assert devices[0].availability == "available"

        status = await get_device_status(session, user.id, reg.device_id)
        assert status is not None
        assert status.can_make_call is True

        updated_job = await record_call_event(
            session,
            authed,
            job.call_id,
            CallEventIn(
                seq=1,
                event_type="state_changed",
                status="in_progress",
                phone_state="active",
                agent_state="listening",
            ),
        )
        assert updated_job is not None
        assert updated_job.status == "in_progress"

        res = await store_call_result(
            session,
            authed,
            job.call_id,
            CallResultIn(
                outcome="objective_achieved",
                summary="Tomorrow at 11 AM.",
                key_findings=["11 AM available"],
                transcript_available=True,
            ),
        )
        assert res is not None
        assert res.outcome == "objective_achieved"

        assert await revoke_device(session, user.id, reg.device_id) is True
        assert await authenticate_device(session, reg.device_token) is None
