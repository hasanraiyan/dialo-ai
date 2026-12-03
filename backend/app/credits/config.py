from decimal import Decimal
from typing import Annotated

from pydantic import BaseModel, ConfigDict, Field

from app.catalogue.schemas import PublicID

Cap = Annotated[Decimal, Field(ge=0, max_digits=20, decimal_places=10)]

SUBUNITS = 1_000_000
MAX_SUBUNITS = 9_000_000_000_000_000_000
MAX_UNITS = 1_000_000_000_000


class CreditSettings(BaseModel):
    model_config = ConfigDict(extra="forbid", hide_input_in_errors=True)

    starter_microcredits: int = Field(default=0, ge=0, le=MAX_SUBUNITS)
    starter_expiry_days: int | None = Field(default=None, ge=1, le=3650)
    user_requests_per_minute: int = Field(default=60, ge=1, le=1_000_000)
    model_requests_per_minute: int = Field(default=600, ge=1, le=1_000_000)
    capability_requests_per_minute: int = Field(default=300, ge=1, le=1_000_000)
    recovery_interval: int = Field(default=30, ge=10, le=300)
    reconciliation_grace_seconds: int = Field(default=300, ge=60, le=3600)
    global_cap_usd: Cap = Decimal(0)
    provider_caps_usd: dict[PublicID, Cap] = Field(default_factory=dict)
