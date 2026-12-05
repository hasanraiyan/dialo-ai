from datetime import datetime
from typing import Annotated
from uuid import UUID

from pydantic import (
    BaseModel,
    ConfigDict,
    Field,
    StrictBool,
    StrictInt,
    StringConstraints,
    model_validator,
)

from app.auth.types import AccountStatus, Role


class Reason(BaseModel):
    model_config = ConfigDict(extra="forbid")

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


class AdminPolicy(BaseModel):
    version: int
    settings: dict[str, object]
    flags: dict[str, bool]


class SettingsWrite(Reason):
    version: Annotated[StrictInt, Field(ge=0)]
    settings: dict[str, object]


class FlagsWrite(Reason):
    version: Annotated[StrictInt, Field(ge=0)]
    flags: dict[str, StrictBool]

    @model_validator(mode="after")
    def has_flags(self) -> "FlagsWrite":
        return self


class ClientConfig(BaseModel):
    version: int
    flags: dict[str, bool]
    user_requests_per_minute: int


class AuditView(BaseModel):
    id: UUID
    actor_id: UUID
    request_id: UUID
    created_at: datetime
    action: str
    target: str
    reason: str
    change: dict[str, object]


class Overview(BaseModel):
    users_by_status: dict[str, int]
    database_ready: bool
