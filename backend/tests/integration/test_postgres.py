import pytest
from httpx import ASGITransport, AsyncClient
from sqlalchemy import text
from sqlalchemy.exc import DBAPIError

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
                == "0009_dynamic_providers"
            )
            assert await session.scalar(text("SELECT to_regclass('users')::text")) == "users"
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


@pytest.mark.asyncio
async def test_dynamic_provider_upgrade_preserves_old_catalogue(
    integration_settings: Settings,
) -> None:
    alembic(integration_settings, "downgrade", "0008_admin_control_plane")
    database = Database(integration_settings)
    price = new_uuid7()
    try:
        async with database.sessions.begin() as session:
            await session.execute(
                text("""
                INSERT INTO providers (id, adapter, display_name, secret_ref, enabled)
                VALUES ('legacy-migration', 'openai', 'Legacy', 'obsolete-reference', true)
            """)
            )
            await session.execute(
                text("""
                INSERT INTO models
                    (id, provider_id, upstream_id, display_name, capabilities, limits, enabled)
                VALUES ('legacy-model', 'legacy-migration', 'legacy-model', 'Legacy model',
                    '["chat"]'::json,
                    '{"max_input_tokens": 1024, "max_output_tokens": 64}'::json, true)
            """)
            )
            await session.execute(
                text("""
                    INSERT INTO model_pricing (id, model_id, version, rates)
                    VALUES (:price, 'legacy-model', 1, '{}'::json)
                """),
                {"price": price},
            )

        alembic(integration_settings, "upgrade", "head")
        async with database.sessions() as session:
            provider = await session.execute(
                text("""
                SELECT id, enabled, base_url FROM providers WHERE id = 'legacy-migration'
            """)
            )
            assert tuple(provider.one()) == ("legacy-migration", False, None)
            model = await session.execute(
                text("""
                SELECT provider_id, published, capabilities::jsonb ? 'chat_streaming'
                FROM models WHERE id = 'legacy-model'
            """)
            )
            assert tuple(model.one()) == ("legacy-migration", True, True)
            assert (
                await session.scalar(
                    text("SELECT id FROM model_pricing WHERE model_id = 'legacy-model'")
                )
                == price
            )
            assert await session.scalar(text("SELECT count(*) FROM provider_credentials")) == 0

        alembic(integration_settings, "downgrade", "0008_admin_control_plane")
        async with database.sessions() as session:
            result = await session.execute(
                text("""
                SELECT enabled, secret_ref FROM providers WHERE id = 'legacy-migration'
            """)
            )
            assert tuple(result.one()) == (False, "unconfigured")
            assert (
                await session.scalar(
                    text("SELECT id FROM model_pricing WHERE model_id = 'legacy-model'")
                )
                == price
            )
    finally:
        await database.close()
        alembic(integration_settings, "upgrade", "head")
