from app.gateway.models import CallJob


def call_command(job: CallJob, *, requires_approval: bool = False) -> dict[str, object]:
    call = {
        "call_id": str(job.call_id),
        "mode": job.mode or "managed_ai",
        "phone_number": job.phone_number,
        "objective": job.objective,
        "instructions": job.instructions,
        "language": job.language,
        "max_duration_seconds": job.max_duration_seconds,
        "if_busy": job.if_busy,
        "sim_id": job.sim_id,
        "idempotency_key": str(job.call_id) if job.project_id else job.idempotency_key,
        "created_at_ms": int(job.created_at.timestamp() * 1000),
        "requires_approval": requires_approval,
    }
    if job.stream_id is not None:
        call["stream_id"] = str(job.stream_id)
    if job.expires_at is not None:
        call["expires_at_ms"] = int(job.expires_at.timestamp() * 1000)
    return {
        "type": "approval_required" if requires_approval else "execute_call",
        "call": call,
    }
