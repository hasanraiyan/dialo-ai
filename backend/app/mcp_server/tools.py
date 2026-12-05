import json
import re
from datetime import UTC, datetime, timedelta
from uuid import UUID

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.identifiers import new_uuid7
from app.gateway.models import CallAuditLog, CallEvent, CallJob, CallResult, Device, DeviceSim
from app.gateway.schemas import TERMINAL_CALL_STATUSES
from app.gateway.service import (
    DeviceConnectionHub,
    list_user_devices,
)
from app.gateway.service import (
    get_device_status as gw_get_device_status,
)

_EMERGENCY_NUMBERS = frozenset({"911", "112", "999", "100", "101", "102", "108", "000"})
_DAILY_CALL_QUOTA = 50


def _utcnow() -> datetime:
    return datetime.now(UTC)


def _require_scope(scopes: set[str], required: str) -> None:
    if required not in scopes:
        raise PermissionError(f"Missing required OAuth scope: {required}")


def _validate_phone_number(raw: str) -> str:
    cleaned = raw.strip()
    digits = re.sub(r"\D", "", cleaned)
    if len(digits) < 4 or len(digits) > 15:
        raise ValueError("Invalid phone number format.")
    if digits in _EMERGENCY_NUMBERS:
        raise ValueError("Emergency numbers are blocked for remote AI calls.")
    if digits.startswith(("900", "1900")):
        raise ValueError("Premium-rate numbers are blocked for remote AI calls.")
    return cleaned


def _clamp_duration(requested: int | None) -> int:
    val = 180 if requested is None else requested
    return max(30, min(300, val))


async def _resolve_device(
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
        select(DeviceSim)
        .where(DeviceSim.device_id == dev.id)
        .order_by(DeviceSim.is_default.desc())
    )
    return dev, (default_sim.sim_id if default_sim is not None else None)


async def _enforce_daily_quota(db: AsyncSession, user_id: UUID, now: datetime) -> None:
    since = now - timedelta(hours=24)
    count = await db.scalar(
        select(func.count(CallJob.call_id)).where(
            CallJob.user_id == user_id,
            CallJob.created_at >= since,
        )
    )
    if (count or 0) >= _DAILY_CALL_QUOTA:
        raise ValueError("Daily remote call quota exceeded.")


async def tool_list_devices(
    db: AsyncSession, *, user_id: UUID, scopes: set[str]
) -> dict[str, object]:
    _require_scope(scopes, "devices:read")
    devices = await list_user_devices(db, user_id)
    return {"devices": [d.model_dump(mode="json") for d in devices]}


async def tool_get_device_status(
    db: AsyncSession, *, user_id: UUID, scopes: set[str], device_id: str | None = None
) -> dict[str, object]:
    _require_scope(scopes, "devices:read")
    dev, _ = await _resolve_device(db, user_id, device_id)
    status = await gw_get_device_status(db, user_id, dev.id)
    if status is None:
        raise ValueError("Device not found.")
    return status.model_dump(mode="json")


async def tool_make_call(
    db: AsyncSession,
    hub: DeviceConnectionHub,
    *,
    user_id: UUID,
    client_id: str,
    grant_id: UUID | None,
    scopes: set[str],
    require_call_approval: bool,
    phone_number: str,
    objective: str,
    instructions: str = "",
    language: str = "",
    max_duration_seconds: int = 180,
    if_busy: str = "reject",
    device_id: str | None = None,
    sim_id: str | None = None,
    idempotency_key: str | None = None,
) -> dict[str, object]:
    _require_scope(scopes, "calls:write")
    clean_number = _validate_phone_number(phone_number)
    if not objective.strip():
        raise ValueError("objective is required.")
    busy_policy = "queue" if if_busy == "queue" else "reject"
    duration = _clamp_duration(max_duration_seconds)
    now = _utcnow()

    if idempotency_key:
        existing = await db.scalar(
            select(CallJob).where(
                CallJob.user_id == user_id,
                CallJob.idempotency_key == idempotency_key,
            )
        )
        if existing is not None:
            return {
                "call_id": str(existing.call_id),
                "status": existing.status,
                "accepted": True,
                "terminal": existing.status in TERMINAL_CALL_STATUSES,
                "next_poll_after_seconds": 10,
                "message": "Returning existing call request for idempotency_key.",
            }

    await _enforce_daily_quota(db, user_id, now)
    dev, default_sim_id = await _resolve_device(db, user_id, device_id)
    resolved_sim = sim_id or default_sim_id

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
        grant_id=grant_id,
        phone_number=clean_number,
        objective=objective.strip(),
        instructions=instructions.strip(),
        language=language.strip(),
        sim_id=resolved_sim,
        if_busy=busy_policy,
        status=initial_status,
        phone_state="idle",
        agent_state="idle",
        expires_at=now + timedelta(seconds=600),
        max_duration_seconds=duration,
        idempotency_key=idempotency_key,
        created_at=now,
    )
    db.add(job)
    db.add(
        CallAuditLog(
            id=new_uuid7(),
            user_id=user_id,
            call_id=job.call_id,
            device_id=dev.id,
            actor_type="mcp_client",
            action="make_call_requested",
            detail_json=json.dumps({"client_id": client_id, "status": initial_status}),
            created_at=now,
        )
    )
    await db.commit()

    if initial_status in {"accepted", "awaiting_approval"} and hub.is_connected(dev.id):
        cmd_type = (
            "approval_required" if initial_status == "awaiting_approval" else "execute_call"
        )
        await hub.send_command(
            dev.id,
            {
                "type": cmd_type,
                "call": {
                    "call_id": str(job.call_id),
                    "phone_number": job.phone_number,
                    "objective": job.objective,
                    "instructions": job.instructions,
                    "language": job.language,
                    "max_duration_seconds": job.max_duration_seconds,
                    "if_busy": job.if_busy,
                    "sim_id": job.sim_id,
                    "idempotency_key": job.idempotency_key,
                    "requires_approval": initial_status == "awaiting_approval",
                },
            },
        )

    return {
        "call_id": str(job.call_id),
        "status": initial_status,
        "accepted": True,
        "terminal": False,
        "next_poll_after_seconds": 10,
        "message": msg,
    }


