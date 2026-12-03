from base64 import b64decode
from typing import Annotated
from urllib.parse import urlsplit

from cryptography.exceptions import UnsupportedAlgorithm
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import load_pem_private_key
from pydantic import BaseModel, ConfigDict, Field, SecretStr, StringConstraints, field_validator

ClientId = Annotated[str, StringConstraints(pattern=r"^[\w-]+\.apps\.googleusercontent\.com$")]


def private_key(value: SecretStr) -> Ed25519PrivateKey:
    try:
        key = load_pem_private_key(value.get_secret_value().encode(), password=None)
    except (ValueError, TypeError, UnsupportedAlgorithm):
        raise ValueError("an unencrypted Ed25519 PKCS#8 PEM key is required") from None
    if not isinstance(key, Ed25519PrivateKey):
        raise ValueError("an Ed25519 signing key is required")
    return key


def identity_key(value: SecretStr) -> bytes:
    try:
        key = b64decode(value.get_secret_value(), altchars=b"-_", validate=True)
    except ValueError:
        raise ValueError("a base64-encoded 32-byte identity key is required") from None
    if len(key) != 32:
        raise ValueError("a base64-encoded 32-byte identity key is required")
    return key


class AuthSettings(BaseModel):
    model_config = ConfigDict(extra="forbid", hide_input_in_errors=True)

    google_android_audiences: tuple[ClientId, ...] = Field(min_length=1, max_length=10)
    google_android_client_ids: tuple[ClientId, ...] = Field(min_length=1, max_length=10)
    google_web_client_ids: tuple[ClientId, ...] = Field(min_length=1, max_length=10)
    browser_origins: tuple[str, ...] = Field(min_length=1, max_length=10)
    jwt_issuer: str = Field(min_length=1, max_length=200)
    jwt_audience: str = Field(min_length=1, max_length=100)
    jwt_signing_key: SecretStr
    identity_key: SecretStr
    access_seconds: int = Field(default=300, ge=60, le=900)
    refresh_days: int = Field(default=30, ge=1, le=90)
    challenge_seconds: int = Field(default=300, ge=60, le=600)

    @field_validator("jwt_signing_key")
    @classmethod
    def validate_signing_key(cls, value: SecretStr) -> SecretStr:
        private_key(value)
        return value

    @field_validator("identity_key")
    @classmethod
    def validate_identity_key(cls, value: SecretStr) -> SecretStr:
        identity_key(value)
        return value

    @field_validator("browser_origins")
    @classmethod
    def validate_origins(cls, value: tuple[str, ...]) -> tuple[str, ...]:
        for origin in value:
            try:
                url = urlsplit(origin)
                if (
                    url.scheme != "https"
                    or not url.hostname
                    or url.username is not None
                    or url.password is not None
                    or origin != f"https://{url.netloc}"
                    or any(char.isspace() or char in "*\\" for char in url.netloc)
                ):
                    raise ValueError
                _ = url.port
            except ValueError:
                raise ValueError("browser origins must be exact HTTPS origins") from None
        return value
