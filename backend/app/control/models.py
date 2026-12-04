from datetime import datetime
from uuid import UUID

from sqlalchemy import BigInteger, CheckConstraint, DateTime, Integer, String, Text, Uuid
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import Mapped, mapped_column

from app.db.base import Base


class RuntimeConfig(Base):
    __tablename__ = "runtime_config"
    __table_args__ = (
        CheckConstraint(
            "starter_microcredits BETWEEN 0 AND 9000000000000000000 "
            "AND (starter_expiry_days IS NULL OR starter_expiry_days BETWEEN 1 AND 3650)",
            name="ck_runtime_starter_policy",
        ),
    )

    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    version: Mapped[int]
    settings: Mapped[dict[str, object]] = mapped_column(JSONB)
    flags: Mapped[dict[str, bool]] = mapped_column(JSONB)
    starter_microcredits: Mapped[int] = mapped_column(BigInteger)
    starter_expiry_days: Mapped[int | None]


class AuditEvent(Base):
    __tablename__ = "admin_audit_events"

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)
    actor_id: Mapped[UUID] = mapped_column(Uuid)
    request_id: Mapped[UUID] = mapped_column(Uuid)
    action: Mapped[str] = mapped_column(String(64))
    target: Mapped[str] = mapped_column(String(128))
    reason: Mapped[str] = mapped_column(Text)
    change: Mapped[dict[str, object]] = mapped_column(JSONB)