async def tool_schedule_call(
    db: AsyncSession,
    *,
    user_id: UUID,
    client_id: str,
    grant_id: UUID | None,
    scopes: set[str],
    phone_number: str,
    objective: str,
    scheduled_at: str,
    instructions: str = "",
    language: str = "",
    max_duration_seconds: int = 180,
    if_busy: str = "queue",
    queue_timeout_seconds: int = 600,
    device_id: str | None = None,
    sim_id: str | None = None,
    idempotency_key: str | None = None,
) -> dict[str, object]:
    _require_scope(scopes, "calls:schedule")
    clean_number = _validate_phone_number(phone_number)
    if not objective.strip():
        raise ValueError("objective is required.")
    when = datetime.fromisoformat(scheduled_at)
    if when.tzinfo is None:
        when = when.replace(tzinfo=UTC)
    now = _utcnow()
    if when <= now:
        raise ValueError("scheduled_at must be in the future.")

    await _enforce_daily_quota(db, user_id, now)
    dev, default_sim_id = await _resolve_device(db, user_id, device_id)
    duration = _clamp_duration(max_duration_seconds)
    timeout = max(60, min(3600, queue_timeout_seconds))

    job = CallJob(
        call_id=new_uuid7(),
        user_id=user_id,
        device_id=dev.id,
        client_id=client_id,
        grant_id=grant_id,
        phone_number=clean_number,
        objective=objective.strip(),
        instructions=instructions.strip(),
        language=language.strip(),
        sim_id=sim_id or default_sim_id,
        if_busy="queue" if if_busy == "queue" else "reject",
        status="scheduled",
        phone_state="idle",
        agent_state="idle",
        scheduled_at=when,
        expires_at=when + timedelta(seconds=timeout),
        max_duration_seconds=duration,
        idempotency_key=idempotency_key,
        created_at=now,
    )
    db.add(job)
    await db.commit()
    return {
        "call_id": str(job.call_id),
        "status": "scheduled",
        "scheduled_at": when.isoformat(),
    }


async def tool_get_call_status(
    db: AsyncSession, *, user_id: UUID, scopes: set[str], call_id: str
) -> dict[str, object]:
    _require_scope(scopes, "calls:read")
    job = await db.scalar(
        select(CallJob).where(CallJob.call_id == UUID(call_id), CallJob.user_id == user_id)
    )
    if job is None:
        raise ValueError("Call not found.")
    duration = 0
    if job.connected_at is not None:
        end = job.ended_at or _utcnow()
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


async def _request_connected_device(
    db: AsyncSession,
    hub: DeviceConnectionHub | None,
    user_id: UUID,
    payload: dict[str, object],
) -> dict[str, object] | None:
    if hub is None:
        return None
    devices = (
        await db.scalars(
            select(Device)
            .where(Device.user_id == user_id, Device.revoked_at.is_(None))
            .order_by(Device.online.desc(), Device.last_seen_at.desc())
        )
    ).all()
    for dev in devices:
        if not hub.is_connected(dev.id):
            continue
        resp = await hub.request_device(dev.id, payload, timeout_seconds=8.0)
        if resp and resp.get("ok"):
            return resp
    return None


