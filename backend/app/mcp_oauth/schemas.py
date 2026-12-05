from datetime import datetime
from typing import Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field

ALL_MCP_SCOPES: tuple[str, ...] = (
    "devices:read",
    "calls:write",
    "calls:read",
    "calls:schedule",
    "transcripts:read",
    "offline_access",
)


class DynamicClientRegisterRequest(BaseModel):
    model_config = ConfigDict(extra="ignore")

    client_name: str = Field(min_length=1, max_length=200)
    redirect_uris: list[str] = Field(min_length=1, max_length=16)
    scope: str = Field(default="devices:read calls:read calls:write")
    token_endpoint_auth_method: str = Field(default="none")


class DynamicClientRegisterResponse(BaseModel):
    client_id: str
    client_name: str
    redirect_uris: list[str]
    scope: str
    token_endpoint_auth_method: str
    client_id_issued_at: int


class ConsentRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    client_id: str = Field(min_length=1, max_length=256)
    redirect_uri: str = Field(min_length=1, max_length=2048)
    code_challenge: str = Field(min_length=43, max_length=256)
    code_challenge_method: Literal["S256"] = "S256"
    scopes: list[str] = Field(min_length=1, max_length=16)
    state: str | None = Field(default=None, max_length=512)
    resource: str | None = Field(default=None, max_length=2048)
    require_call_approval: bool = True
    approved: bool = True


class ConsentResponse(BaseModel):
    redirect_to: str
    code: str | None = None
    state: str | None = None


class TokenResponse(BaseModel):
    access_token: str
    token_type: Literal["Bearer"] = "Bearer"  # noqa: S105
    expires_in: int
    refresh_token: str | None = None
    scope: str


class OAuthGrantOut(BaseModel):
    grant_id: UUID
    client_id: str
    scopes: list[str]
    require_call_approval: bool
    created_at: datetime
