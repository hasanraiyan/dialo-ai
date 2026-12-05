from typing import Annotated

from pydantic import BaseModel, ConfigDict, Field, StrictInt, ValidationError
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.ext.asyncio import AsyncSession

from app.control.models import RuntimeConfig

Quota = Annotated[StrictInt, Field(ge=1, le=1_000_000)]


class Settings(BaseModel):
    model_config = ConfigDict(extra="ignore", frozen=True)

    user_requests_per_minute: Quota = 60


class Flags(BaseModel):
    model_config = ConfigDict(extra="ignore", frozen=True)


class Policy(BaseModel):
    version: Annotated[StrictInt, Field(ge=0)]
    settings: Settings
    flags: Flags


class PolicyUnavailable(RuntimeError):
    def __init__(self) -> None:
        super().__init__("runtime_policy_unavailable")


def policy_from_row(row: RuntimeConfig) -> Policy:
    try:
        return Policy(
            version=row.version,
            settings=Settings.model_validate(row.settings),
            flags=Flags.model_validate(row.flags),
        )
    except ValidationError:
        raise PolicyUnavailable() from None


async def current_policy(
    db: AsyncSession,
    *,
    lock: bool = False,
) -> Policy:
    try:
        row = await db.get(
            RuntimeConfig,
            1,
            populate_existing=True,
            with_for_update={"read": True} if lock else None,
        )
    except (SQLAlchemyError, TimeoutError, OSError):
        raise PolicyUnavailable() from None
    if row is None:
        raise PolicyUnavailable()
    return policy_from_row(row)
