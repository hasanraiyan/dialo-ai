from datetime import datetime
from uuid import UUID

from sqlalchemy import (
    Boolean,
    CheckConstraint,
    DateTime,
    ForeignKey,
    ForeignKeyConstraint,
    Index,
    Integer,
    String,
    Text,
    UniqueConstraint,
    Uuid,
)
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import Mapped, mapped_column

from app.core.identifiers import new_uuid7
from app.db.base import Base


class ConversationPreference(Base):
    __tablename__ = "conversation_preferences"

    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), primary_key=True
    )
    history_enabled: Mapped[bool] = mapped_column(Boolean, default=False, server_default="false")
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class TracePreference(Base):
    __tablename__ = "trace_preferences"

    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), primary_key=True
    )
    metadata_enabled: Mapped[bool] = mapped_column(Boolean, default=True, server_default="true")
    content_enabled: Mapped[bool] = mapped_column(Boolean, default=False, server_default="false")
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class Conversation(Base):
    __tablename__ = "conversations"
    __table_args__ = (Index("ix_conversations_owner_updated", "user_id", "updated_at", "id"),)

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"))
    title: Mapped[str] = mapped_column(String(160))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class ConversationMessage(Base):
    __tablename__ = "conversation_messages"
    __table_args__ = (
        UniqueConstraint("conversation_id", "position", name="uq_conversation_message_position"),
        CheckConstraint("role IN ('user', 'assistant')", name="ck_conversation_message_role"),
        CheckConstraint(
            "octet_length(content) BETWEEN 1 AND 65536", name="ck_conversation_message_size"
        ),
        Index("ix_conversation_messages_owner", "conversation_id", "position"),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    conversation_id: Mapped[UUID] = mapped_column(
        ForeignKey("conversations.id", ondelete="CASCADE")
    )
    position: Mapped[int] = mapped_column(Integer)
    role: Mapped[str] = mapped_column(String(16))
    content: Mapped[str] = mapped_column(Text)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class TraceSpan(Base):
    __tablename__ = "trace_spans"
    __table_args__ = (
        CheckConstraint("source IN ('android', 'backend')", name="ck_trace_span_source"),
        CheckConstraint(
            "status IN ('ok', 'error', 'running', 'cancelled', 'unknown')",
            name="ck_trace_span_status",
        ),
        Index("ix_trace_spans_owner_trace", "user_id", "trace_id", "started_at", "id"),
        Index("ix_trace_spans_owner_expiry", "user_id", "expires_at"),
    )

    user_id: Mapped[UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), primary_key=True
    )
    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    trace_id: Mapped[UUID] = mapped_column(Uuid)
    parent_span_id: Mapped[UUID | None] = mapped_column(Uuid)
    source: Mapped[str] = mapped_column(String(8))
    name: Mapped[str] = mapped_column(String(120))
    status: Mapped[str] = mapped_column(String(16))
    started_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    ended_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    model: Mapped[str | None] = mapped_column(String(120))
    provider: Mapped[str | None] = mapped_column(String(40))
    usage: Mapped[dict[str, int] | None] = mapped_column(JSONB)
    error_code: Mapped[str | None] = mapped_column(String(64))
    correlation_id: Mapped[UUID | None] = mapped_column(Uuid)
    partial: Mapped[bool] = mapped_column(Boolean, default=False, server_default="false")
    clock_skewed: Mapped[bool] = mapped_column(Boolean, default=False, server_default="false")
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class TraceContent(Base):
    __tablename__ = "trace_content"
    __table_args__ = (
        ForeignKeyConstraint(
            ["user_id", "span_id"],
            ["trace_spans.user_id", "trace_spans.id"],
            ondelete="CASCADE",
            name="fk_trace_content_span",
        ),
    )

    user_id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    span_id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    redacted_content: Mapped[str] = mapped_column(Text)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class TraceContentAudit(Base):
    __tablename__ = "trace_content_access_audits"
    __table_args__ = (Index("ix_trace_content_audit_owner", "owner_id", "accessed_at"),)

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    actor_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="RESTRICT"))
    owner_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="RESTRICT"))
    trace_id: Mapped[UUID] = mapped_column(Uuid)
    reason: Mapped[str] = mapped_column(String(500))
    accessed_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
