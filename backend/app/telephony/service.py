from __future__ import annotations

import json
import re
from datetime import UTC, datetime, timedelta
from uuid import UUID

from sqlalchemy import func, select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.identifiers import new_uuid7
from app.gateway.commands import call_command
from app.gateway.models import CallAuditLog, CallJob, Device, DeviceSim
from app.gateway.schemas import TERMINAL_CALL_STATUSES
from app.gateway.service import DeviceConnectionHub

_EMERGENCY_NUMBERS = frozenset({"911", "112", "999", "100", "101", "102", "108", "000"})
_DAILY_CALL_QUOTA = 50


def utcnow() -> datetime:
    return datetime.now(UTC)


def require_scope(scopes: set[str], required: str) -> None:
    if required not in scopes:
        raise PermissionError(f"Missing required OAuth scope: {required}")


def validate_phone_number(raw: str) -> str:
    cleaned = raw.strip()
    digits = re.sub(r"\D", "", cleaned)
    if len(digits) < 4 or len(digits) > 15:
        raise ValueError("Invalid phone number format.")
    if digits in _EMERGENCY_NUMBERS:
        raise ValueError("Emergency numbers are blocked for remote AI calls.")
    if digits.startswith(("900", "1900")):
        raise ValueError("Premium-rate numbers are blocked for remote AI calls.")
    return cleaned


def clamp_duration(requested: int | None) -> int:
    val = 180 if requested is None else requested
    return max(30, min(300, val))


async def resolve_device(
    db: AsyncSession, user_id: UUID, device_id: str | None
) -> tuple[Device, str | None]:
    if device_id:
        dev = await db.scalar(
            select(Device).where(
                Device.id == UUID(device_id),
                Device.user_id == user_id,
                Device.revoked_at.is_(None),
            )
        )
    else:
        dev = await db.scalar(
            select(Device)
            .where(Device.user_id == user_id, Device.revoked_at.is_(None))
            .order_by(Device.is_default.desc(), Device.created_at.asc())
        )
    if dev is None:
        raise ValueError("No authorized device found.")

    default_sim = await db.scalar(
        select(DeviceSim).where(DeviceSim.device_id == dev.id).order_by(DeviceSim.is_default.desc())
    )
    return dev, (default_sim.sim_id if default_sim is not None else None)


async def enforce_daily_quota(db: AsyncSession, user_id: UUID, now: datetime) -> None:
    since = now - timedelta(hours=24)
    count = await db.scalar(
        select(func.count(CallJob.call_id)).where(
            CallJob.user_id == user_id,
            CallJob.created_at >= since,
        )
    )
    if (count or 0) >= _DAILY_CALL_QUOTA:
        raise ValueError("Daily remote call quota exceeded.")


class IdempotencyConflict(ValueError):
    pass


async def _replay_call(
    db: AsyncSession,
    user_id: UUID,
    idempotency_key: str | None,
    mode: str,
    project_id: UUID | None,
    fingerprint: bytes | None,
) -> dict[str, object] | None:
    if not idempotency_key:
        return None
    existing = await db.scalar(
        select(CallJob).where(
            CallJob.user_id == user_id,
            CallJob.project_id == project_id,
            CallJob.idempotency_key == idempotency_key,
        )
    )
    if existing is None:
        return None
    if fingerprint is not None and existing.request_fingerprint != fingerprint:
        raise IdempotencyConflict("The idempotency key was already used with different inputs.")
    if existing.mode != mode:
        raise ValueError("The idempotency key was already used for a different call mode.")
    return {
        "call_id": str(existing.call_id),
        "status": existing.status,
        "accepted": True,
        "terminal": existing.status in TERMINAL_CALL_STATUSES,
        "next_poll_after_seconds": 10,
        "message": "Returning existing call request for idempotency_key.",
    }


