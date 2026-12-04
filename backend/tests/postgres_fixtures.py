import os
import subprocess
import sys
from pathlib import Path

from pydantic import SecretStr

from app.core.config import Settings, parse_database_url

_BACKEND = Path(__file__).resolve().parents[1]


def isolated_url(value: str) -> SecretStr:
    secret = SecretStr(value)
    url = parse_database_url(secret)
    if (url.host, url.username, url.database) != (
        "127.0.0.1",
        "dialo_test",
        "dialo_test",
    ) or not url.port:
        raise ValueError(
            "Integration tests require loopback, a port and the dialo_test role and DB."
        )
    return secret


def alembic(settings: Settings, *arguments: str) -> str:
    url = isolated_url(settings.database_url.get_secret_value())
    process_env = {
        key: value for key, value in os.environ.items() if not key.upper().startswith("DIALO_")
    } | {
        "DIALO_ENVIRONMENT": "test",
        "DIALO_DATABASE_URL": url.get_secret_value(),
        "DIALO_DATABASE_TLS": "disable",
    }
    result = subprocess.run(  # noqa: S603 - fixed interpreter and migration commands
        [sys.executable, "-m", "alembic", *arguments],
        cwd=_BACKEND,
        env=process_env,
        capture_output=True,
        text=True,
        timeout=25,
        check=False,
    )
    assert result.returncode == 0, result.stderr or result.stdout
    return result.stdout
