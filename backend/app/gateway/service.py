import asyncio
import json
import logging
from datetime import UTC, datetime, timedelta
from secrets import token_urlsafe
from uuid import UUID, uuid4

from fastapi import WebSocket
from sqlalchemy import Select, select, update
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.tokens import digest
from app.core.identifiers import new_uuid7
from app.gateway.models import (
    CallAuditLog,
    CallEvent,
    CallJob,
    CallResult,
    Device,
    DeviceCredential,
    DeviceSim,
)
from app.gateway.schemas import (
    TERMINAL_CALL_STATUSES,
    CallEventIn,
    CallJobStatusOut,
    CallResultIn,
    DeviceHeartbeatRequest,
    DeviceReconcileRequest,
    DeviceRegisterRequest,
    DeviceRegisterResponse,
    DeviceSimInput,
    DeviceSimOut,
    DeviceStatusOut,
    DeviceSummaryOut,
    PendingCallJobOut,
)

_logger = logging.getLogger(__name__)

_ACTIVE_DISPATCH_STATUSES = ("accepted", "queued", "awaiting_approval")


def _utcnow() -> datetime:
    return datetime.now(UTC)


def _new_device_token() -> str:
    return f"dloc_{token_urlsafe(32)}"


def _can_make_call(device: Device) -> bool:
    return (
        device.revoked_at is None
        and device.online
        and device.call_state == "idle"
        and device.ai_enabled
        and device.voice_model_ready
        and device.audio_helper_ready
        and device.default_dialer
        and device.remote_calling_enabled
    )


class DeviceConnectionHub:
    """In-memory WebSocket connection registry for online Android devices."""

    def __init__(self) -> None:
        self._native_connections: set[WebSocket] = set()
        self._connections: dict[UUID, WebSocket] = {}
        self._pending_requests: dict[UUID, dict[str, asyncio.Future[dict[str, object]]]] = {}

    async def register(
        self, device_id: UUID, ws: WebSocket, *, native_calls: bool = False
    ) -> None:
        previous = self._connections.get(device_id)
        if previous is not None and previous is not ws:
            try:
                await previous.close(code=1000)
            except Exception:
                _logger.debug("gateway_ws_close_previous_failed", exc_info=True)
        if previous is not None:
            self._native_connections.discard(previous)
        self._connections[device_id] = ws
        if native_calls:
            self._native_connections.add(ws)

    def unregister(self, device_id: UUID, ws: WebSocket) -> None:
        self._native_connections.discard(ws)
        if self._connections.get(device_id) is ws:
            self._connections.pop(device_id, None)
            pending = self._pending_requests.pop(device_id, None)
            if pending:
                for fut in pending.values():
                    if not fut.done():
                        fut.set_exception(ConnectionError("Device disconnected"))

    def is_connected(self, device_id: UUID) -> bool:
        return device_id in self._connections

    def supports_native_calls(self, device_id: UUID) -> bool:
        ws = self._connections.get(device_id)
        return ws is not None and ws in self._native_connections

    async def native_available(self, device_id: UUID, db: AsyncSession | None = None) -> bool:
        return self.supports_native_calls(device_id)

    async def owns_socket(
        self, device_id: UUID, ws: WebSocket, db: AsyncSession, *, renew: bool = False
    ) -> bool:
        return self._connections.get(device_id) is ws

    async def disconnect_socket(self, device_id: UUID, ws: WebSocket, db: AsyncSession) -> None:
        active = self._connections.get(device_id) is ws
        self.unregister(device_id, ws)
        if active:
            await set_device_offline(db, device_id)

    async def send_command(
        self, device_id: UUID, message: dict[str, object], *, require_native: bool = False
    ) -> bool:
        return await self._send_local(device_id, message, require_native=require_native)

    async def _send_local(
        self, device_id: UUID, message: dict[str, object], *, require_native: bool = False
    ) -> bool:
        ws = self._connections.get(device_id)
        if ws is None or (require_native and ws not in self._native_connections):
            return False
        try:
            await ws.send_json(message)
            return True
        except Exception:
            _logger.warning("gateway_ws_send_failed", extra={"device_id": str(device_id)})
            self.unregister(device_id, ws)
            return False

    def resolve_request(
        self, device_id: UUID, request_id: str, payload: dict[str, object]
    ) -> bool:
        pending = self._pending_requests.get(device_id)
        if not pending:
            return False
        fut = pending.pop(request_id, None)
        if fut is None or fut.done():
            return False
        fut.set_result(payload)
        return True

    async def request_device(
        self,
        device_id: UUID,
        message: dict[str, object],
        *,
        timeout_seconds: float = 8.0,
    ) -> dict[str, object] | None:
        if not self.is_connected(device_id):
            return None
        request_id = str(uuid4())
        loop = asyncio.get_running_loop()
        fut: asyncio.Future[dict[str, object]] = loop.create_future()
        bucket = self._pending_requests.setdefault(device_id, {})
        bucket[request_id] = fut
        try:
            sent = await self._send_local(device_id, {**message, "request_id": request_id})
            if not sent:
                return None
            return await asyncio.wait_for(fut, timeout=timeout_seconds)
        except (TimeoutError, ConnectionError):
            return None
        finally:
            pending = self._pending_requests.get(device_id)
            if pending is not None:
                pending.pop(request_id, None)
                if not pending:
                    self._pending_requests.pop(device_id, None)


