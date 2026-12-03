from datetime import datetime
from uuid import UUID

from sqlalchemy import (
    JSON,
    Boolean,
    CheckConstraint,
    DateTime,
    ForeignKey,
    String,
    UniqueConstraint,
    Uuid,
    func,
)
from sqlalchemy.orm import Mapped, mapped_column

from app.core.identifiers import new_uuid7
from app.db.base import Base


class Provider(Base):
    __tablename__ = "providers"

    id: Mapped[str] = mapped_column(String(80), primary_key=True)
    adapter: Mapped[str] = mapped_column(String(80))
    display_name: Mapped[str] = mapped_column(String(100))
    secret_ref: Mapped[str] = mapped_column(String(300))
    enabled: Mapped[bool] = mapped_column(Boolean)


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
