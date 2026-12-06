import asyncio

from alembic import context
from alembic.util import CommandError
from asyncpg import PostgresError
from sqlalchemy.engine import Connection
from sqlalchemy.exc import SQLAlchemyError

from app.auth import models as auth_models  # noqa: F401
from app.control import models as control_models  # noqa: F401
from app.core.config import ConfigurationError, load_settings
from app.db.base import Base
from app.db.session import create_engine
from app.developer import models as developer_models  # noqa: F401
from app.gateway import models as gateway_models  # noqa: F401
from app.mcp_oauth import models as mcp_oauth_models  # noqa: F401
from app.webhooks import models as webhook_models  # noqa: F401


def migrate(connection: Connection) -> None:
    context.configure(
        connection=connection,
        target_metadata=Base.metadata,
        include_schemas=True,
        include_name=lambda name, type_, parent_names: (
            type_ != "schema" or name in {None, "public", "dialo_private"}
        ),
    )
    with context.begin_transaction():
        context.run_migrations()


async def migrate_online() -> None:
    settings = load_settings()
    engine = create_engine(settings, migrations=True)
    try:
        async with engine.connect() as connection:
            await connection.run_sync(migrate)
    finally:
        await engine.dispose()


if context.is_offline_mode():
    context.configure(dialect_name="postgresql", target_metadata=Base.metadata, literal_binds=True)
    with context.begin_transaction():
        context.run_migrations()
else:
    try:
        asyncio.run(migrate_online())
    except ConfigurationError as exc:
        raise CommandError(str(exc)) from None
    except (SQLAlchemyError, PostgresError, OSError, TimeoutError):
        raise CommandError(
            "PostgreSQL migration failed. Check database and revision state."
        ) from None