async def tool_get_call_result(
    db: AsyncSession,
    hub: DeviceConnectionHub | None = None,
    *,
    user_id: UUID,
    scopes: set[str],
    call_id: str,
) -> dict[str, object]:
    _require_scope(scopes, "calls:read")
    resp = await _request_connected_device(
        db, hub, user_id, {"type": "get_call_result", "call_id": call_id}
    )
    if resp and isinstance(resp.get("result"), dict):
        return resp["result"]
    job = await db.scalar(
        select(CallJob).where(CallJob.call_id == UUID(call_id), CallJob.user_id == user_id)
    )
    if job is None:
        raise ValueError("Call not found.")
    res = await db.scalar(select(CallResult).where(CallResult.call_id == job.call_id))
    if res is None:
        return {
            "call_id": str(job.call_id),
            "status": "result_pending",
            "terminal": job.status in TERMINAL_CALL_STATUSES,
        }
    duration = 0
    if job.connected_at is not None:
        end = job.ended_at or _utcnow()
        duration = max(0, int((end - job.connected_at).total_seconds()))
    return {
        "call_id": str(job.call_id),
        "status": job.status,
        "outcome": res.outcome,
        "connected_duration_seconds": duration,
        "summary": res.summary,
        "key_findings": json.loads(res.key_findings_json),
        "action_items": json.loads(res.action_items_json),
        "commitments_made": json.loads(res.commitments_made_json),
        "ended_by": job.ended_by or "unknown",
        "transcript_available": res.transcript_available,
    }


async def tool_get_call_transcript(
    db: AsyncSession,
    hub: DeviceConnectionHub | None = None,
    *,
    user_id: UUID,
    scopes: set[str],
    call_id: str,
    cursor: str | None = None,
    limit: int = 50,
) -> dict[str, object]:
    _require_scope(scopes, "transcripts:read")
    resp = await _request_connected_device(
        db,
        hub,
        user_id,
        {
            "type": "get_call_transcript",
            "call_id": call_id,
            "cursor": cursor,
            "limit": limit,
        },
    )
    if resp and isinstance(resp.get("data"), dict):
        return resp["data"]
    job = await db.scalar(
        select(CallJob).where(CallJob.call_id == UUID(call_id), CallJob.user_id == user_id)
    )
    if job is None:
        raise ValueError("Call not found.")
    start_seq = int(cursor) if cursor else 0
    rows = (
        await db.scalars(
            select(CallEvent)
            .where(
                CallEvent.call_id == job.call_id,
                CallEvent.event_type == "transcript",
                CallEvent.seq >= start_seq,
            )
            .order_by(CallEvent.seq.asc())
            .limit(limit + 1)
        )
    ).all()
    has_more = len(rows) > limit
    page = rows[:limit]
    entries = []
    for ev in page:
        data = json.loads(ev.payload_json)
        entries.append(
            {
                "speaker": data.get("speaker", "unknown"),
                "offset_ms": data.get("offset_ms", 0),
                "text": data.get("text", ""),
            }
        )
    next_cursor = str(page[-1].seq + 1) if has_more and page else None
    return {
        "call_id": str(job.call_id),
        "transcript": entries,
        "complete": job.status in TERMINAL_CALL_STATUSES and not has_more,
        "next_cursor": next_cursor,
    }


async def tool_cancel_call(
    db: AsyncSession,
    hub: DeviceConnectionHub,
    *,
    user_id: UUID,
    scopes: set[str],
    call_id: str,
    reason: str = "User requested cancellation",
) -> dict[str, object]:
    _require_scope(scopes, "calls:write")
    job = await db.scalar(
        select(CallJob).where(CallJob.call_id == UUID(call_id), CallJob.user_id == user_id)
    )
    if job is None:
        raise ValueError("Call not found.")
    if job.status == "human_takeover":
        raise ValueError("Owner has manually taken over this call; remote cancellation is blocked.")
    if job.status in TERMINAL_CALL_STATUSES:
        return {"call_id": str(job.call_id), "status": job.status, "cancelled": False}

    now = _utcnow()
    if job.status in {"dialing", "ringing", "in_progress"} and hub.is_connected(job.device_id):
        await hub.send_command(
            job.device_id,
            {"type": "cancel_call", "call_id": str(job.call_id), "reason": reason},
        )
    job.status = "cancelled"
    job.ended_at = now
    job.ended_by = "cancelled"
    job.failure_code = "cancelled"
    job.failure_message = reason
    await db.commit()
    return {"call_id": str(job.call_id), "status": "cancelled", "cancelled": True}


