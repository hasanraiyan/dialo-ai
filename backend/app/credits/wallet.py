from datetime import datetime, timedelta
from uuid import UUID

from sqlalchemy import func, select
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.accounts import AccountHooks
from app.auth.service import Principal
from app.auth.types import Role
from app.core.identifiers import new_uuid7
from app.credits.config import MAX_SUBUNITS, CreditSettings
from app.credits.models import CreditTransaction, Grant, StarterPolicy, Wallet
from app.observability.service import erase_user_records


class CreditError(Exception):
    pass


async def clock(db: AsyncSession) -> datetime:
    now = await db.scalar(select(func.clock_timestamp()))
    if not isinstance(now, datetime):
        raise RuntimeError("Database clock unavailable.")
    return now


async def lock_wallet(db: AsyncSession, user_id: UUID) -> Wallet:
    await db.execute(insert(Wallet).values(user_id=user_id).on_conflict_do_nothing())
    wallet = await db.get(Wallet, user_id, with_for_update=True, populate_existing=True)
    if wallet is None:
        raise RuntimeError("Wallet row unavailable.")
    return wallet


def record(
    db: AsyncSession,
    wallet: Wallet,
    now: datetime,
    amount: int,
    kind: str,
    *,
    actor_id: UUID | None = None,
    request_id: UUID | None = None,
    reason: str | None = None,
) -> UUID:
    entry = CreditTransaction(
        id=new_uuid7(),
        user_id=wallet.user_id,
        actor_id=actor_id,
        reason=reason,
        kind=kind,
        amount=amount,
        created_at=now,
        request_id=request_id,
    )
    db.add(entry)
    return entry.id


async def expire(db: AsyncSession, wallet: Wallet, now: datetime) -> None:
    grants = await db.scalars(
        select(Grant).where(
            Grant.user_id == wallet.user_id,
            Grant.remaining > 0,
            Grant.expires_at <= now,
        )
    )
    amount = 0
    for grant in grants:
        amount += grant.remaining
        grant.remaining = 0
    if amount:
        wallet.available -= amount
        record(db, wallet, now, -amount, "expiry")


async def allocate(db: AsyncSession, wallet: Wallet, amount: int) -> dict[str, int]:
    if amount > wallet.available:
        raise CreditError("insufficient_credits")
    if not amount:
        return {}
    grants = await db.scalars(
        select(Grant)
        .where(Grant.user_id == wallet.user_id, Grant.remaining > 0)
        .order_by(Grant.expires_at.asc().nulls_last(), Grant.id)
    )
    allocation = {}
    remaining = amount
    for grant in grants:
        taken = min(remaining, grant.remaining)
        grant.remaining -= taken
        allocation[str(grant.id)] = taken
        remaining -= taken
        if remaining == 0:
            break
    if remaining:
        raise RuntimeError("Credit grant projection is inconsistent.")
    wallet.available -= amount
    return allocation


async def grant(
    db: AsyncSession,
    wallet: Wallet,
    now: datetime,
    amount: int,
    kind: str,
    *,
    expires_at: datetime | None = None,
    actor_id: UUID | None = None,
    reason: str | None = None,
) -> None:
    if amount + wallet.available + wallet.reserved > MAX_SUBUNITS:
        raise CreditError("wallet_limit")
    entry_id = record(db, wallet, now, amount, kind, actor_id=actor_id, reason=reason)
    await db.flush()
    db.add(Grant(id=entry_id, user_id=wallet.user_id, remaining=amount, expires_at=expires_at))
    wallet.available += amount


def require_operator(actor: Principal) -> None:
    if actor.user.status != "active" or actor.user.role not in {Role.ADMIN, Role.SUPER_ADMIN}:
        raise PermissionError("Credit mutation forbidden.")



async def adjust(
    db: AsyncSession,
    actor: Principal,
    user_id: UUID,
    amount: int,
    reason: str,
    *,
    expires_at: datetime | None = None,
) -> None:
    require_operator(actor)
    reason = reason.strip()
    if not reason or len(reason) > 500 or not 0 < abs(amount) <= MAX_SUBUNITS:
        raise CreditError("invalid_adjustment")
    wallet = await lock_wallet(db, user_id)
    now = await clock(db)
    if expires_at is not None and (expires_at.tzinfo is None or expires_at <= now or amount < 0):
        raise CreditError("invalid_expiry")
    await expire(db, wallet, now)
    if amount > 0:
        await grant(
            db,
            wallet,
            now,
            amount,
            "admin_grant",
            expires_at=expires_at,
            actor_id=actor.user.id,
            reason=reason,
        )
    else:
        await allocate(db, wallet, -amount)
        record(db, wallet, now, amount, "admin_deduct", actor_id=actor.user.id, reason=reason)
    await db.flush()


async def configure_starter(
    db: AsyncSession,
    actor: Principal,
    amount: int,
    expiry_days: int | None,
    reason: str,
) -> None:
    require_operator(actor)
    if actor.user.role != Role.SUPER_ADMIN:
        raise PermissionError("Starter policy mutation forbidden.")
    reason = reason.strip()
    if (
        not reason
        or len(reason) > 500
        or not 0 <= amount <= MAX_SUBUNITS
        or (expiry_days is not None and not 1 <= expiry_days <= 3650)
    ):
        raise CreditError("invalid_starter_policy")
    db.add(
        StarterPolicy(
            actor_id=actor.user.id,
            amount=amount,
            expiry_days=expiry_days,
            reason=reason,
            created_at=await clock(db),
        )
    )
    await db.flush()


class CreditAccountHooks(AccountHooks):
    def __init__(self, config: CreditSettings, downstream: AccountHooks | None = None) -> None:
        self.config = config
        self.downstream = downstream

    async def initialize(self, db: AsyncSession, user_id: UUID) -> None:
        wallet = await lock_wallet(db, user_id)
        existing = await db.scalar(
            select(CreditTransaction.id).where(
                CreditTransaction.user_id == user_id, CreditTransaction.kind == "starter"
            )
        )
        if existing is None:
            now = await clock(db)
            policy = await db.scalar(
                select(StarterPolicy).order_by(StarterPolicy.id.desc()).limit(1)
            )
            days = policy.expiry_days if policy else self.config.starter_expiry_days
            amount = policy.amount if policy else self.config.starter_microcredits
            await grant(
                db,
                wallet,
                now,
                amount,
                "starter",
                expires_at=now + timedelta(days=days) if days else None,
            )
        if self.downstream is not None:
            await self.downstream.initialize(db, user_id)

    async def erase(self, db: AsyncSession, user_id: UUID) -> None:
        await erase_user_records(db, user_id)
        if self.downstream is not None:
            await self.downstream.erase(db, user_id)
