import asyncio
import logging
from contextlib import suppress
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta

from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.identifiers import new_uuid7
from app.db.session import Database
from app.gateway.models import CallAuditLog, CallJob, CallResult, Device
from app.gateway.service import DeviceConnectionHub

_logger = logging.getLogger(__name__)

_EXPIRABLE_STATUSES = ("accepted", "awaiting_approval", "queued", "scheduled")
_ACTIVE_EXECUTION_STATUSES = ("dialing", "ringing", "in_progress")


@dataclass
class SchedulerStats:
    dispatched: int = 0
    expired: int = 0
    marked_uncertain: int = 0
    purged_results: int = 0


async def run_scheduler_tick(
    db: AsyncSession,
    hub: DeviceConnectionHub,
    *,
    now: datetime | None = None,
    stale_device_seconds: int = 90,
) -> SchedulerStats:
    ts = now or datetime.now(UTC)
    stats = SchedulerStats()
    to_push: list[tuple[CallJob, Device]] = []

    # 1. Dispatch due scheduled calls using FOR UPDATE SKIP LOCKED
    due_jobs = (
        await db.scalars(
            select(CallJob)
            .where(CallJob.status == "scheduled", CallJob.scheduled_at <= ts)
            .order_by(CallJob.scheduled_at.asc())
            .with_for_update(skip_locked=True)
        )
    ).all()

    for job in due_jobs:
        if job.expires_at is not None and job.expires_at <= ts:
            job.status = "expired"
            job.ended_at = ts
            job.failure_code = "scheduled_expired"
            stats.expired += 1
            continue

        device = await db.scalar(
            select(Device).where(Device.id == job.device_id, Device.revoked_at.is_(None))
        )
        if device is None:
            job.status = "failed"
            job.ended_at = ts
            job.failure_code = "device_revoked"
            continue

        if device.call_state != "idle":
            if job.if_busy == "queue":
                job.status = "queued"
            else:
                job.status = "declined"
                job.ended_at = ts
                job.failure_code = "device_busy"
        else:
            job.status = "accepted"
            to_push.append((job, device))
        stats.dispatched += 1

    # 2. Expire stale pending/queued jobs
    stale_jobs = (
        await db.scalars(
            select(CallJob)
            .where(
                CallJob.status.in_(_EXPIRABLE_STATUSES),
                CallJob.expires_at.is_not(None),
                CallJob.expires_at <= ts,
            )
            .with_for_update(skip_locked=True)
        )
    ).all()
    for job in stale_jobs:
        job.status = "expired"
        job.ended_at = ts
        job.failure_code = "expired"
        stats.expired += 1

    # 3. Mark active calls on disconnected/stale devices as interrupted (never blindly retry)
    stale_cutoff = ts - timedelta(seconds=stale_device_seconds)
    active_jobs = (
        await db.scalars(
            select(CallJob)
            .where(CallJob.status.in_(_ACTIVE_EXECUTION_STATUSES))
            .with_for_update(skip_locked=True)
        )
    ).all()
    for job in active_jobs:
        device = await db.scalar(select(Device).where(Device.id == job.device_id))
        is_stale = (
            device is None
            or not device.online
            or device.last_seen_at is None
            or device.last_seen_at < stale_cutoff
        )
        if is_stale:
            job.status = "interrupted"
            job.phone_state = "unknown"
            job.agent_state = "stopped"
            job.ended_at = ts
            job.failure_code = "connectivity_lost"
            job.failure_message = "Device lost connectivity during call; awaiting reconciliation."
            db.add(
                CallAuditLog(
                    id=new_uuid7(),
                    user_id=job.user_id,
                    call_id=job.call_id,
                    device_id=job.device_id,
                    actor_type="system",
                    action="execution_marked_uncertain",
                    detail_json='{"reason":"connectivity_lost"}',
                    created_at=ts,
                )
            )
            stats.marked_uncertain += 1

    # 4. Purge expired CallResult rows (24h default retention policy)
    purge_result = await db.execute(
        delete(CallResult).where(CallResult.retention_expires_at <= ts)
    )
    stats.purged_results = int(purge_result.rowcount or 0)  # type: ignore[attr-defined]

    await db.commit()

    # Push newly due jobs to online WebSocket devices after commit
    for job, device in to_push:
        if hub.is_connected(device.id):
            await hub.send_command(
                device.id,
                {
                    "type": "execute_call",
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
                    },
                },
            )

    return stats


async def scheduler_loop(
    database: Database,
    hub: DeviceConnectionHub,
    *,
    interval_seconds: float = 15.0,
) -> None:
    while True:
        try:
            async with database.sessions() as session:
                await run_scheduler_tick(session, hub)
        except asyncio.CancelledError:
            raise
        except Exception:
            _logger.warning("gateway_scheduler_tick_failed", exc_info=True)
        with suppress(asyncio.CancelledError):
            await asyncio.sleep(interval_seconds)