async def _replace_sims(
    db: AsyncSession, device_id: UUID, sims: list[DeviceSimInput]
) -> list[DeviceSimOut]:
    existing = (await db.scalars(select(DeviceSim).where(DeviceSim.device_id == device_id))).all()
    for row in existing:
        await db.delete(row)
    out: list[DeviceSimOut] = []
    has_default = any(s.is_default for s in sims)
    for idx, item in enumerate(sims):
        is_def = item.is_default or (not has_default and idx == 0)
        row = DeviceSim(
            id=new_uuid7(),
            device_id=device_id,
            sim_id=item.sim_id,
            carrier=item.carrier,
            label=item.label,
            is_default=is_def,
        )
        db.add(row)
        out.append(
            DeviceSimOut(
                sim_id=row.sim_id,
                carrier=row.carrier,
                label=row.label,
                is_default=row.is_default,
            )
        )
    return out


async def register_device(
    db: AsyncSession, user_id: UUID, payload: DeviceRegisterRequest
) -> DeviceRegisterResponse:
    now = _utcnow()
    has_existing_default = await db.scalar(
        select(Device.id).where(
            Device.user_id == user_id,
            Device.is_default.is_(True),
            Device.revoked_at.is_(None),
        )
    )
    is_default = payload.is_default or has_existing_default is None
    if is_default and has_existing_default is not None:
        await db.execute(
            update(Device)
            .where(Device.user_id == user_id, Device.is_default.is_(True))
            .values(is_default=False, updated_at=now)
        )

    device = Device(
        id=new_uuid7(),
        user_id=user_id,
        name=payload.name,
        is_default=is_default,
        online=False,
        last_seen_at=now,
        call_state="idle",
        fcm_token=payload.fcm_token,
        created_at=now,
        updated_at=now,
    )
    db.add(device)
    await db.flush()

    raw_token = _new_device_token()
    cred = DeviceCredential(
        id=new_uuid7(),
        device_id=device.id,
        token_digest=digest(raw_token),
        created_at=now,
    )
    db.add(cred)

    sims = await _replace_sims(db, device.id, payload.sims)
    db.add(
        CallAuditLog(
            id=new_uuid7(),
            user_id=user_id,
            device_id=device.id,
            actor_type="user",
            action="device_registered",
            detail_json=json.dumps({"name": payload.name}),
            created_at=now,
        )
    )
    await db.commit()
    return DeviceRegisterResponse(
        device_id=device.id,
        device_token=raw_token,
        name=device.name,
        is_default=device.is_default,
        sims=sims,
    )


async def authenticate_device(db: AsyncSession, raw_token: str) -> Device | None:
    if not raw_token or len(raw_token) > 256:
        return None
    token_hash = digest(raw_token)
    cred = await db.scalar(
        select(DeviceCredential).where(
            DeviceCredential.token_digest == token_hash,
            DeviceCredential.revoked_at.is_(None),
        )
    )
    if cred is None:
        return None
    device = await db.scalar(
        select(Device).where(Device.id == cred.device_id, Device.revoked_at.is_(None))
    )
    if device is None:
        return None
    cred.last_used_at = _utcnow()
    await db.commit()
    return device


async def sync_device_readiness(
    db: AsyncSession,
    device: Device,
    payload: DeviceHeartbeatRequest,
    *,
    online: bool = True,
    native_calls: bool = False,
) -> tuple[Device, list[PendingCallJobOut]]:
    now = _utcnow()
    device.online = online
    device.last_seen_at = now
    device.call_state = payload.call_state
    device.ai_enabled = payload.ai_enabled
    device.voice_model_ready = payload.voice_model_ready
    device.audio_helper_ready = payload.audio_helper_ready
    device.default_dialer = payload.default_dialer
    device.remote_calling_enabled = payload.remote_calling_enabled
    device.queued_calls = payload.queued_calls
    if payload.fcm_token is not None:
        device.fcm_token = payload.fcm_token
    device.updated_at = now

    if payload.sims is not None:
        await _replace_sims(db, device.id, payload.sims)

    pending = await list_pending_jobs_for_device(db, device.id, now=now, native_calls=native_calls)
    await db.commit()
    return device, pending


