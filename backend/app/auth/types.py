from dataclasses import dataclass
from enum import StrEnum
from uuid import UUID


class Client(StrEnum):
    ANDROID = "android"
    WEB = "web"


class Role(StrEnum):
    USER = "user"
    ADMIN = "admin"
    SUPER_ADMIN = "super_admin"


class AccountStatus(StrEnum):
    ACTIVE = "active"
    SUSPENDED = "suspended"
    DELETED = "deleted"


class Purpose(StrEnum):
    SIGN_IN = "sign_in"
    DELETE_ACCOUNT = "delete_account"


class InvalidCredential(Exception):
    """Credential, challenge or session cannot be used."""


class IdentityUnavailable(Exception):
    """A current set of trusted identity signing keys could not be obtained."""


@dataclass(frozen=True)
class AccessIdentity:
    user_id: UUID
    session_id: UUID


@dataclass(frozen=True)
class GoogleIdentity:
    issuer: str
    subject: str
    nonce: str
    email: str | None
    display_name: str | None
    picture_url: str | None