async def tool_list_calls(
    db: AsyncSession,
    hub: DeviceConnectionHub | None = None,
    *,
    user_id: UUID,
    client_id: str,
    scopes: set[str],
    status: str | None = None,
    limit: int = 20,
) -> dict[str, object]:
    _require_scope(scopes, "calls:read")
    clamped = max(1, min(100, limit))
    if not status:
        resp = await _request_connected_device(
            db, hub, user_id, {"type": "list_calls", "limit": clamped}
        )
        if resp and isinstance(resp.get("calls"), list):
            return {"source": "device", "calls": resp["calls"][:clamped]}
    stmt = (
        select(CallJob)
        .where(CallJob.user_id == user_id, CallJob.client_id == client_id)
        .order_by(CallJob.created_at.desc())
        .limit(clamped)
    )
    if status:
        stmt = stmt.where(CallJob.status == status)
    rows = (await db.scalars(stmt)).all()
    return {
        "calls": [
            {
                "call_id": str(r.call_id),
                "device_id": str(r.device_id),
                "phone_number": r.phone_number,
                "objective": r.objective,
                "status": r.status,
                "created_at": r.created_at.isoformat(),
                "terminal": r.status in TERMINAL_CALL_STATUSES,
            }
            for r in rows
        ]
    }


def _keyword_score(query: str, text: str) -> float:
    q = query.strip().lower()
    t = text.lower()
    if not q or not t:
        return 0.0
    if q in t:
        return 0.95
    tokens = [tok for tok in re.split(r"\W+", q) if len(tok) >= 2]
    if not tokens:
        return 0.0
    hits = sum(1 for tok in tokens if tok in t)
    return (hits / len(tokens)) * 0.7 if hits > 0 else 0.0


async def tool_search_call_history(
    db: AsyncSession,
    hub: DeviceConnectionHub,
    *,
    user_id: UUID,
    scopes: set[str],
    query: str,
    limit: int = 8,
) -> dict[str, object]:
    _require_scope(scopes, "calls:read")
    clean = query.strip()
    if not clean:
        return {"source": "none", "query": "", "hits": []}
    clamped = max(1, min(20, limit))

    # 1. Prefer the user's connected Android device's encrypted semantic index
    devices = (
        await db.scalars(
            select(Device)
            .where(Device.user_id == user_id, Device.revoked_at.is_(None))
            .order_by(Device.online.desc(), Device.last_seen_at.desc())
        )
    ).all()
    for dev in devices:
        if not hub.is_connected(dev.id):
            continue
        resp = await hub.request_device(
            dev.id,
            {"type": "search_call_history", "query": clean, "limit": clamped},
            timeout_seconds=8.0,
        )
        if resp and resp.get("ok") and isinstance(resp.get("hits"), list):
            return {
                "source": "device_semantic_index",
                "device_id": str(dev.id),
                "query": clean,
                "hits": resp["hits"][:clamped],
            }

    # 2. Fallback: keyword search over cloud CallJob + CallResult + CallEvent transcripts
    jobs = (
        await db.scalars(
            select(CallJob)
            .where(CallJob.user_id == user_id)
            .order_by(CallJob.created_at.desc())
            .limit(100)
        )
    ).all()
    if not jobs:
        return {"source": "cloud_keyword_fallback", "query": clean, "hits": []}

    job_ids = [j.call_id for j in jobs]
    results = (
        await db.scalars(select(CallResult).where(CallResult.call_id.in_(job_ids)))
    ).all()
    result_by_id = {r.call_id: r for r in results}

    events = (
        await db.scalars(
            select(CallEvent)
            .where(CallEvent.call_id.in_(job_ids), CallEvent.event_type == "transcript")
            .order_by(CallEvent.seq.asc())
        )
    ).all()
    transcripts_by_id: dict[UUID, list[str]] = {}
    for ev in events:
        try:
            payload = json.loads(ev.payload_json)
            speaker = payload.get("speaker", "")
            text = payload.get("text", "")
            if text:
                transcripts_by_id.setdefault(ev.call_id, []).append(
                    f"{speaker}: {text}" if speaker else text
                )
        except Exception:
            continue

    scored: list[dict[str, object]] = []
    for job in jobs:
        res = result_by_id.get(job.call_id)
        candidates: list[tuple[str, str]] = [
            ("Objective", f"{job.phone_number} — {job.objective}".strip()),
        ]
        if res and res.summary:
            candidates.append(("Summary", res.summary))
        for line in transcripts_by_id.get(job.call_id, []):
            candidates.append(("Transcript", line))

        best_score = 0.0
        best_kind = ""
        best_excerpt = ""
        for kind, text in candidates:
            s = _keyword_score(clean, text)
            if s > best_score:
                best_score = s
                best_kind = kind
                best_excerpt = text[:280]
        if best_score > 0.0:
            scored.append(
                {
                    "call_id": str(job.call_id),
                    "phone_number": job.phone_number,
                    "timestamp": job.created_at.isoformat(),
                    "kind": best_kind,
                    "excerpt": best_excerpt,
                    "score": round(best_score, 4),
                    "semantic": False,
                }
            )

    scored.sort(key=lambda h: float(h["score"]), reverse=True)
    return {
        "source": "cloud_keyword_fallback",
        "query": clean,
        "hits": scored[:clamped],
    }