async def set_device_offline(db: AsyncSession, device_id: UUID) -> None:
    now = _utcnow()
    await db.execute(
        update(Device).where(Device.id == device_id).values(online=False, updated_at=now)
    )
    await db.commit()


async def list_pending_jobs_for_device(
    db: AsyncSession,
    device_id: UUID,
    *,
    now: datetime | None = None,
    native_calls: bool = False,
) -> list[PendingCallJobOut]:
    ts = now or _utcnow()
    rows = (
        await db.scalars(
            select(CallJob)
            .where(
                CallJob.device_id == device_id,
                CallJob.status.in_(_ACTIVE_DISPATCH_STATUSES),
            )
            .order_by(CallJob.created_at.asc())
        )
    ).all()
    out: list[PendingCallJobOut] = []
    for job in rows:
        if job.scheduled_at is not None and job.scheduled_at > ts:
            continue
        if job.expires_at is not None and job.expires_at <= ts:
            job.status = "expired"
            job.ended_at = ts
            job.failure_code = "expired_before_dispatch"
            continue
        if job.mode == "native" and not native_calls:
            continue
        out.append(
            PendingCallJobOut(
                mode=job.mode,
                call_id=job.call_id,
                phone_number=job.phone_number,
                objective=job.objective,
                instructions=job.instructions,
                language=job.language,
                max_duration_seconds=job.max_duration_seconds,
                if_busy=job.if_busy,
                sim_id=job.sim_id,
                idempotency_key=str(job.call_id) if job.project_id else job.idempotency_key,
                expires_at=job.expires_at,
                expires_at_ms=(
                    int(job.expires_at.timestamp() * 1000) if job.expires_at is not None else None
                ),
                requires_approval=job.status == "awaiting_approval",
            )
        )
    return out


async def record_call_event(
    db: AsyncSession, device: Device, call_id: UUID, payload: CallEventIn
) -> CallJob | None:
    job = await db.scalar(
        select(CallJob)
        .where(CallJob.call_id == call_id, CallJob.device_id == device.id)
        .with_for_update()
    )
    if job is None:
        return None
    if (job.project_id is not None or job.mode == "native") and job.status in {
        "cancelled", "expired"
    }:
        return job
    now = _utcnow()
    db.add(
        CallEvent(
            id=new_uuid7(),
            call_id=job.call_id,
            seq=payload.seq,
            event_type=payload.event_type,
            status=payload.status,
            phone_state=payload.phone_state,
            agent_state=payload.agent_state,
            payload_json=json.dumps(payload.payload),
            created_at=now,
        )
    )
    job.status = payload.status
    job.phone_state = payload.phone_state
    job.agent_state = payload.agent_state
    if payload.status == "dialing" and job.started_at is None:
        job.started_at = now
    if payload.status == "in_progress" and job.connected_at is None:
        job.connected_at = now
    if payload.status in TERMINAL_CALL_STATUSES:
        if job.ended_at is None:
            job.ended_at = now
        if payload.failure_code is not None:
            job.failure_code = payload.failure_code
        if payload.failure_message is not None:
            job.failure_message = payload.failure_message
        if payload.ended_by is not None:
            job.ended_by = payload.ended_by
    await db.commit()
    return job


async def store_call_result(
    db: AsyncSession, device: Device, call_id: UUID, payload: CallResultIn
) -> CallResult | None:
    job = await db.scalar(
        select(CallJob).where(CallJob.call_id == call_id, CallJob.device_id == device.id)
    )
    if job is None:
        return None
    now = _utcnow()
    retention_until = now + timedelta(hours=payload.retention_hours)
    existing = await db.scalar(select(CallResult).where(CallResult.call_id == call_id))
    if existing is None:
        row = CallResult(
            call_id=call_id,
            outcome=payload.outcome,
            summary=payload.summary,
            key_findings_json=json.dumps(payload.key_findings),
            action_items_json=json.dumps(payload.action_items),
            commitments_made_json=json.dumps(payload.commitments_made),
            transcript_available=payload.transcript_available,
            retention_expires_at=retention_until,
            created_at=now,
            updated_at=now,
        )
        db.add(row)
    else:
        existing.outcome = payload.outcome
        existing.summary = payload.summary
        existing.key_findings_json = json.dumps(payload.key_findings)
        existing.action_items_json = json.dumps(payload.action_items)
        existing.commitments_made_json = json.dumps(payload.commitments_made)
        existing.transcript_available = payload.transcript_available
        existing.retention_expires_at = retention_until
        existing.updated_at = now
        row = existing
    await db.commit()
    return row


