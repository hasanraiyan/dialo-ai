from typing import Annotated

from pydantic import BaseModel, ConfigDict, Field, StrictBool, StrictInt, ValidationError
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.ext.asyncio import AsyncSession

from app.catalogue.schemas import Capability, PublicID
from app.control.models import RuntimeConfig
from app.credits.config import MAX_SUBUNITS, Cap
from app.credits.errors import CreditError

RetentionDays = Annotated[StrictInt, Field(ge=1, le=3650)]
LiveSeconds = Annotated[StrictInt, Field(ge=1, le=480)]
Quota = Annotated[StrictInt, Field(ge=1, le=1_000_000)]


class Settings(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)

    user_requests_per_minute: Quota
    model_requests_per_minute: Quota
    capability_requests_per_minute: Quota
    global_cap_usd: Cap
    provider_caps_usd: dict[PublicID, Cap]
    history_retention_days: RetentionDays
    trace_retention_days: RetentionDays
    live_session_seconds: LiveSeconds


class StarterSettings(BaseModel):
    amount_microcredits: Annotated[StrictInt, Field(ge=0, le=MAX_SUBUNITS)]
    expiry_days: RetentionDays | None


class Flags(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)

    chat: StrictBool = True
    live: StrictBool = True
    images: StrictBool = True
    history: StrictBool = True
    tracing: StrictBool = True

    def allows(self, capability: Capability) -> bool:
        return {
            Capability.CHAT: self.chat,
            Capability.LIVE: self.live,
            Capability.IMAGE: self.images,
        }[capability]


class Policy(BaseModel):
    version: Annotated[StrictInt, Field(ge=0)]
    settings: Settings
    flags: Flags
    starter: StarterSettings


class PolicyUnavailable(CreditError):
    def __init__(self) -> None:
        super().__init__("billing_policy_unavailable")


def policy_from_row(row: RuntimeConfig) -> Policy:
    try:
        return Policy(
            version=row.version,
            settings=Settings.model_validate(row.settings),
            flags=Flags.model_validate(row.flags),
            starter=StarterSettings(
                amount_microcredits=row.starter_microcredits, expiry_days=row.starter_expiry_days
            ),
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
