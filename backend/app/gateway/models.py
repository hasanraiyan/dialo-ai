from datetime import datetime
from uuid import UUID

from sqlalchemy import (
    Boolean,
    CheckConstraint,
    DateTime,
    ForeignKey,
    Index,
    Integer,
    LargeBinary,
    String,
    Text,
    Uuid,
    text,
)
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import Mapped, mapped_column

from app.core.identifiers import new_uuid7
from app.db.base import Base


class Device(Base):
    __tablename__ = "devices"
    __table_args__ = (
        Index("ix_devices_user_created", "user_id", "created_at"),
        Index(
            "uq_devices_default_per_user",
            "user_id",
            unique=True,
            postgresql_where=text("is_default IS TRUE AND revoked_at IS NULL"),
        ),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"))
    name: Mapped[str] = mapped_column(String(120))
    is_default: Mapped[bool] = mapped_column(Boolean, server_default="false")
    online: Mapped[bool] = mapped_column(Boolean, server_default="false")
    last_seen_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    call_state: Mapped[str] = mapped_column(String(32), server_default="idle")
    ai_enabled: Mapped[bool] = mapped_column(Boolean, server_default="false")
    voice_model_ready: Mapped[bool] = mapped_column(Boolean, server_default="false")
    audio_helper_ready: Mapped[bool] = mapped_column(Boolean, server_default="false")
    default_dialer: Mapped[bool] = mapped_column(Boolean, server_default="false")
    remote_calling_enabled: Mapped[bool] = mapped_column(Boolean, server_default="false")
    queued_calls: Mapped[int] = mapped_column(Integer, server_default="0")
    fcm_token: Mapped[str | None] = mapped_column(String(512))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class DeviceSim(Base):
    __tablename__ = "device_sims"
    __table_args__ = (Index("ix_device_sims_device", "device_id"),)

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    device_id: Mapped[UUID] = mapped_column(ForeignKey("devices.id", ondelete="CASCADE"))
    sim_id: Mapped[str] = mapped_column(String(120))
    carrier: Mapped[str] = mapped_column(String(120), server_default="")
    label: Mapped[str] = mapped_column(String(120), server_default="")
    is_default: Mapped[bool] = mapped_column(Boolean, server_default="false")


class DeviceCredential(Base):
    __tablename__ = "device_credentials"
    __table_args__ = (
        CheckConstraint("octet_length(token_digest) = 32", name="ck_device_cred_digest"),
        Index("ix_device_creds_device", "device_id"),
        Index("ix_device_creds_digest", "token_digest", unique=True),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    device_id: Mapped[UUID] = mapped_column(ForeignKey("devices.id", ondelete="CASCADE"))
    token_digest: Mapped[bytes] = mapped_column(LargeBinary)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    last_used_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class CallJob(Base):
    __tablename__ = "call_jobs"
    __table_args__ = (
        CheckConstraint("if_busy IN ('reject', 'queue')", name="ck_call_jobs_if_busy"),
        CheckConstraint(
            "max_duration_seconds >= 30 AND max_duration_seconds <= 300",
            name="ck_call_jobs_duration",
        ),
        CheckConstraint("mode IN ('managed_ai', 'native')", name="ck_call_jobs_mode"),
        Index("ix_call_jobs_user_created", "user_id", "created_at"),
        Index("ix_call_jobs_device_status", "device_id", "status"),
        Index(
            "uq_call_jobs_idempotency",
            "user_id",
            "idempotency_key",
            unique=True,
            postgresql_where=text("project_id IS NULL AND idempotency_key IS NOT NULL"),
        ),
        Index(
            "uq_call_jobs_project_idempotency",
            "project_id",
            "idempotency_key",
            unique=True,
            postgresql_where=text("project_id IS NOT NULL AND idempotency_key IS NOT NULL"),
        ),
    )

    call_id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"))
    device_id: Mapped[UUID] = mapped_column(ForeignKey("devices.id", ondelete="CASCADE"))
    project_id: Mapped[UUID | None] = mapped_column(
        ForeignKey("developer_projects.id", ondelete="CASCADE")
    )
    request_fingerprint: Mapped[bytes | None] = mapped_column(LargeBinary)
    client_id: Mapped[str | None] = mapped_column(String(128))
    grant_id: Mapped[UUID | None] = mapped_column(Uuid)
    phone_number: Mapped[str] = mapped_column(String(32))
    mode: Mapped[str] = mapped_column(String(16), server_default="managed_ai")
    objective: Mapped[str] = mapped_column(Text)
    instructions: Mapped[str] = mapped_column(Text, server_default="")
    language: Mapped[str] = mapped_column(String(64), server_default="")
    sim_id: Mapped[str | None] = mapped_column(String(120))
    media_url: Mapped[str | None] = mapped_column(String(2048))
    stream_id: Mapped[UUID | None] = mapped_column(Uuid)
    if_busy: Mapped[str] = mapped_column(String(16), server_default="reject")
    status: Mapped[str] = mapped_column(String(32), server_default="accepted")
    phone_state: Mapped[str] = mapped_column(String(32), server_default="idle")
    agent_state: Mapped[str] = mapped_column(String(32), server_default="idle")
    scheduled_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    expires_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    max_duration_seconds: Mapped[int] = mapped_column(Integer, server_default="180")
    idempotency_key: Mapped[str | None] = mapped_column(String(128))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    started_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    connected_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    ended_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    failure_code: Mapped[str | None] = mapped_column(String(64))
    failure_message: Mapped[str | None] = mapped_column(Text)
    ended_by: Mapped[str | None] = mapped_column(String(32))


class CallEvent(Base):
    __tablename__ = "call_events"
    __table_args__ = (Index("ix_call_events_call_seq", "call_id", "seq"),)

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    call_id: Mapped[UUID] = mapped_column(ForeignKey("call_jobs.call_id", ondelete="CASCADE"))
    seq: Mapped[int] = mapped_column(Integer)
    event_type: Mapped[str] = mapped_column(String(48))
    status: Mapped[str] = mapped_column(String(32))
    phone_state: Mapped[str] = mapped_column(String(32))
    agent_state: Mapped[str] = mapped_column(String(32))
    payload_json: Mapped[str] = mapped_column(Text, server_default="{}")
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class CallResult(Base):
    __tablename__ = "call_results"

    call_id: Mapped[UUID] = mapped_column(
        ForeignKey("call_jobs.call_id", ondelete="CASCADE"), primary_key=True
    )
    outcome: Mapped[str] = mapped_column(String(64))
    summary: Mapped[str] = mapped_column(Text, server_default="")
    key_findings_json: Mapped[str] = mapped_column(Text, server_default="[]")
    action_items_json: Mapped[str] = mapped_column(Text, server_default="[]")
    commitments_made_json: Mapped[str] = mapped_column(Text, server_default="[]")
    transcript_available: Mapped[bool] = mapped_column(Boolean, server_default="false")
    retention_expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class CallAuditLog(Base):
    __tablename__ = "call_audit_logs"
    __table_args__ = (Index("ix_call_audit_user_created", "user_id", "created_at"),)

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"))
    call_id: Mapped[UUID | None] = mapped_column(Uuid)
    device_id: Mapped[UUID | None] = mapped_column(Uuid)
    actor_type: Mapped[str] = mapped_column(String(24))
    action: Mapped[str] = mapped_column(String(64))
    detail_json: Mapped[str] = mapped_column(Text, server_default="{}")
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class DeviceSocketLease(Base):
    __tablename__ = "device_socket_leases"

    device_id: Mapped[UUID] = mapped_column(
        ForeignKey("devices.id", ondelete="CASCADE"), primary_key=True
    )
    lease_id: Mapped[UUID] = mapped_column(Uuid, unique=True)
    owner_id: Mapped[UUID] = mapped_column(Uuid)
    native_calls: Mapped[bool] = mapped_column(Boolean)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)


class DeviceSocketCommand(Base):
    __tablename__ = "device_socket_commands"
    __table_args__ = (Index("ix_device_socket_commands_owner_id_id", "owner_id", "id"),)

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    device_id: Mapped[UUID] = mapped_column(ForeignKey("devices.id", ondelete="CASCADE"))
    lease_id: Mapped[UUID] = mapped_column(Uuid)
    owner_id: Mapped[UUID] = mapped_column(Uuid)
    message: Mapped[dict[str, object]] = mapped_column(JSONB)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)
