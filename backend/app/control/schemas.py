from datetime import datetime
from decimal import Decimal
from re import fullmatch
from typing import Annotated
from uuid import UUID

from pydantic import (
    BaseModel,
    BeforeValidator,
    Field,
    StrictBool,
    StrictInt,
    StringConstraints,
    model_validator,
)

from app.api.credits import Microcredits
from app.auth.types import AccountStatus, Role
from app.catalogue.schemas import (
    Capability,
    Input,
    UsageUnit,
)
from app.control.policy import Flags, Policy, Settings, StarterSettings
from app.core.models import ProviderType, RoleId
from app.credits.config import MAX_SUBUNITS, MAX_UNITS


class Reason(Input):
    reason: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=500)]


class UserView(BaseModel):
    id: UUID
    email: str | None
    display_name: str | None
    role: Role
    status: AccountStatus
    created_at: datetime


class StatusChange(Reason):
    suspended: StrictBool


class RoleChange(Reason):
    role: Role


class RoleModelView(BaseModel):
    id: str
    role: RoleId
    provider_id: str
    display_name: str
    model_name: str
    provider_type: ProviderType
    capabilities: list[Capability]
    base_url: str | None
    configured: bool
    api_key_configured: bool
    env_base_url: str
    env_api_key: str


def parse_microcredit_string(value: object) -> object:
    if isinstance(value, str) and fullmatch(r"-?[0-9]{1,19}", value):
        return int(value)
    return value


ExactMicrocreditInput = Annotated[
    StrictInt,
    BeforeValidator(parse_microcredit_string, json_schema_input_type=int | str),
]


class Adjustment(Reason):
    amount_microcredits: Annotated[ExactMicrocreditInput, Field(ge=-MAX_SUBUNITS, le=MAX_SUBUNITS)]
    expires_at: datetime | None = None


class Reconciliation(Reason):
    usage: dict[UsageUnit, Annotated[StrictInt, Field(ge=0, le=MAX_UNITS)]] = Field(
        min_length=1, max_length=len(UsageUnit)
    )


class Settlement(BaseModel):
    charged_microcredits: Microcredits


class UsageView(BaseModel):
    id: UUID
    user_id: UUID | None
    provider_id: str
    model_id: str
    price_id: UUID
    capability: str
    state: str
    created_at: datetime
    actual_cost: Decimal | None
    usage: dict[str, int] | None
    charged: Microcredits | None
    overrun: Decimal | None
    unclassified_input: int
    unclassified_output: int


class LedgerView(BaseModel):
    id: UUID
    actor_id: UUID | None
    request_id: UUID | None
    kind: str
    amount: Microcredits
    created_at: datetime
    reason: str | None


class Starter(Input):
    amount_microcredits: Annotated[
        StrictInt,
        Field(ge=0, le=MAX_SUBUNITS),
        BeforeValidator(
            lambda value: (
                int(value) if isinstance(value, str) and fullmatch(r"[0-9]{1,19}", value) else value
            ),
            json_schema_input_type=int | str,
        ),
    ]
    expiry_days: Annotated[StrictInt, Field(ge=1, le=3650)] | None


class StarterView(StarterSettings):
    amount_microcredits_exact: str


class AdminPolicy(Policy):
    starter: StarterView


class SettingsWrite(Reason):
    version: Annotated[StrictInt, Field(ge=0)]
    settings: Settings | None = None
    starter: Starter | None = None

    @model_validator(mode="after")
    def has_update(self) -> "SettingsWrite":
        if self.settings is None and self.starter is None:
            raise ValueError("At least one settings section is required.")
        return self


class FlagsWrite(Reason):
    version: Annotated[StrictInt, Field(ge=0)]
    flags: Flags

    @model_validator(mode="after")
    def complete_flags(self) -> "FlagsWrite":
        if self.flags.model_fields_set != set(Flags.model_fields):
            raise ValueError("All flags are required for replacement.")
        return self


class ClientConfig(BaseModel):
    version: int
    flags: Flags
    live_session_seconds: int
    user_requests_per_minute: int
    history_retention_days: int
    trace_retention_days: int


class AuditView(BaseModel):
    id: UUID
    actor_id: UUID
    request_id: UUID
    created_at: datetime
    action: str
    target: str
    reason: str
    change: dict[str, object]


class SpendView(BaseModel):
    scope: str
    cap_usd: Decimal
    spent_usd: Decimal
    reserved_usd: Decimal


class Overview(BaseModel):
    users_by_status: dict[str, int]
    requests_by_state: dict[str, int]
    provider_cost_usd: Decimal
    available_microcredits: Microcredits
    reserved_microcredits: Microcredits
    credit_net_24h_microcredits: Microcredits
    database_ready: bool