async def create_call(
    db: AsyncSession,
    hub: DeviceConnectionHub,
    *,
    user_id: UUID,
    client_id: str,
    grant_id: UUID | None,
    scopes: set[str],
    require_call_approval: bool,
    phone_number: str,
    objective: str = "",
    mode: str = "managed_ai",
    instructions: str = "",
    language: str = "",
    max_duration_seconds: int = 180,
    if_busy: str = "reject",
    device_id: str | None = None,
    sim_id: str | None = None,
    idempotency_key: str | None = None,
    project_id: UUID | None = None,
    request_fingerprint: bytes | None = None,
    media_url: str | None = None,
    stream_id: UUID | None = None,
) -> dict[str, object]:
    require_scope(scopes, "calls:write")
    clean_number = validate_phone_number(phone_number)
    if mode not in {"managed_ai", "native", "external_media"}:
        raise ValueError("Unsupported call mode.")
    if mode in {"native", "external_media"} and re.fullmatch(r"\+?[0-9]{3,15}", clean_number) is None:
        raise ValueError("Invalid phone number format for native calls.")
    if mode == "managed_ai" and not objective.strip():
        raise ValueError("objective is required.")
    busy_policy = "queue" if if_busy == "queue" else "reject"
    duration = clamp_duration(max_duration_seconds)
    now = utcnow()

    existing = await _replay_call(
        db, user_id, idempotency_key, mode, project_id, request_fingerprint
    )
    if existing is not None:
        return existing

    await enforce_daily_quota(db, user_id, now)
    dev, default_sim_id = await resolve_device(db, user_id, device_id)
    resolved_sim = sim_id or default_sim_id
    if mode in {"native", "external_media"}:
        if not await hub.native_available(dev.id, db):
            raise ValueError("An Android device connected with native call support is required.")
        if not dev.default_dialer or not dev.remote_calling_enabled:
            raise ValueError("The device must be the default dialer with remote calling enabled.")
    if mode == "external_media":
        if not dev.audio_helper_ready:
            raise ValueError("The device audio helper must be ready for external media calls.")
        if not media_url or stream_id is None:
            raise ValueError("media configuration is required for external media calls.")
    if mode in {"native", "external_media"} or project_id is not None:
        if (
            sim_id
            and await db.scalar(
                select(DeviceSim.sim_id).where(
                    DeviceSim.device_id == dev.id, DeviceSim.sim_id == sim_id
                )
            )
            is None
        ):
            raise ValueError("The selected SIM is unavailable on this device.")

    if require_call_approval:
        initial_status = "awaiting_approval"
        msg = "The call request is awaiting device approval."
    elif dev.call_state != "idle":
        if busy_policy == "queue":
            initial_status = "queued"
            msg = "The device is busy; the call has been queued."
        else:
            raise ValueError("The target device is currently busy on another call.")
    else:
        initial_status = "accepted"
        msg = "The call request has been accepted for execution."

    job = CallJob(
        call_id=new_uuid7(),
        user_id=user_id,
        device_id=dev.id,
        client_id=client_id,
        project_id=project_id,
        request_fingerprint=request_fingerprint,
        grant_id=grant_id,
        phone_number=clean_number,
        mode=mode,
        objective=objective.strip(),
        instructions=instructions.strip(),
        language=language.strip(),
        sim_id=resolved_sim,
        media_url=media_url,
        stream_id=stream_id,
        if_busy=busy_policy,
        status=initial_status,
        phone_state="idle",
        agent_state="idle",
        expires_at=now + timedelta(seconds=600),
        max_duration_seconds=duration,
        idempotency_key=idempotency_key,
        created_at=now,
    )
    audit = CallAuditLog(
        id=new_uuid7(),
        user_id=user_id,
        call_id=job.call_id,
        device_id=dev.id,
        actor_type="developer_key" if project_id is not None else "mcp_client",
        action="make_call_requested",
        detail_json=json.dumps({"client_id": client_id, "status": initial_status}),
        created_at=now,
    )
    try:
        async with db.begin_nested():
            db.add_all((job, audit))
    except IntegrityError as error:
        # PostgreSQL waits for the conflicting insert to commit. Read its result
        # after rolling back the savepoint, leaving the outer transaction usable.
        if getattr(error.orig, "sqlstate", None) != "23505":
            raise
        existing = await _replay_call(
            db, user_id, idempotency_key, mode, project_id, request_fingerprint
        )
        if existing is None:
            raise
        return existing
    await db.commit()

    if initial_status in {"accepted", "awaiting_approval"}:
        await hub.send_command(
            dev.id,
            call_command(job, requires_approval=require_call_approval),
            require_native=mode in {"native", "external_media"},
        )

    return {
        "call_id": str(job.call_id),
        "status": initial_status,
        "accepted": True,
        "terminal": False,
        "next_poll_after_seconds": 10,
        "message": msg,
    }


async def get_call_status(
    db: AsyncSession, *, user_id: UUID, scopes: set[str], call_id: str
) -> dict[str, object]:
    require_scope(scopes, "calls:read")
    job = await db.scalar(
        select(CallJob).where(
            CallJob.call_id == UUID(call_id),
            CallJob.user_id == user_id,
            CallJob.project_id.is_(None),
        )
    )
    if job is None:
        raise ValueError("Call not found.")
    duration = 0
    if job.connected_at is not None:
        end = job.ended_at or utcnow()
        duration = max(0, int((end - job.connected_at).total_seconds()))
    terminal = job.status in TERMINAL_CALL_STATUSES
    return {
        "call_id": str(job.call_id),
        "status": job.status,
        "phone_state": job.phone_state,
        "agent_state": job.agent_state,
        "connected_duration_seconds": duration,
        "max_duration_seconds": job.max_duration_seconds,
        "terminal": terminal,
        "next_poll_after_seconds": 0 if terminal else 15,
    }


async def cancel_call(
    db: AsyncSession,
    hub: DeviceConnectionHub,
    *,
    user_id: UUID,
    scopes: set[str],
    call_id: str,
    reason: str = "User requested cancellation",
    project_id: UUID | None = None,
    allowed_statuses: frozenset[str] | None = None,
) -> dict[str, object]:
    require_scope(scopes, "calls:write")
    job = await db.scalar(
        select(CallJob)
        .where(
            CallJob.call_id == UUID(call_id),
            CallJob.user_id == user_id,
            CallJob.project_id == project_id,
        )
        .with_for_update()
        .execution_options(populate_existing=True)
    )
    if job is None:
        raise ValueError("Call not found.")
    if job.status == "human_takeover":
        raise ValueError("Owner has manually taken over this call; remote cancellation is blocked.")
    if job.status in TERMINAL_CALL_STATUSES:
        return {"call_id": str(job.call_id), "status": job.status, "cancelled": False}

    if allowed_statuses is not None and job.status not in allowed_statuses:
        raise ValueError("The call is in a state that does not support this action.")
    now = utcnow()
    should_notify = (
        job.project_id is not None
        or job.mode == "native"
        or job.status in {"dialing", "ringing", "in_progress"}
    )
    job.status = "cancelled"
    job.ended_at = now
    job.ended_by = "cancelled"
    job.failure_code = "cancelled"
    job.failure_message = reason
    await db.commit()
    if should_notify:
        await hub.send_command(
            job.device_id,
            {"type": "cancel_call", "call_id": str(job.call_id), "reason": reason},
            require_native=job.mode == "native",
        )
    return {"call_id": str(job.call_id), "status": "cancelled", "cancelled": True}
