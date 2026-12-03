import os
import subprocess
import sys
from pathlib import Path

import pytest
from httpx import ASGITransport, AsyncClient
from pydantic import SecretStr
from sqlalchemy import text
from sqlalchemy.exc import DBAPIError

from app.core.config import Settings, parse_database_url
from app.core.identifiers import new_uuid7
from app.db.session import Database
from app.main import create_app

pytestmark = pytest.mark.postgres
_BACKEND = Path(__file__).resolve().parents[2]


def _isolated_url(value: str) -> SecretStr:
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


@pytest.fixture
def integration_settings() -> Settings:
    url = os.environ.get("DIALO_TEST_DATABASE_URL")
    if not url:
        if os.environ.get("DIALO_REQUIRE_POSTGRES_TESTS") == "1":
            pytest.fail("DIALO_TEST_DATABASE_URL is required for PostgreSQL integration tests.")
        pytest.skip("DIALO_TEST_DATABASE_URL is unset (see backend README).")
    try:
        return Settings(
            environment="test",
            database_url=_isolated_url(url),
            database_tls="disable",
            db_connect_timeout=3,
            db_command_timeout=1,
            db_lock_timeout=0.5,
        )
    except ValueError as exc:
        pytest.fail(str(exc), pytrace=False)


@pytest.mark.asyncio
async def test_baseline_migration_is_repeatable_and_reversible(
    integration_settings: Settings,
) -> None:
    def alembic(*arguments: str) -> None:
        process_env = os.environ | {
            "DIALO_ENVIRONMENT": "test",
            "DIALO_DATABASE_URL": integration_settings.database_url.get_secret_value(),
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
        assert result.returncode == 0, result.stderr

    database = Database(integration_settings)
    try:
        async with database.sessions() as session:
            identity = await session.execute(text("SELECT current_database(), current_user"))
            assert tuple(identity.one()) == ("dialo_test", "dialo_test")

        alembic("upgrade", "head")
        alembic("upgrade", "head")
        async with database.sessions() as session:
            result = await session.execute(text("SELECT version_num FROM alembic_version"))
            assert result.scalars().all() == ["0001_baseline"]

        alembic("downgrade", "base")
        async with database.sessions() as session:
            result = await session.execute(text("SELECT version_num FROM alembic_version"))
            assert result.scalars().all() == []
        alembic("upgrade", "head")
    finally:
        await database.close()


@pytest.mark.asyncio
async def test_readiness_uses_the_real_database(integration_settings: Settings) -> None:
    app = create_app(integration_settings)
    async with (
        app.router.lifespan_context(app),
        AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client,
    ):
        assert (await client.get("/healthz")).json() == {"status": "ok"}
        assert (await client.get("/readyz")).json() == {"status": "ready"}


@pytest.mark.asyncio
async def test_postgres_uuid_round_trip_and_statement_timeout(
    integration_settings: Settings,
) -> None:
    value = new_uuid7()
    database = Database(integration_settings)
    try:
        async with database.sessions() as session:
            result = await session.scalar(text("SELECT CAST(:value AS uuid)"), {"value": value})
            assert result == value
            assert await session.scalar(text("SHOW lock_timeout")) == "500ms"
            assert await session.scalar(text("SHOW statement_timeout")) == "1s"
            with pytest.raises((TimeoutError, DBAPIError)):
                await session.execute(text("SELECT pg_sleep(5)"))

        async with database.sessions() as session:
            assert await session.scalar(text("SELECT 1")) == 1
    finally:
        await database.close()


@pytest.mark.parametrize(
    "url",
    [
        "postgresql://dialo_test@db.example:5432/dialo_test",
        "postgresql://dialo_dev@127.0.0.1:5432/dialo_test",
        "postgresql://dialo_test@127.0.0.1:5432/postgres",
        "postgresql://dialo_test@127.0.0.1/dialo_test",
    ],
)
def test_test_database_guard_rejects_nonisolated_targets(url: str) -> None:
    with pytest.raises(ValueError, match="Integration tests require"):
        _isolated_url(url)
