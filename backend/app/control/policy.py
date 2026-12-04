from typing import Annotated

from pydantic import BaseModel, ConfigDict, Field, StrictBool, StrictInt
from sqlalchemy.ext.asyncio import AsyncSession

from app.catalogue.schemas import Capability, PublicID
from app.control.models import RuntimeConfig
from app.credits.config import Cap, CreditSettings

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

    def credit_settings(self, defaults: CreditSettings) -> CreditSettings:
        return CreditSettings.model_validate(
            defaults.model_dump() | self.model_dump(include=set(CreditSettings.model_fields))
        )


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
    version: int = 0
    settings: Settings
    flags: Flags = Flags()


async def current_policy(
    db: AsyncSession,
    defaults: Settings,
    *,
    lock: bool = False,
) -> Policy:
    row = await db.get(
        RuntimeConfig,
        1,
        populate_existing=True,
        with_for_update={"read": True} if lock else None,
    )
    if row is None:
        return Policy(settings=defaults)
    return Policy(
        version=row.version,
        settings=Settings.model_validate(defaults.model_dump() | row.settings),
        flags=Flags.model_validate(row.flags),
    )
