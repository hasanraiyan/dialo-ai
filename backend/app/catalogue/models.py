from datetime import datetime
from uuid import UUID

from sqlalchemy import (
    JSON,
    Boolean,
    CheckConstraint,
    DateTime,
    ForeignKey,
    Index,
    LargeBinary,
    String,
    UniqueConstraint,
    Uuid,
    func,
)
from sqlalchemy.orm import Mapped, mapped_column

from app.core.identifiers import new_uuid7
from app.db.base import Base


class ProviderSecret(Base):
    __tablename__ = "provider_secrets"
    __table_args__ = (
        CheckConstraint("credential_version > 0", name="ck_provider_secret_credential_version"),
        CheckConstraint("encryption_schema_version > 0", name="ck_provider_secret_schema_version"),
        CheckConstraint("key_version > 0", name="ck_provider_secret_key_version"),
        CheckConstraint(
            "reference ~ '^dialo-db:v1:[0-9a-f]{32}:[1-9][0-9]{0,9}$'",
            name="ck_provider_secret_reference",
        ),
        CheckConstraint("octet_length(nonce) = 12", name="ck_provider_secret_nonce_length"),
        CheckConstraint("octet_length(ciphertext) > 16", name="ck_provider_secret_ciphertext"),
        UniqueConstraint("credential_id", "credential_version", name="uq_provider_secret_version"),
        {"schema": "dialo_private"},
    )

    reference: Mapped[str] = mapped_column(String(120), primary_key=True)
    credential_id: Mapped[UUID] = mapped_column(
        ForeignKey("provider_credentials.id", ondelete="CASCADE"), nullable=False, index=True
    )
    credential_version: Mapped[int] = mapped_column(nullable=False)
    encryption_schema_version: Mapped[int] = mapped_column(nullable=False)
    key_version: Mapped[int] = mapped_column(nullable=False)
    nonce: Mapped[bytes] = mapped_column(LargeBinary(12), nullable=False)
    ciphertext: Mapped[bytes] = mapped_column(LargeBinary, nullable=False)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.clock_timestamp(), nullable=False
    )


class LegacyProviderSecretReference(Base):
    __tablename__ = "legacy_provider_secret_references"
    __table_args__ = (
        UniqueConstraint("credential_id", "position", name="uq_legacy_provider_secret_position"),
        CheckConstraint("position >= 0", name="ck_legacy_provider_secret_position"),
        {"schema": "dialo_private"},
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    credential_id: Mapped[UUID] = mapped_column(
        ForeignKey("provider_credentials.id", ondelete="CASCADE"), nullable=False
    )
    position: Mapped[int] = mapped_column(nullable=False)
    was_current: Mapped[bool] = mapped_column(Boolean, nullable=False)
    reference: Mapped[str] = mapped_column(String(300), nullable=False)


class Provider(Base):
    __tablename__ = "providers"

    id: Mapped[str] = mapped_column(String(80), primary_key=True)
    adapter: Mapped[str] = mapped_column(String(80))
    display_name: Mapped[str] = mapped_column(String(100))
    base_url: Mapped[str | None] = mapped_column(String(512))
    live_url: Mapped[str | None] = mapped_column(String(512))
    endpoint_revision: Mapped[int] = mapped_column(default=0)
    enabled: Mapped[bool] = mapped_column(Boolean)


class ProviderCredential(Base):
    __tablename__ = "provider_credentials"
    __table_args__ = (
        CheckConstraint("requests_per_minute > 0", name="ck_credential_rate"),
        CheckConstraint("priority BETWEEN 0 AND 1000", name="ck_credential_priority"),
        CheckConstraint(
            "NOT enabled OR (revoked_at IS NULL AND secret_ref IS NOT NULL)",
            name="ck_credential_eligible",
        ),
        Index("ix_provider_credential_selection", "provider_id", "enabled", "priority", "id"),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    provider_id: Mapped[str] = mapped_column(ForeignKey("providers.id"))
    endpoint_revision: Mapped[int]
    label: Mapped[str] = mapped_column(String(100))
    secret_ref: Mapped[str | None] = mapped_column(String(300), unique=True)
    retired_refs: Mapped[list[str]] = mapped_column(JSON, default=list)
    priority: Mapped[int]
    requests_per_minute: Mapped[int | None]
    enabled: Mapped[bool]
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    cooldown_until: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class Model(Base):
    __tablename__ = "models"
    __table_args__ = (UniqueConstraint("provider_id", "upstream_id", name="uq_model_upstream"),)

    id: Mapped[str] = mapped_column(String(80), primary_key=True)
    provider_id: Mapped[str] = mapped_column(ForeignKey("providers.id"))
    upstream_id: Mapped[str] = mapped_column(String(160))
    display_name: Mapped[str] = mapped_column(String(100))
    capabilities: Mapped[list[str]] = mapped_column(JSON)
    limits: Mapped[dict[str, int | None]] = mapped_column(JSON)
    enabled: Mapped[bool] = mapped_column(Boolean)
    published: Mapped[bool] = mapped_column(Boolean, default=True)


class PricingVersion(Base):
    __tablename__ = "model_pricing"
    __table_args__ = (
        UniqueConstraint("model_id", "version", name="uq_model_pricing_version"),
        CheckConstraint("version > 0", name="ck_model_pricing_version"),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    model_id: Mapped[str] = mapped_column(ForeignKey("models.id"))
    version: Mapped[int]
    effective_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.clock_timestamp()
    )
    rates: Mapped[dict[str, dict[str, str]]] = mapped_column(JSON)
