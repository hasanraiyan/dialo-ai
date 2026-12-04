from datetime import datetime
from uuid import UUID

from sqlalchemy import (
    CheckConstraint,
    DateTime,
    ForeignKey,
    Index,
    LargeBinary,
    String,
    UniqueConstraint,
    Uuid,
    text,
)
from sqlalchemy.orm import Mapped, mapped_column

from app.core.identifiers import new_uuid7
from app.db.base import Base


class User(Base):
    __tablename__ = "users"
    __table_args__ = (
        UniqueConstraint("google_issuer", "google_subject_digest", name="uq_users_google_identity"),
        CheckConstraint("octet_length(google_subject_digest) = 32", name="ck_users_subject_digest"),
        CheckConstraint("role IN ('user', 'admin', 'super_admin')", name="ck_users_role"),
        CheckConstraint("status IN ('active', 'suspended', 'deleted')", name="ck_users_status"),
        CheckConstraint(
            "(status = 'deleted') = (deleted_at IS NOT NULL)", name="ck_users_deleted_at"
        ),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    google_issuer: Mapped[str] = mapped_column(String(64))
    google_subject_digest: Mapped[bytes] = mapped_column(LargeBinary)
    email: Mapped[str | None] = mapped_column(String(320))
    display_name: Mapped[str | None] = mapped_column(String(200))
    picture_url: Mapped[str | None] = mapped_column(String(2048))
    role: Mapped[str] = mapped_column(String(16), server_default="user")
    status: Mapped[str] = mapped_column(String(16), server_default="active")
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class DeviceSession(Base):
    __tablename__ = "user_sessions"
    __table_args__ = (
        CheckConstraint("client IN ('android', 'web')", name="ck_sessions_client"),
        CheckConstraint("expires_at > created_at", name="ck_sessions_expiry"),
        CheckConstraint(
            "(revoked_at IS NULL) = (revocation_reason IS NULL)", name="ck_sessions_revocation"
        ),
        CheckConstraint(
            "revocation_reason IN ('logout', 'owner', 'replay', "
            "'account_deleted', 'account_suspended')",
            name="ck_sessions_revocation_reason",
        ),
        Index("ix_sessions_owner_created", "user_id", "created_at", "id"),
    )

    # Each device session is the family of all refresh credentials issued to it.
    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"))
    client: Mapped[str] = mapped_column(String(8))
    device_label: Mapped[str | None] = mapped_column(String(80))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    last_activity_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    revocation_reason: Mapped[str | None] = mapped_column(String(20))


class RefreshCredential(Base):
    __tablename__ = "refresh_credentials"
    __table_args__ = (
        CheckConstraint("octet_length(token_digest) = 32", name="ck_refresh_token_digest"),
        CheckConstraint("used_at >= issued_at", name="ck_refresh_rotation_time"),
        Index("ix_refresh_session", "session_id"),
        Index(
            "uq_refresh_unspent_per_session",
            "session_id",
            unique=True,
            postgresql_where=text("used_at IS NULL"),
        ),
    )

    token_digest: Mapped[bytes] = mapped_column(LargeBinary, primary_key=True)
    session_id: Mapped[UUID] = mapped_column(ForeignKey("user_sessions.id", ondelete="CASCADE"))
    issued_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    used_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class UsedChallenge(Base):
    __tablename__ = "used_auth_challenges"
    __table_args__ = (
        CheckConstraint("octet_length(nonce_digest) = 32", name="ck_auth_challenge_digest"),
        Index("ix_auth_challenges_expires", "expires_at"),
    )

    nonce_digest: Mapped[bytes] = mapped_column(LargeBinary, primary_key=True)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
