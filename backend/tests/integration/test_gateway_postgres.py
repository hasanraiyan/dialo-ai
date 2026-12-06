import asyncio
import os
from collections.abc import AsyncIterator
from datetime import UTC, datetime, timedelta
from unittest.mock import AsyncMock

import pytest
import pytest_asyncio
from sqlalchemy import text

from app.auth.models import User
from app.auth.tokens import digest
from app.core.config import Settings
from app.core.identifiers import new_uuid7
from app.db.session import Database
from app.gateway.models import CallJob, Device
from app.gateway.routing import PostgresDeviceConnectionHub, reap_expired_routes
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


@pytest.mark.asyncio
async def test_cross_instance_device_dispatch_and_lease_replacement(gateway_db: Database) -> None:
    async with gateway_db.sessions() as db:
        owner = User(
            id=new_uuid7(),
            google_issuer="https://accounts.google.com",
            google_subject_digest=digest("gateway-routing-owner"),
            email="routing@example.test",
            created_at=datetime.now(UTC),
        )
        db.add(owner)
        await db.commit()
        result = await register_device(db, owner.id, DeviceRegisterRequest(name="Routed phone"))
        device_id = result.device_id
        device = await db.get(Device, device_id)
        assert device is not None
        device.online = True
        await db.commit()

    first_worker = PostgresDeviceConnectionHub(lambda: gateway_db)
    second_worker = PostgresDeviceConnectionHub(lambda: gateway_db)
    old_socket, new_socket = AsyncMock(), AsyncMock()
    await first_worker.register(device_id, old_socket, native_calls=True)

    assert await second_worker.native_available(device_id)
    command = {"type": "execute_call", "call": {"call_id": str(new_uuid7()), "mode": "native"}}
    assert await second_worker.send_command(device_id, command, require_native=True)
    assert await second_worker.deliver_commands() == 0
    assert await first_worker.deliver_commands() == 1
    assert await first_worker.deliver_commands() == 0
    old_socket.send_json.assert_awaited_once_with(command)

    # A command queued against the old lease cannot reach the new socket.
    assert await second_worker.send_command(device_id, command, require_native=True)
    await second_worker.register(device_id, new_socket)
    async with gateway_db.sessions() as db:
        assert not await first_worker.owns_socket(device_id, old_socket, db, renew=True)
        await first_worker.disconnect_socket(device_id, old_socket, db)
    async with gateway_db.sessions() as db:
        assert await second_worker.owns_socket(device_id, new_socket, db, renew=True)
        device = await db.get(Device, device_id)
        assert device is not None and device.online
        await db.commit()
    assert not await first_worker.native_available(device_id)
    assert not await first_worker.send_command(device_id, command, require_native=True)
    assert await first_worker.deliver_commands() == 0
    assert await second_worker.deliver_commands() == 0
    new_socket.send_json.assert_not_awaited()

    cancel = {"type": "cancel_call", "call_id": "existing-id"}
    assert await first_worker.send_command(device_id, cancel)
    assert await second_worker.deliver_commands() == 1
    new_socket.send_json.assert_awaited_once_with(cancel)
    async with gateway_db.sessions.begin() as db:
        await reap_expired_routes(db, datetime.now(UTC) + timedelta(minutes=2))
    async with gateway_db.sessions() as db:
        assert not await second_worker.owns_socket(device_id, new_socket, db)
        device = await db.get(Device, device_id)
        assert device is not None and not device.online


@pytest.mark.asyncio
async def test_beta_size_command_routing(gateway_db: Database) -> None:
    async with gateway_db.sessions() as db:
        user_id = new_uuid7()
        db.add(
            User(
                id=user_id,
                google_issuer="https://accounts.google.com",
                google_subject_digest=digest("beta-routing-owner"),
                created_at=datetime.now(UTC),
            )
        )
        await db.commit()
        devices = [
            await register_device(db, user_id, DeviceRegisterRequest(name=f"Phone {index}"))
            for index in range(100)
        ]

    workers = [PostgresDeviceConnectionHub(lambda: gateway_db) for _ in range(2)]
    sockets = [AsyncMock() for _ in devices]
    for index, (device, ws) in enumerate(zip(devices, sockets, strict=True)):
        await workers[index % 2].register(device.device_id, ws, native_calls=True)

    commands: list[dict[str, object]] = [
        {"type": "execute_call", "call": {"call_id": str(new_uuid7()), "mode": "native"}}
        for _ in range(25)
    ]
    for index, command in enumerate(commands):
        serving_worker = workers[(index + 1) % 2]
        assert await serving_worker.send_command(
            devices[index].device_id, command, require_native=True
        )

    assert sum(await asyncio.gather(*(worker.deliver_commands() for worker in workers))) == 25
    assert sum(await asyncio.gather(*(worker.deliver_commands() for worker in workers))) == 0
    for ws, command in zip(sockets[:25], commands, strict=True):
        ws.send_json.assert_awaited_once_with(command)
    for ws in sockets[25:]:
        ws.send_json.assert_not_awaited()
