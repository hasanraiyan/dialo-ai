import os
from collections.abc import AsyncIterator
from datetime import UTC, datetime, timedelta
from unittest.mock import AsyncMock

import pytest
import pytest_asyncio
from sqlalchemy import select, text

from app.auth.models import User
from app.auth.tokens import digest
from app.core.config import Settings
from app.core.identifiers import new_uuid7
from app.db.session import Database
from app.gateway.models import CallJob, CallResult
from app.gateway.scheduler import run_scheduler_tick
from app.gateway.schemas import (
    DeviceHeartbeatRequest,
    DeviceReconcileRequest,
    DeviceRegisterRequest,
    ReconcileCallItem,
)
from app.gateway.service import (
    DeviceConnectionHub,
    authenticate_device,
    reconcile_device_calls,
    register_device,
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
async def sched_db() -> AsyncIterator[Database]:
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
async def test_scheduler_dispatch_expiry_recovery_and_purge(sched_db: Database) -> None:
    async with sched_db.sessions() as session:
        now = datetime.now(UTC)
        user = User(
            id=new_uuid7(),
            google_issuer="https://accounts.google.com",
            google_subject_digest=digest("sub_sched_test"),
            email="sched@example.test",
            created_at=now,
        )
        session.add(user)
        await session.commit()

        reg_online = await register_device(
            session, user.id, DeviceRegisterRequest(name="Online Phone", is_default=True)
        )
        dev_online = await authenticate_device(session, reg_online.device_token)
        assert dev_online is not None
        await sync_device_readiness(
            session,
            dev_online,
            DeviceHeartbeatRequest(call_state="idle", ai_enabled=True),
            online=True,
        )

        reg_offline = await register_device(
            session, user.id, DeviceRegisterRequest(name="Offline Phone", is_default=False)
        )
        dev_offline = await authenticate_device(session, reg_offline.device_token)
        assert dev_offline is not None

        # 1. Due scheduled job on online device
        job_due = CallJob(
            call_id=new_uuid7(),
            user_id=user.id,
            device_id=dev_online.id,
            phone_number="+919876543210",
            objective="Due scheduled call",
            status="scheduled",
            scheduled_at=now - timedelta(seconds=5),
            expires_at=now + timedelta(minutes=10),
            created_at=now - timedelta(minutes=5),
        )
        # 2. Expired queued job
        job_expired = CallJob(
            call_id=new_uuid7(),
            user_id=user.id,
            device_id=dev_online.id,
            phone_number="+919876543211",
            objective="Expired queued call",
            status="queued",
            expires_at=now - timedelta(seconds=10),
            created_at=now - timedelta(minutes=15),
        )
        # 3. Active call on offline device -> marked interrupted (never retried)
        job_uncertain = CallJob(
            call_id=new_uuid7(),
            user_id=user.id,
            device_id=dev_offline.id,
            phone_number="+919876543212",
            objective="Uncertain call",
            status="in_progress",
            phone_state="active",
            agent_state="listening",
            created_at=now - timedelta(minutes=3),
        )
        session.add_all([job_due, job_expired, job_uncertain])
        await session.flush()

        # 4. Expired CallResult -> purged
        old_result = CallResult(
            call_id=job_expired.call_id,
            outcome="failed",
            summary="Old",
            retention_expires_at=now - timedelta(minutes=1),
            created_at=now - timedelta(hours=25),
            updated_at=now - timedelta(hours=25),
        )
        session.add(old_result)
        await session.commit()

        hub = DeviceConnectionHub()
        ws = AsyncMock()
        await hub.register(dev_online.id, ws)

        stats = await run_scheduler_tick(session, hub, now=now)
        assert stats.dispatched == 1
        assert stats.expired == 1
        assert stats.marked_uncertain == 1
        assert stats.purged_results == 1
        ws.send_json.assert_awaited_once()

        refreshed_due = await session.scalar(
            select(CallJob).where(CallJob.call_id == job_due.call_id)
        )
        assert refreshed_due is not None and refreshed_due.status == "accepted"

        refreshed_exp = await session.scalar(
            select(CallJob).where(CallJob.call_id == job_expired.call_id)
        )
        assert refreshed_exp is not None and refreshed_exp.status == "expired"

        refreshed_unc = await session.scalar(
            select(CallJob).where(CallJob.call_id == job_uncertain.call_id)
        )
        assert refreshed_unc is not None and refreshed_unc.status == "interrupted"

        # 5. Device reconnects and reconciles the interrupted call
        reconciled = await reconcile_device_calls(
            session,
            dev_offline,
            DeviceReconcileRequest(
                calls=[
                    ReconcileCallItem(
                        call_id=job_uncertain.call_id,
                        status="completed",
                        phone_state="disconnected",
                        agent_state="stopped",
                        ended_by="ai",
                    )
                ]
            ),
        )
        assert reconciled == [job_uncertain.call_id]
        final_unc = await session.scalar(
            select(CallJob).where(CallJob.call_id == job_uncertain.call_id)
        )
        assert final_unc is not None and final_unc.status == "completed"
