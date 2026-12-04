from pathlib import Path

import pytest
from pydantic import SecretStr

from app.core.config import ConfigurationError, Settings, load_settings, parse_database_url

_URL = "postgresql://dialo_dev@127.0.0.1:55432/dialo_dev"
_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="


def test_local_configuration_can_use_dotenv(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    monkeypatch.chdir(tmp_path)
    (tmp_path / ".env").write_text(
        f"DIALO_DATABASE_URL={_URL}\nDIALO_DATABASE_TLS=disable\n"
        f"DIALO_PROVIDER_ENCRYPTION_KEY={_KEY}\nDIALO_ENVIRONMENT=production\n",
        encoding="utf-8",
    )
    monkeypatch.setenv("DIALO_DB_POOL_SIZE", "7")
    monkeypatch.setenv("PORT", "8089")

    config = load_settings()
    url = parse_database_url(config.database_url)

    assert config.environment == "local"
    assert config.db_pool_size == 7
    assert config.port == 8089
    assert config.database_tls == "disable"
    assert (url.drivername, url.host, url.port) == ("postgresql+asyncpg", "127.0.0.1", 55432)


@pytest.mark.parametrize("environment", ["test", "production"])
def test_nonlocal_settings_ignore_dotenv(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path, environment: str
) -> None:
    monkeypatch.chdir(tmp_path)
    (tmp_path / ".env").write_text(f"DIALO_DATABASE_URL={_URL}\n", encoding="utf-8")
    monkeypatch.setenv("DIALO_ENVIRONMENT", environment)

    with pytest.raises(ConfigurationError, match=r"DIALO_DATABASE_URL \(Field required\)"):
        load_settings()

    monkeypatch.setenv("DIALO_DATABASE_URL", _URL)
    monkeypatch.setenv("DIALO_PROVIDER_ENCRYPTION_KEY", _KEY)
    assert load_settings().environment == environment
    assert load_settings().database_tls == "verify-full"


@pytest.mark.parametrize(
    ("variable", "value"),
    [
        ("DIALO_DATABASE_URL", "invalid/invalid-canary"),
        ("DIALO_DATABASE_URL", "postgresql://user:invalid-canary@db.example/db?sslmode=require"),
        ("DIALO_DATABASE_URL", "postgresql://user:invalid-canary@db.example:99999/db"),
        ("DIALO_DATABASE_URL", "postgresql://user:invalid-canary@a.pooler.supabase.com:6543/db"),
        ("DIALO_DB_POOL_SIZE", "0"),
        ("DIALO_DB_POOL_OVERFLOW", "-1"),
        ("DIALO_DB_COMMAND_TIMEOUT", "NaN"),
        ("DIALO_READINESS_TIMEOUT", "-1"),
        ("DIALO_LOG_LEVEL", "invalid-canary"),
        ("DIALO_ENVIRONMENT", "invalid-canary"),
        ("DIALO_DB_TLS_CA_FILE", "missing-invalid-canary.pem"),
        ("PORT", "0"),
    ],
)
def test_invalid_settings_are_reported_without_values(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path, variable: str, value: str
) -> None:
    monkeypatch.chdir(tmp_path)
    monkeypatch.setenv("DIALO_DATABASE_URL", _URL)
    monkeypatch.setenv("DIALO_PROVIDER_ENCRYPTION_KEY", _KEY)
    monkeypatch.setenv(variable, value)

    with pytest.raises(ConfigurationError, match=variable) as exc:
        load_settings()
    assert "invalid-canary" not in str(exc.value)


def test_production_requires_encrypted_tls(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("DIALO_ENVIRONMENT", "production")
    monkeypatch.setenv("DIALO_DATABASE_URL", _URL)
    monkeypatch.setenv("DIALO_DATABASE_TLS", "disable")
    monkeypatch.setenv("DIALO_PROVIDER_ENCRYPTION_KEY", _KEY)

    with pytest.raises(ConfigurationError, match=r"DIALO_DATABASE_TLS .*production requires"):
        load_settings()


def test_production_accepts_require_tls(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("DIALO_ENVIRONMENT", "production")
    monkeypatch.setenv("DIALO_DATABASE_URL", _URL)
    monkeypatch.setenv("DIALO_DATABASE_TLS", "require")
    monkeypatch.setenv("DIALO_PROVIDER_ENCRYPTION_KEY", _KEY)
    assert load_settings().database_tls == "require"


def test_database_url_is_secret_and_accepts_supabase_session_shape(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    canary = "secret-canary"
    monkeypatch.setenv("DIALO_ENVIRONMENT", "production")
    monkeypatch.setenv(
        "DIALO_DATABASE_URL",
        f"postgresql://postgres.example:{canary}%40%25@aws-0-example.pooler.supabase.com:5432/postgres",
    )
    monkeypatch.setenv("DIALO_PROVIDER_ENCRYPTION_KEY", _KEY)
    config = load_settings()

    assert parse_database_url(config.database_url).password == canary + "@%"
    assert canary not in repr(config)
    assert canary not in config.model_dump_json()


@pytest.mark.parametrize(
    "encoded",
    ["invalid-provider-key", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "YWJj"],
)
def test_provider_encryption_key_must_be_strict_base64_for_32_bytes(encoded: str) -> None:
    with pytest.raises(ValueError) as error:
        Settings(
            environment="local",
            database_url=SecretStr(_URL),
            database_tls="disable",
            provider_encryption_key=SecretStr(encoded),
        )
    assert encoded not in str(error.value)


def test_provider_encryption_key_is_required_outside_test_environment() -> None:
    with pytest.raises(ValueError, match="DIALO_PROVIDER_ENCRYPTION_KEY is required"):
        Settings(
            environment="local",
            database_url=SecretStr(_URL),
            database_tls="disable",
        )


def test_provider_keyring_rejects_duplicate_or_invalid_key_versions() -> None:
    key = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    for versions in (f'{{"1":"{key}"}}', f'{{"0":"{key}"}}', "[]"):
        with pytest.raises(ValueError):
            Settings(
                environment="local",
                database_url=SecretStr(_URL),
                database_tls="disable",
                provider_encryption_key=SecretStr(key),
                provider_encryption_other_keys=SecretStr(versions),
            )
