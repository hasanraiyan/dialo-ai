from datetime import UTC, datetime
from uuid import UUID

from sqlalchemy.ext.asyncio import AsyncSession

from app.control.models import AuditEvent
from app.core.identifiers import new_uuid7


def redact(reason: str) -> str:
    return reason.strip()


def audit(
    db: AsyncSession,
    actor_id: UUID,
    request_id: UUID,
    action: str,
    target: str,
    reason: str,
    change: dict[str, object],
) -> None:
    db.add(
        AuditEvent(
            id=new_uuid7(),
            created_at=datetime.now(UTC),
            actor_id=actor_id,
            request_id=request_id,
            action=action,
            target=target,
            reason=reason,
            change=change,
        )
    )
