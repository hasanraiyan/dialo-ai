from datetime import datetime
from decimal import Decimal
from uuid import UUID

from sqlalchemy import (
    JSON,
    BigInteger,
    CheckConstraint,
    DateTime,
    ForeignKey,
    Index,
    Numeric,
    String,
    Uuid,
    text,
)
from sqlalchemy.orm import Mapped, mapped_column

from app.core.identifiers import new_uuid7
from app.db.base import Base

COST = Numeric(48, 10)


class Wallet(Base):
    __tablename__ = "wallets"
    __table_args__ = (CheckConstraint("available >= 0 AND reserved >= 0"),)

    user_id: Mapped[UUID] = mapped_column(ForeignKey("users.id"), primary_key=True)
    available: Mapped[int] = mapped_column(BigInteger, default=0)
    reserved: Mapped[int] = mapped_column(BigInteger, default=0)


class CreditTransaction(Base):
    __tablename__ = "credit_transactions"
    __table_args__ = (
        Index("ix_credit_history", "user_id", "id"),
        Index(
            "uq_credit_starter_per_wallet",
            "user_id",
            unique=True,
            postgresql_where=text("kind = 'starter'"),
        ),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True, default=new_uuid7)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("wallets.user_id"))
    actor_id: Mapped[UUID | None] = mapped_column(ForeignKey("users.id"))
    request_id: Mapped[UUID | None] = mapped_column(ForeignKey("credit_reservations.id"))
    reason: Mapped[str | None] = mapped_column(String(500))
    kind: Mapped[str] = mapped_column(String(20))
    amount: Mapped[int] = mapped_column(BigInteger)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class StarterPolicy(Base):
    __tablename__ = "credit_starter_policies"
    __table_args__ = (
        CheckConstraint("amount >= 0"),
        CheckConstraint("expiry_days BETWEEN 1 AND 3650"),
    )

    id: Mapped[int] = mapped_column(BigInteger, primary_key=True)
    actor_id: Mapped[UUID] = mapped_column(ForeignKey("users.id"))
    amount: Mapped[int] = mapped_column(BigInteger)
    expiry_days: Mapped[int | None]
    reason: Mapped[str] = mapped_column(String(500))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class Grant(Base):
    __tablename__ = "credit_grants"
    __table_args__ = (
        CheckConstraint("remaining >= 0"),
        Index("ix_credit_grants_owner", "user_id"),
    )

    id: Mapped[UUID] = mapped_column(ForeignKey("credit_transactions.id"), primary_key=True)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("wallets.user_id"))
    remaining: Mapped[int] = mapped_column(BigInteger)
    expires_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


class Budget(Base):
    __tablename__ = "spending_budgets"
    __table_args__ = (CheckConstraint("cap >= 0 AND reserved >= 0 AND spent >= 0"),)

    scope: Mapped[str] = mapped_column(String(100), primary_key=True)
    cap: Mapped[Decimal] = mapped_column(COST)
    reserved: Mapped[Decimal] = mapped_column(COST, default=Decimal(0))
    spent: Mapped[Decimal] = mapped_column(COST, default=Decimal(0))


class Reservation(Base):
    __tablename__ = "credit_reservations"
    __table_args__ = (
        CheckConstraint(
            "unclassified_input >= 0 AND unclassified_output >= 0",
            name="ck_live_unclassified_usage",
        ),
        CheckConstraint("credits >= 0 AND provider_cost >= 0"),
        CheckConstraint("state IN ('held', 'started', 'pending', 'settled', 'released')"),
        Index("ix_credit_reservation_recovery", "state", "recover_at"),
        Index("ix_credit_usage_owner", "user_id", "id"),
        Index(
            "uq_credit_reservation_idempotency",
            "user_id",
            "idempotency_digest",
            unique=True,
            postgresql_where=text("idempotency_digest IS NOT NULL"),
        ),
    )

    id: Mapped[UUID] = mapped_column(Uuid, primary_key=True)
    user_id: Mapped[UUID] = mapped_column(ForeignKey("wallets.user_id"))
    model_id: Mapped[str] = mapped_column(ForeignKey("models.id"))
    provider_id: Mapped[str] = mapped_column(ForeignKey("providers.id"))
    price_id: Mapped[UUID] = mapped_column(ForeignKey("model_pricing.id"))
    capability: Mapped[str] = mapped_column(String(12))
    credits: Mapped[int] = mapped_column(BigInteger)
    provider_cost: Mapped[Decimal] = mapped_column(COST)
    allocations: Mapped[dict[str, int]] = mapped_column(JSON)
    maximum_units: Mapped[dict[str, int]] = mapped_column(JSON)
    state: Mapped[str] = mapped_column(String(12))
    deadline: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    recover_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    usage: Mapped[dict[str, int] | None] = mapped_column(JSON)
    charged: Mapped[int | None] = mapped_column(BigInteger)
    overrun: Mapped[Decimal | None] = mapped_column(COST)
    actual_cost: Mapped[Decimal | None] = mapped_column(COST)
    unclassified_input: Mapped[int] = mapped_column(BigInteger, server_default="0")
    unclassified_output: Mapped[int] = mapped_column(BigInteger, server_default="0")
    idempotency_digest: Mapped[str | None] = mapped_column(String(64))
    provider_request_id: Mapped[str | None] = mapped_column(String(160))


class LiveLease(Base):
    __tablename__ = "live_sessions"

    user_id: Mapped[UUID] = mapped_column(ForeignKey("wallets.user_id"), primary_key=True)
    reservation_id: Mapped[UUID] = mapped_column(ForeignKey("credit_reservations.id"))
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))


class RateWindow(Base):
    __tablename__ = "rate_limits"
    __table_args__ = (Index("ix_credit_rate_window_expires", "expires_at"),)

    scope: Mapped[str] = mapped_column(String(120), primary_key=True)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), primary_key=True)
    requests: Mapped[int]
