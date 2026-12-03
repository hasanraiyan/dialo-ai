from datetime import datetime, timedelta
from decimal import Decimal

from sqlalchemy import delete
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.ext.asyncio import AsyncSession

from app.credits.config import CreditSettings
from app.credits.models import Budget, RateWindow
from app.credits.wallet import CreditError


async def count_request(db: AsyncSession, now: datetime, limits: dict[str, int]) -> None:
    end = now.replace(second=0, microsecond=0) + timedelta(minutes=1)
    for scope, limit in sorted(limits.items()):
        result = await db.scalar(
            insert(RateWindow)
            .values(scope=scope, expires_at=end, requests=1)
            .on_conflict_do_update(
                index_elements=[RateWindow.scope, RateWindow.expires_at],
                set_={"requests": RateWindow.requests + 1},
                where=RateWindow.requests < limit,
            )
            .returning(RateWindow.requests)
        )
        if result is None:
            raise CreditError("rate_limited")


async def lock_budgets(
    db: AsyncSession, config: CreditSettings, provider_id: str
) -> tuple[Budget, Budget]:
    provider_scope = f"provider:{provider_id}"
    caps = (
        ("global", config.global_cap_usd),
        (provider_scope, config.provider_caps_usd.get(provider_id, Decimal(0))),
    )
    budgets = []
    for scope, cap in caps:
        await db.execute(insert(Budget).values(scope=scope, cap=cap).on_conflict_do_nothing())
        budget = await db.get(Budget, scope, with_for_update=True, populate_existing=True)
        if budget is None:
            raise RuntimeError("Spending budget row unavailable.")
        budget.cap = cap
        budgets.append(budget)
    return budgets[0], budgets[1]


async def prune_windows(db: AsyncSession, now: datetime) -> None:
    await db.execute(delete(RateWindow).where(RateWindow.expires_at <= now))
