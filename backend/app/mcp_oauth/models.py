from datetime import datetime
from uuid import UUID

from sqlalchemy import (
    Boolean,
    CheckConstraint,
    DateTime,
    ForeignKey,
    Index,
    LargeBinary,
    String,
    Text,
    Uuid,
)
from sqlalchemy.orm import Mapped, mapped_column

from app.core.identifiers import new_uuid7
from app.db.base import Base


class OAuthClient(Base):
    __tablename__ = "oauth_clients"
    __table_args__ = (
        CheckConstraint(
            "registration_type IN ('dcr', 'cimd', 'predefined')",
            name="ck_oauth_clients_reg_type",
        ),
        Index("ix_oauth_clients_client_id", "client_id", unique=True),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    client_id: Mapped[str] = mapped_column(String(256))
    client_name: Mapped[str] = mapped_column(String(200))
    registration_type: Mapped[str] = mapped_column(String(16), server_default="dcr")
    redirect_uris_json: Mapped[str] = mapped_column(Text, server_default="[]")
    scopes_json: Mapped[str] = mapped_column(Text, server_default="[]")
    client_secret_digest: Mapped[bytes | None] = mapped_column(LargeBinary)
    metadata_url: Mapped[str | None] = mapped_column(String(2048))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class OAuthGrant(Base):
    __tablename__ = "oauth_grants"
    __table_args__ = (
        Index("ix_oauth_grants_user_client", "user_id", "client_id"),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"))
    client_id: Mapped[str] = mapped_column(String(256))
    scopes_json: Mapped[str] = mapped_column(Text, server_default="[]")
    require_call_approval: Mapped[bool] = mapped_column(Boolean, server_default="true")
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class OAuthAuthorizationCode(Base):
    __tablename__ = "oauth_authorization_codes"
    __table_args__ = (
        CheckConstraint("octet_length(code_digest) = 32", name="ck_oauth_code_digest"),
        Index("ix_oauth_codes_expires", "expires_at"),
    )

    code_digest: Mapped[bytes] = mapped_column(LargeBinary, primary_key=True)
    grant_id: Mapped[UUID] = mapped_column(ForeignKey("oauth_grants.id", ondelete="CASCADE"))
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"))
    client_id: Mapped[str] = mapped_column(String(256))
    redirect_uri: Mapped[str] = mapped_column(String(2048))
    code_challenge: Mapped[str] = mapped_column(String(256))
    code_challenge_method: Mapped[str] = mapped_column(String(16), server_default="S256")
    scopes_json: Mapped[str] = mapped_column(Text, server_default="[]")
    resource: Mapped[str | None] = mapped_column(String(2048))
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    used_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class OAuthToken(Base):
    __tablename__ = "oauth_tokens"
    __table_args__ = (
        CheckConstraint("octet_length(token_digest) = 32", name="ck_oauth_token_digest"),
        CheckConstraint("token_type IN ('access', 'refresh')", name="ck_oauth_token_type"),
        Index("ix_oauth_tokens_grant", "grant_id"),
        Index("ix_oauth_tokens_expires", "expires_at"),
    )

    token_digest: Mapped[bytes] = mapped_column(LargeBinary, primary_key=True)
    token_type: Mapped[str] = mapped_column(String(16))
    grant_id: Mapped[UUID] = mapped_column(ForeignKey("oauth_grants.id", ondelete="CASCADE"))
    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"))
    client_id: Mapped[str] = mapped_column(String(256))
    scopes_json: Mapped[str] = mapped_column(Text, server_default="[]")
    issued_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
