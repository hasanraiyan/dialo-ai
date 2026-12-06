"""PostgreSQL-backed delivery to the process that owns a device WebSocket."""

import asyncio
import logging
from collections import defaultdict
from collections.abc import Callable, Sequence
from contextlib import suppress
from datetime import UTC, datetime, timedelta
from uuid import UUID, uuid4

from sqlalchemy import and_, delete, select
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.ext.asyncio import AsyncSession
from starlette.websockets import WebSocket

from app.core.identifiers import new_uuid7
from app.db.session import Database
from app.gateway.models import Device, DeviceSocketCommand, DeviceSocketLease
from app.gateway.service import DeviceConnectionHub, set_device_offline

_logger = logging.getLogger(__name__)
_LEASE_TTL = timedelta(seconds=90)
_COMMAND_TTL = timedelta(seconds=10)


class PostgresDeviceConnectionHub(DeviceConnectionHub):
    def __init__(self, database: Callable[[], Database]) -> None:
        super().__init__()
        self._database = database
        self._owner_id = uuid4()
        self._leases: dict[WebSocket, UUID] = {}

    async def register(self, device_id: UUID, ws: WebSocket, *, native_calls: bool = False) -> None:
        lease_id = uuid4()
        lease = insert(DeviceSocketLease).values(
            device_id=device_id,
            lease_id=lease_id,
            owner_id=self._owner_id,
            expires_at=datetime.now(UTC) + _LEASE_TTL,
            native_calls=native_calls,
        )
        async with self._database().sessions.begin() as db:
            await db.execute(
                lease.on_conflict_do_update(
                    index_elements=[DeviceSocketLease.device_id],
                    set_={
                        "lease_id": lease.excluded.lease_id,
                        "owner_id": lease.excluded.owner_id,
                        "expires_at": lease.excluded.expires_at,
                        "native_calls": lease.excluded.native_calls,
                    },
                )
            )
        self._leases[ws] = lease_id
        await super().register(device_id, ws, native_calls=native_calls)

    async def owns_socket(
        self, device_id: UUID, ws: WebSocket, db: AsyncSession, *, renew: bool = False
    ) -> bool:
        lease_id = self._leases.get(ws)
        if lease_id is None or not await super().owns_socket(device_id, ws, db):
            return False
        now = datetime.now(UTC)
        lease = await db.scalar(
            select(DeviceSocketLease)
            .join(Device, Device.id == DeviceSocketLease.device_id)
            .where(
                DeviceSocketLease.device_id == device_id,
                DeviceSocketLease.lease_id == lease_id,
                DeviceSocketLease.expires_at > now,
                Device.revoked_at.is_(None),
            )
            .with_for_update(of=DeviceSocketLease)
        )
        if lease is not None and renew:
            lease.expires_at = now + _LEASE_TTL
        return lease is not None

    async def disconnect_socket(self, device_id: UUID, ws: WebSocket, db: AsyncSession) -> None:
        self.unregister(device_id, ws)
        lease_id = self._leases.pop(ws, None)
        if lease_id is None:
            return
        deleted = await db.scalar(
            delete(DeviceSocketLease)
            .where(
                DeviceSocketLease.device_id == device_id,
                DeviceSocketLease.lease_id == lease_id,
            )
            .returning(DeviceSocketLease.device_id)
        )
        if deleted is not None:
            await set_device_offline(db, device_id)

    async def native_available(self, device_id: UUID, db: AsyncSession | None = None) -> bool:
        if db is not None:
            return await self._route(db, device_id, require_native=True) is not None
        async with self._database().sessions() as session:
            return await self._route(session, device_id, require_native=True) is not None

    async def _route(
        self, db: AsyncSession, device_id: UUID, *, require_native: bool
    ) -> DeviceSocketLease | None:
        query = (
            select(DeviceSocketLease)
            .join(Device, Device.id == DeviceSocketLease.device_id)
            .where(
                DeviceSocketLease.device_id == device_id,
                DeviceSocketLease.expires_at > datetime.now(UTC),
                Device.revoked_at.is_(None),
            )
        )
        if require_native:
            query = query.where(DeviceSocketLease.native_calls.is_(True))
        return (await db.scalars(query)).one_or_none()

    async def send_command(
        self, device_id: UUID, message: dict[str, object], *, require_native: bool = False
    ) -> bool:
        try:
            async with self._database().sessions.begin() as db:
                lease = await self._route(db, device_id, require_native=require_native)
                if lease is None:
                    return False
                db.add(
                    DeviceSocketCommand(
                        id=new_uuid7(),
                        device_id=device_id,
                        lease_id=lease.lease_id,
                        owner_id=lease.owner_id,
                        message=message,
                        expires_at=datetime.now(UTC) + _COMMAND_TTL,
                    )
                )
        except SQLAlchemyError:
            _logger.warning("device_command_enqueue_failed")
            return False
        return True

    async def deliver_commands(self) -> int:
        if not self._leases:
            return 0
        async with self._database().sessions.begin() as db:
            now = datetime.now(UTC)
            commands = (
                await db.scalars(
                    select(DeviceSocketCommand)
                    .join(
                        DeviceSocketLease,
                        and_(
                            DeviceSocketLease.device_id == DeviceSocketCommand.device_id,
                            DeviceSocketLease.lease_id == DeviceSocketCommand.lease_id,
                        ),
                    )
                    .join(Device, Device.id == DeviceSocketCommand.device_id)
                    .where(
                        DeviceSocketCommand.owner_id == self._owner_id,
                        DeviceSocketCommand.expires_at > now,
                        DeviceSocketLease.expires_at > now,
                        Device.revoked_at.is_(None),
                    )
                    .order_by(DeviceSocketCommand.id)
                    .limit(32)
                    .with_for_update(of=DeviceSocketCommand, skip_locked=True)
                )
            ).all()
            for command in commands:
                await db.delete(command)

        # Commit the claim before network I/O. An ambiguous send is never requeued.
        by_device: dict[UUID, list[DeviceSocketCommand]] = defaultdict(list)
        for command in commands:
            by_device[command.device_id].append(command)
        return sum(
            await asyncio.gather(*(self._deliver_device(batch) for batch in by_device.values()))
        )

    async def _deliver_device(self, commands: Sequence[DeviceSocketCommand]) -> int:
        sent = 0
        for command in commands:
            ws = self._connections.get(command.device_id)
            if ws is None or self._leases.get(ws) != command.lease_id:
                continue
            if datetime.now(UTC) >= command.expires_at:
                continue
            try:
                async with asyncio.timeout(1):
                    if await self._send_local(command.device_id, command.message):
                        sent += 1
            except TimeoutError:
                # Close the unhealthy socket so it can reconnect and reconcile.
                self.unregister(command.device_id, ws)
                with suppress(Exception):
                    async with asyncio.timeout(1):
                        await ws.close(code=1011)
        return sent

    async def run(self) -> None:
        while True:
            try:
                await self.deliver_commands()
            except SQLAlchemyError:
                _logger.warning("device_command_delivery_unavailable")
            await asyncio.sleep(0.25)


async def reap_expired_routes(db: AsyncSession, now: datetime) -> None:
    await db.execute(delete(DeviceSocketCommand).where(DeviceSocketCommand.expires_at <= now))
    expired = (
        await db.scalars(
            select(DeviceSocketLease)
            .where(DeviceSocketLease.expires_at <= now)
            .with_for_update(skip_locked=True)
        )
    ).all()
    for lease in expired:
        device = await db.get(Device, lease.device_id)
        if device is not None:
            device.online = False
            device.updated_at = now
        await db.delete(lease)
