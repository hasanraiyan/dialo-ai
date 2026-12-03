from datetime import datetime
from typing import Annotated, Literal, Self
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, SecretStr, field_validator, model_validator

from app.auth.types import AccountStatus, Client, Role

_IDToken = Annotated[SecretStr, Field(min_length=1, max_length=8192)]
_RefreshToken = Annotated[SecretStr, Field(min_length=43, max_length=43)]


class ChallengeRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    client: Client


class ChallengeResponse(BaseModel):
    nonce: str
    expires_in: int


class GoogleLogin(ChallengeRequest):
    id_token: _IDToken
    device_label: str | None = Field(default=None, min_length=1, max_length=80)

    @field_validator("device_label")
    @classmethod
    def validate_device_label(cls, value: str | None) -> str | None:
        if value is not None and (not value.strip() or not value.isprintable()):
            raise ValueError("device label must be printable")
        return value


class RefreshRequest(ChallengeRequest):
    refresh_token: _RefreshToken | None = None

    @model_validator(mode="after")
    def verify_transport(self) -> Self:
        if (self.client is Client.ANDROID) != (self.refresh_token is not None):
            raise ValueError("refresh credential must use the configured client transport")
        return self


class DeleteAccountRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    id_token: _IDToken


class SessionTokens(BaseModel):
    token_type: Literal["Bearer"] = Field(default="Bearer")
    session_id: UUID
    access_token: str = Field(repr=False)
    expires_in: int
    refresh_token: str | None = Field(default=None, repr=False)


class Profile(BaseModel):
    model_config = ConfigDict(from_attributes=True)
    id: UUID
    role: Role
    status: AccountStatus
    email: str | None
    display_name: str | None
    picture_url: str | None


class SessionDetails(BaseModel):
    model_config = ConfigDict(from_attributes=True)
    id: UUID
    client: Client
    device_label: str | None
    created_at: datetime
    last_activity_at: datetime
    expires_at: datetime
    revoked_at: datetime | None