async def list_user_devices(
    db: AsyncSession, user_id: UUID, *, allowed_ids: Select[tuple[UUID]] | None = None
) -> list[DeviceSummaryOut]:
    query = (
        select(Device)
        .where(Device.user_id == user_id, Device.revoked_at.is_(None))
        .order_by(Device.is_default.desc(), Device.created_at.asc())
    )
    if allowed_ids is not None:
        query = query.where(Device.id.in_(allowed_ids))
    devices = (await db.scalars(query)).all()
    if not devices:
        return []
    device_ids = [d.id for d in devices]
    sims = (await db.scalars(select(DeviceSim).where(DeviceSim.device_id.in_(device_ids)))).all()
    sims_by_device: dict[UUID, list[DeviceSimOut]] = {d.id: [] for d in devices}
    for s in sims:
        sims_by_device[s.device_id].append(
            DeviceSimOut(
                sim_id=s.sim_id,
                carrier=s.carrier,
                label=s.label,
                is_default=s.is_default,
            )
        )
    return [
        DeviceSummaryOut(
            device_id=d.id,
            name=d.name,
            is_default=d.is_default,
            online=d.online,
            availability="available" if _can_make_call(d) else "unavailable",
            sims=sims_by_device.get(d.id, []),
        )
        for d in devices
    ]


async def get_device_status(
    db: AsyncSession, user_id: UUID, device_id: UUID
) -> DeviceStatusOut | None:
    d = await db.scalar(
        select(Device).where(
            Device.id == device_id,
            Device.user_id == user_id,
            Device.revoked_at.is_(None),
        )
    )
    if d is None:
        return None
    return DeviceStatusOut(
        device_id=d.id,
        online=d.online,
        last_seen_at=d.last_seen_at,
        call_state=d.call_state,
        ai_enabled=d.ai_enabled,
        voice_model_ready=d.voice_model_ready,
        audio_helper_ready=d.audio_helper_ready,
        default_dialer=d.default_dialer,
        remote_calling_enabled=d.remote_calling_enabled,
        queued_calls=d.queued_calls,
        can_make_call=_can_make_call(d),
    )


async def revoke_device(db: AsyncSession, user_id: UUID, device_id: UUID) -> bool:
    device = await db.scalar(
        select(Device).where(
            Device.id == device_id,
            Device.user_id == user_id,
            Device.revoked_at.is_(None),
        )
    )
    if device is None:
        return False
    now = _utcnow()
    device.revoked_at = now
    device.online = False
    device.updated_at = now
    await db.execute(
        update(DeviceCredential)
        .where(DeviceCredential.device_id == device.id, DeviceCredential.revoked_at.is_(None))
        .values(revoked_at=now)
    )
    db.add(
        CallAuditLog(
            id=new_uuid7(),
            user_id=user_id,
            device_id=device.id,
            actor_type="user",
            action="device_revoked",
            detail_json="{}",
            created_at=now,
        )
    )
    await db.commit()
    return True


def to_call_job_status(job: CallJob) -> CallJobStatusOut:
    duration = 0
    if job.connected_at is not None:
        end = job.ended_at or _utcnow()
        duration = max(0, int((end - job.connected_at).total_seconds()))
    return CallJobStatusOut(
        call_id=job.call_id,
        device_id=job.device_id,
        status=job.status,
        phone_state=job.phone_state,
        agent_state=job.agent_state,
        connected_duration_seconds=duration,
        max_duration_seconds=job.max_duration_seconds,
        terminal=job.status in TERMINAL_CALL_STATUSES,
        failure_code=job.failure_code,
        failure_message=job.failure_message,
        ended_by=job.ended_by,
    )


async def reconcile_device_calls(
    db: AsyncSession, device: Device, payload: DeviceReconcileRequest
) -> list[UUID]:
    now = _utcnow()
    reconciled: list[UUID] = []
    for item in payload.calls:
        job = await db.scalar(
            select(CallJob).where(CallJob.call_id == item.call_id, CallJob.device_id == device.id)
        )
        if job is None:
            continue
        if job.status in TERMINAL_CALL_STATUSES and job.status != "interrupted":
            continue
        job.status = item.status
        job.phone_state = item.phone_state
        job.agent_state = item.agent_state
        if item.status in TERMINAL_CALL_STATUSES and job.ended_at is None:
            job.ended_at = item.ended_at or now
        if item.failure_code is not None:
            job.failure_code = item.failure_code
        if item.failure_message is not None:
            job.failure_message = item.failure_message
        if item.ended_by is not None:
            job.ended_by = item.ended_by
        reconciled.append(job.call_id)
    if reconciled:
        await db.commit()
    return reconciled
