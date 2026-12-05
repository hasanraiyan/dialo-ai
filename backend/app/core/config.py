import base64
import binascii
import json
from os import environ
from re import fullmatch
from typing import Literal, Self, cast

from pydantic import (
    Field,
    FilePath,
    SecretStr,
    ValidationError,
    ValidationInfo,
    field_validator,
    model_validator,
)
from pydantic_settings import BaseSettings, SettingsConfigDict
from sqlalchemy.engine import URL, make_url
from sqlalchemy.exc import ArgumentError

from app.auth.settings import AuthSettings
from app.core.models import RoleId
from app.credits.config import CreditSettings

Environment = Literal["local", "test", "production"]


def parse_database_url(value: SecretStr) -> URL:
    try:
        url = make_url(value.get_secret_value())
    except (ArgumentError, ValueError):
        raise ValueError("must be a PostgreSQL URL with user, host and database") from None
    if (
        url.drivername not in {"postgresql", "postgresql+asyncpg"}
        or not (url.username and url.host and url.database)
        or url.query
        or (url.port is not None and not 1 <= url.port <= 65535)
    ):
        raise ValueError("must be a PostgreSQL URL with user, host, database and no query options")
    if (
        url.host.lower().rstrip(".").endswith((".supabase.com", ".supabase.co"))
        and url.port == 6543
    ):
        raise ValueError("use a Supabase direct or session connection on port 5432")
    return url.set(drivername="postgresql+asyncpg")


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_prefix="DIALO_",
        env_file_encoding="utf-8",
        env_nested_delimiter="__",
        extra="ignore",
        hide_input_in_errors=True,
        allow_inf_nan=False,
    )

    app_name: str = Field(default="Dialo Cloud", min_length=1, max_length=80)
    app_version: str = Field(default="0.1.0", min_length=1, max_length=32)
    environment: Environment = "local"
    log_level: Literal["DEBUG", "INFO", "WARNING", "ERROR", "CRITICAL"] = "INFO"
    database_url: SecretStr
    database_tls: Literal["verify-full", "require", "disable"] = "verify-full"
    db_tls_ca_file: FilePath | None = None
    db_connect_timeout: float = Field(default=5, gt=0, le=60)
    db_command_timeout: float = Field(default=15, ge=0.001, le=300)
    db_lock_timeout: float = Field(default=5, ge=0.001, le=60)
    db_pool_size: int = Field(default=3, ge=1, le=50)
    db_pool_overflow: int = Field(default=0, ge=0, le=50)
    db_pool_timeout: float = Field(default=3, gt=0, le=60)
    provider_encryption_key: SecretStr | None = Field(default=None)
    provider_encryption_key_version: int = Field(default=1, ge=1, le=2_147_483_647)
    provider_encryption_other_keys: SecretStr | None = None

    # 4 hardcoded model roles x 2 env vars (Base URL + API Key).
    # LLM uses DeepSeek via Superlinked Serverless (https://superlinked.com/serverless).
    voice_base_url: str | None = None
    voice_api_key: SecretStr | None = Field(default=None, repr=False)
    llm_base_url: str | None = None
    llm_api_key: SecretStr | None = Field(default=None, repr=False)
    image_gen_base_url: str | None = None
    image_gen_api_key: SecretStr | None = Field(default=None, repr=False)
    image_edit_base_url: str | None = None
    image_edit_api_key: SecretStr | None = Field(default=None, repr=False)

    @field_validator("voice_base_url", "llm_base_url", "image_gen_base_url", "image_edit_base_url")
    @classmethod
    def normalize_role_base_url(cls, value: str | None) -> str | None:
        if value is None:
            return None
        cleaned = value.strip().rstrip("/")
        return cleaned or None

    @field_validator("provider_encryption_key")
    @classmethod
    def validate_provider_encryption_key(
        cls, value: SecretStr | None, info: ValidationInfo
    ) -> SecretStr | None:
        if value is None:
            return None
        decode_provider_key(value.get_secret_value())
        return value

    def role_credentials(self, role: RoleId) -> tuple[str | None, SecretStr | None]:
        mapping: dict[RoleId, tuple[str | None, SecretStr | None]] = {
            "voice": (self.voice_base_url, self.voice_api_key),
            "llm": (self.llm_base_url, self.llm_api_key),
            "image_gen": (self.image_gen_base_url, self.image_gen_api_key),
            "image_edit": (self.image_edit_base_url, self.image_edit_api_key),
        }
        return mapping[role]

    live_idle_timeout_seconds: int = Field(default=45, ge=1, le=120)
    image_timeout_seconds: int = Field(default=120, ge=1, le=180)
    chat_timeout_seconds: int = Field(default=90, ge=1, le=180)
    readiness_timeout: float = Field(default=2, gt=0, le=30)
    trace_sample_rate: float = Field(default=1, ge=0, le=1)
    retention_cleanup_interval_seconds: int = Field(default=3600, ge=60, le=86_400)
    host: Literal["127.0.0.1", "0.0.0.0"] = "127.0.0.1"  # noqa: S104 - container bind option
    port: int = Field(default=8080, ge=1, le=65535, validation_alias="PORT")
    auth: AuthSettings | None = None
    credits: CreditSettings = Field(default_factory=CreditSettings)

    @field_validator("database_url")
    @classmethod
    def validate_database_url(cls, value: SecretStr) -> SecretStr:
        parse_database_url(value)
        return value

    @model_validator(mode="after")
    def validate_ca_policy(self) -> Self:
        if self.db_tls_ca_file and self.database_tls != "verify-full":
            raise ValueError("a database CA file requires verify-full TLS")
        return self

    @model_validator(mode="after")
    def validate_provider_encryption(self) -> Self:
        if self.provider_encryption_key is None:
            if self.provider_encryption_other_keys is not None:
                raise ValueError("additional provider keys require an active key.")
            return self

        if self.provider_encryption_other_keys is None:
            return self

        try:
            values = json.loads(self.provider_encryption_other_keys.get_secret_value())
        except (json.JSONDecodeError, TypeError):
            raise ValueError("additional provider keys must be a JSON object.") from None
        if not isinstance(values, dict):
            raise ValueError("additional provider keys must be a JSON object.")

        versions: set[int] = set()
        for version, encoded in values.items():
            if (
                not isinstance(version, str)
                or fullmatch(r"[1-9][0-9]{0,9}", version) is None
                or not isinstance(encoded, str)
            ):
                raise ValueError("additional provider key versions are invalid.")
            key_version = int(version)
            if (
                key_version > 2_147_483_647
                or key_version == self.provider_encryption_key_version
                or key_version in versions
            ):
                raise ValueError("additional provider key versions are invalid.")
            decode_provider_key(encoded)
            versions.add(key_version)
        return self

    def provider_encryption_keyring(self) -> tuple[int, dict[int, bytes]]:
        if self.provider_encryption_key is None:
            raise ConfigurationError("Provider credential encryption is not configured.")
        keys = {
            self.provider_encryption_key_version: decode_provider_key(
                self.provider_encryption_key.get_secret_value()
            )
        }
        if self.provider_encryption_other_keys is not None:
            values = json.loads(self.provider_encryption_other_keys.get_secret_value())
            keys.update(
                {int(version): decode_provider_key(encoded) for version, encoded in values.items()}
            )
        return self.provider_encryption_key_version, keys


