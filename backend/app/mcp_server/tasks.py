import asyncio
import json
from collections.abc import Callable
from datetime import UTC, datetime
from uuid import UUID

from mcp.shared.experimental.tasks.store import TaskStore
from mcp.types import (
    TASK_STATUS_CANCELLED,
    TASK_STATUS_COMPLETED,
    TASK_STATUS_FAILED,
    TASK_STATUS_INPUT_REQUIRED,
    TASK_STATUS_WORKING,
    CallToolResult,
    Result,
    Task,
    TaskMetadata,
    TaskStatus,
    TextContent,
)
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.db.session import Database
from app.gateway.models import CallJob, CallResult
from app.gateway.schemas import TERMINAL_CALL_STATUSES

_WORKING_STATUSES = frozenset(
    {"accepted", "queued", "scheduled", "dialing", "ringing", "in_progress", "finalizing"}
)


def map_call_status_to_task_status(status: str) -> TaskStatus:
    if status == "completed":
        return TASK_STATUS_COMPLETED
    if status == "cancelled":
        return TASK_STATUS_CANCELLED
    if status == "awaiting_approval":
        return TASK_STATUS_INPUT_REQUIRED
    if status in _WORKING_STATUSES:
        return TASK_STATUS_WORKING
    return TASK_STATUS_FAILED


def _job_to_task(job: CallJob) -> Task:
    msg = job.failure_message or (
        f"Call status: {job.status} (phone={job.phone_state}, ai={job.agent_state})"
    )
    return Task(
        taskId=str(job.call_id),
        status=map_call_status_to_task_status(job.status),
        statusMessage=msg,
        createdAt=job.created_at,
        lastUpdatedAt=job.ended_at or job.connected_at or job.started_at or job.created_at,
        ttl=86_400_000,
        pollInterval=10_000,
    )


class DialoTaskStore(TaskStore):
    """MCP Tasks store backed by PostgreSQL call_jobs and call_results."""

    def __init__(self, get_database: Callable[[], Database]) -> None:
        self._get_database = get_database
        self._events: dict[str, asyncio.Event] = {}

    async def create_task(self, metadata: TaskMetadata, task_id: str | None = None) -> Task:
        now = datetime.now(UTC)
        tid = task_id or "pending"
        return Task(
            taskId=tid,
            status=TASK_STATUS_WORKING,
            statusMessage="Call task created.",
            createdAt=now,
            lastUpdatedAt=now,
            ttl=metadata.ttl,
            pollInterval=10_000,
        )

    async def get_task(self, task_id: str) -> Task | None:
        try:
            cid = UUID(task_id)
        except ValueError:
            return None
        async with self._get_database().sessions() as db:
            job = await db.scalar(select(CallJob).where(CallJob.call_id == cid))
            if job is None:
                return None
            return _job_to_task(job)

    async def update_task(
        self,
        task_id: str,
        status: TaskStatus | None = None,
        status_message: str | None = None,
    ) -> Task:
        task = await self.get_task(task_id)
        if task is None:
            raise ValueError(f"Task {task_id} not found")
        if status is not None:
            task.status = status
        if status_message is not None:
            task.statusMessage = status_message
        task.lastUpdatedAt = datetime.now(UTC)
        await self.notify_update(task_id)
        return task

    async def store_result(self, task_id: str, result: Result) -> None:
        await self.notify_update(task_id)

    async def get_result(self, task_id: str) -> Result | None:
        try:
            cid = UUID(task_id)
        except ValueError:
            return None
        async with self._get_database().sessions() as db:
            return await self._build_result(db, cid)

    async def _build_result(self, db: AsyncSession, cid: UUID) -> Result | None:
        job = await db.scalar(select(CallJob).where(CallJob.call_id == cid))
        if job is None or job.status not in TERMINAL_CALL_STATUSES:
            return None
        res = await db.scalar(select(CallResult).where(CallResult.call_id == cid))
        payload: dict[str, object]
        if res is None:
            payload = {
                "call_id": str(job.call_id),
                "status": job.status,
                "outcome": "result_pending" if job.status == "completed" else job.status,
                "ended_by": job.ended_by or "unknown",
                "failure_code": job.failure_code,
            }
        else:
            duration = 0
            if job.connected_at is not None:
                end = job.ended_at or datetime.now(UTC)
                duration = max(0, int((end - job.connected_at).total_seconds()))
            payload = {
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
        return CallToolResult(
            content=[TextContent(type="text", text=json.dumps(payload))],
            structuredContent=payload,
            isError=job.status in {"failed", "interrupted", "declined", "expired"},
        )

    async def list_tasks(self, cursor: str | None = None) -> tuple[list[Task], str | None]:
        async with self._get_database().sessions() as db:
            rows = (
                await db.scalars(select(CallJob).order_by(CallJob.created_at.desc()).limit(20))
            ).all()
            return [_job_to_task(r) for r in rows], None

    async def delete_task(self, task_id: str) -> bool:
        return False

    async def wait_for_update(self, task_id: str) -> None:
        ev = self._events.setdefault(task_id, asyncio.Event())
        ev.clear()
        try:
            await asyncio.wait_for(ev.wait(), timeout=5.0)
        except TimeoutError:
            pass

    async def notify_update(self, task_id: str) -> None:
        ev = self._events.get(task_id)
        if ev is not None:
            ev.set()
