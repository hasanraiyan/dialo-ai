from os import environ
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
from app.catalogue.secrets import ProviderSettings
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
    database_tls: Literal["verify-full", "disable"] = "verify-full"
    db_tls_ca_file: FilePath | None = None
    db_connect_timeout: float = Field(default=5, gt=0, le=60)
    db_command_timeout: float = Field(default=15, ge=0.001, le=300)
    db_lock_timeout: float = Field(default=5, ge=0.001, le=60)
    db_pool_size: int = Field(default=3, ge=1, le=50)
    db_pool_overflow: int = Field(default=0, ge=0, le=50)
    db_pool_timeout: float = Field(default=3, gt=0, le=60)
    live_timeout_seconds: int = Field(default=240, ge=1, le=480)
    live_idle_timeout_seconds: int = Field(default=45, ge=1, le=120)
    image_timeout_seconds: int = Field(default=120, ge=1, le=180)
    chat_timeout_seconds: int = Field(default=90, ge=1, le=180)
    readiness_timeout: float = Field(default=2, gt=0, le=30)
    history_retention_days: int = Field(default=30, ge=1, le=3650)
    trace_sample_rate: float = Field(default=1, ge=0, le=1)
    trace_retention_days: int = Field(default=30, ge=1, le=3650)
    retention_cleanup_interval_seconds: int = Field(default=3600, ge=60, le=86_400)
    host: Literal["127.0.0.1", "0.0.0.0"] = "127.0.0.1"  # noqa: S104 - container bind option
    port: int = Field(default=8080, ge=1, le=65535, validation_alias="PORT")
    auth: AuthSettings | None = None
    credits: CreditSettings = Field(default_factory=CreditSettings)
    providers: ProviderSettings = Field(default_factory=ProviderSettings)
    openai_api_key: SecretStr | None = Field(default=None, validation_alias="OPENAI_API_KEY")
    gemini_api_key: SecretStr | None = Field(default=None, validation_alias="GEMINI_API_KEY")
    openai_base_url: Literal["https://api.openai.com/v1"] | None = Field(
        default=None, validation_alias="OPENAI_BASE_URL"
    )
    gemini_base_url: Literal["https://generativelanguage.googleapis.com/v1beta"] | None = Field(
        default=None, validation_alias="GEMINI_BASE_URL"
    )

    def provider_settings(self) -> ProviderSettings:
        overrides = {
            name: value
            for name in ("openai_api_key", "gemini_api_key", "openai_base_url", "gemini_base_url")
            if (value := getattr(self, name)) is not None
        }
        return self.providers.model_copy(update=overrides)

    @field_validator("database_url")
    @classmethod
    def validate_database_url(cls, value: SecretStr) -> SecretStr:
        parse_database_url(value)
        return value

    @field_validator("database_tls")
    @classmethod
    def require_verified_production_tls(cls, value: str, info: ValidationInfo) -> str:
        if info.data and info.data.get("environment") == "production" and value != "verify-full":
            raise ValueError("production requires verify-full TLS")
        return value

    @model_validator(mode="after")
    def validate_ca_policy(self) -> Self:
        if self.environment == "production":
            providers = self.provider_settings()
            if providers.openai_api_key is not None or providers.gemini_api_key is not None:
                raise ValueError("production provider keys require Secret Manager mounts")
        if self.db_tls_ca_file and self.database_tls == "disable":
            raise ValueError("a database CA file requires verify-full TLS")
        return self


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
            variable = (
                field
                if field.startswith(("OPENAI_", "GEMINI_")) or field == "PORT"
                else f"DIALO_{field}"
            )
            issues.append(f"{variable} ({error['msg']})")
        raise ConfigurationError("Invalid configuration: " + ", ".join(issues)) from None
    except (OSError, ValueError):
        raise ConfigurationError("Unable to read local .env configuration.") from None