def decode_provider_key(value: str) -> bytes:
    try:
        decoded = base64.b64decode(value, validate=True)
    except (binascii.Error, ValueError):
        raise ValueError("provider encryption keys must be strict base64 for 32 bytes.") from None
    if len(decoded) != 32 or base64.b64encode(decoded).decode("ascii") != value:
        raise ValueError("provider encryption keys must be strict base64 for 32 bytes.")
    return decoded


class ConfigurationError(RuntimeError):
    """Invalid startup configuration safe for CLI output."""


def load_settings() -> Settings:
    environment = next(
        (value for key, value in environ.items() if key.lower() == "dialo_environment"), "local"
    )
    if environment not in {"local", "test", "production"}:
        raise ConfigurationError("DIALO_ENVIRONMENT must be local, test or production.")
    try:
        return Settings(
            environment=cast(Environment, environment),
            _env_file=".env" if environment == "local" else None,
        )
    except ValidationError as exc:
        issues = []
        for error in exc.errors(include_input=False, include_context=False, include_url=False):
            field = "__".join(str(part).upper() for part in error["loc"]) or "DATABASE_TLS"
            variable = field if field == "PORT" else f"DIALO_{field}"
            issues.append(f"{variable} ({error['msg']})")
        raise ConfigurationError("Invalid configuration: " + ", ".join(issues)) from None
    except (OSError, ValueError):
        raise ConfigurationError("Unable to read local .env configuration.") from None
