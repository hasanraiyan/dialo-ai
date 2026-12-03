from datetime import datetime
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Query, Response
from pydantic import BaseModel, PlainSerializer
from sqlalchemy import select

from app.auth.http import Current, Db, no_store
from app.credits.models import CreditTransaction, Reservation
from app.credits.wallet import clock, expire, lock_wallet

router = APIRouter(prefix="/api/v1", tags=["credits"])
PageSize = Annotated[int, Query(ge=1, le=100)]
Microcredits = Annotated[int, PlainSerializer(str, return_type=str)]


class WalletView(BaseModel):
    available_microcredits: Microcredits
    reserved_microcredits: Microcredits


class UsageItem(BaseModel):
    id: UUID
    model_id: str
    price_id: UUID
    capability: str
    status: str
    created_at: datetime
    usage: dict[str, int] | None
    charged_microcredits: Microcredits | None


class TransactionItem(BaseModel):
    id: UUID
    kind: str
    amount_microcredits: Microcredits
    created_at: datetime


class UsagePage(BaseModel):
    items: list[UsageItem]
    next_cursor: UUID | None


class TransactionPage(BaseModel):
    items: list[TransactionItem]
    next_cursor: UUID | None


@router.get("/wallet")
async def wallet(principal: Current, db: Db, response: Response) -> WalletView:
    no_store(response)
    balance = await lock_wallet(db, principal.user.id)
    await expire(db, balance, await clock(db))
    result = WalletView(
        available_microcredits=balance.available, reserved_microcredits=balance.reserved
    )
    await db.commit()
    return result


@router.get("/usage")
async def usage(
    principal: Current,
    db: Db,
    response: Response,
    limit: PageSize = 25,
    before: UUID | None = None,
) -> UsagePage:
    no_store(response)
    query = select(Reservation).where(Reservation.user_id == principal.user.id)
    if before is not None:
        query = query.where(Reservation.id < before)
    rows = (await db.scalars(query.order_by(Reservation.id.desc()).limit(limit + 1))).all()
    return UsagePage(
        items=[
            UsageItem(
                id=row.id,
                model_id=row.model_id,
                price_id=row.price_id,
                capability=row.capability,
                status=row.state,
                created_at=row.created_at,
                usage=row.usage,
                charged_microcredits=row.charged,
            )
            for row in rows[:limit]
        ],
        next_cursor=rows[limit - 1].id if len(rows) > limit else None,
    )


@router.get("/credit-transactions")
async def transactions(
    principal: Current,
    db: Db,
    response: Response,
    limit: PageSize = 25,
    before: UUID | None = None,
) -> TransactionPage:
    no_store(response)
    query = select(CreditTransaction).where(CreditTransaction.user_id == principal.user.id)
    if before is not None:
        query = query.where(CreditTransaction.id < before)
    rows = (await db.scalars(query.order_by(CreditTransaction.id.desc()).limit(limit + 1))).all()
    return TransactionPage(
        items=[
            TransactionItem(
                id=row.id, kind=row.kind, amount_microcredits=row.amount, created_at=row.created_at
            )
            for row in rows[:limit]
        ],
        next_cursor=rows[limit - 1].id if len(rows) > limit else None,
    )
