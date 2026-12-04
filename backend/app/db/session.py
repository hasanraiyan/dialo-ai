import ssl
from collections.abc import AsyncIterator
from typing import cast

from fastapi import Request
from sqlalchemy.ext.asyncio import (
    AsyncEngine,
    AsyncSession,
    async_sessionmaker,
    create_async_engine,
)
from sqlalchemy.pool import NullPool

from app.core.config import ConfigurationError, Settings, parse_database_url


def create_engine(settings: Settings, *, migrations: bool = False) -> AsyncEngine:
    tls: ssl.SSLContext | bool = False
    if settings.database_tls == "verify-full":
        try:
            tls = ssl.create_default_context(cafile=settings.db_tls_ca_file)
        except (OSError, ValueError):
            raise ConfigurationError(
                "Unable to load database TLS trust from DIALO_DB_TLS_CA_FILE."
            ) from None

    elif settings.database_tls == "require":
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        tls.check_hostname = False
        tls.verify_mode = ssl.CERT_NONE

    pool_options = (
        {"poolclass": NullPool}
        if migrations
        else {
            "pool_size": settings.db_pool_size,
            "max_overflow": settings.db_pool_overflow,
            "pool_timeout": settings.db_pool_timeout,
            "pool_pre_ping": True,
        }
    )
    return create_async_engine(
        parse_database_url(settings.database_url),
        **pool_options,
        hide_parameters=True,
        connect_args={
            "ssl": tls,
            "timeout": settings.db_connect_timeout,
            "command_timeout": settings.db_command_timeout,
            "server_settings": {
                "statement_timeout": str(int(settings.db_command_timeout * 1000)),
                "lock_timeout": str(int(settings.db_lock_timeout * 1000)),
            },
        },
    )


class Database:
    def __init__(self, settings: Settings) -> None:
        self.engine = create_engine(settings)
        self.sessions = async_sessionmaker(self.engine, expire_on_commit=False)

    async def close(self) -> None:
        await self.engine.dispose()


def get_database(request: Request) -> Database:
    return cast(Database, request.app.state.database)


async def get_session(request: Request) -> AsyncIterator[AsyncSession]:
    async with get_database(request).sessions() as session:
        yield session
