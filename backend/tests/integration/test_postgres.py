import pytest
from httpx import ASGITransport, AsyncClient
from sqlalchemy import text
from sqlalchemy.exc import DBAPIError

from app.control.policy import current_policy
from app.core.config import Settings
from app.core.identifiers import new_uuid7
from app.db.session import Database
from app.main import create_app
from tests.postgres_fixtures import alembic, isolated_url

pytestmark = pytest.mark.postgres


@pytest.mark.asyncio
async def test_baseline_migration_is_repeatable_and_reversible(
    integration_settings: Settings,
) -> None:
    database = Database(integration_settings)
    try:
        async with database.sessions() as session:
            identity = await session.execute(text("SELECT current_database(), current_user"))
            assert tuple(identity.one()) == ("dialo_test", "dialo_test")

        alembic(integration_settings, "upgrade", "head")
        alembic(integration_settings, "downgrade", "base")
        async with database.sessions() as session:
            result = await session.execute(text("SELECT version_num FROM alembic_version"))
            assert result.scalars().all() == []

        alembic(integration_settings, "upgrade", "0001_baseline")
        async with database.sessions() as session:
            result = await session.execute(text("SELECT version_num FROM alembic_version"))
            assert result.scalars().all() == ["0001_baseline"]
        alembic(integration_settings, "upgrade", "head")
        alembic(integration_settings, "upgrade", "head")
        async with database.sessions() as session:
            assert (
                await session.scalar(text("SELECT version_num FROM alembic_version"))
                == "0013_drop_deprecated_modules"
            )
            assert await session.scalar(text("SELECT to_regclass('users')::text")) == "users"
            assert await session.scalar(text("SELECT to_regclass('providers')::text")) is None
            assert await session.scalar(text("SELECT to_regclass('wallets')::text")) is None
            assert await session.scalar(text("SELECT to_regclass('conversations')::text")) is None
            policy = await current_policy(session)
            assert policy.version == 0
        alembic(integration_settings, "check")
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
        isolated_url(url)
