import ssl
from pathlib import Path
from unittest.mock import AsyncMock, patch

import pytest
from fastapi import FastAPI
from sqlalchemy.ext.asyncio import AsyncEngine
from starlette.requests import Request

from app.core.config import ConfigurationError, Settings
from app.db.session import create_engine, get_session


def test_database_engine_sets_secure_tls_and_connection_limits(settings: Settings) -> None:
    config = settings.model_copy(update={"database_tls": "verify-full"})
    with patch("app.db.session.create_async_engine") as create_async_engine:
        create_engine(config)

    options = create_async_engine.call_args.kwargs
    assert options["pool_size"] == settings.db_pool_size
    assert options["max_overflow"] == settings.db_pool_overflow
    assert options["pool_timeout"] == settings.db_pool_timeout
    assert options["pool_pre_ping"]
    assert options["hide_parameters"]
    connect_args = options["connect_args"]
    assert connect_args["timeout"] == settings.db_connect_timeout
    assert connect_args["command_timeout"] == settings.db_command_timeout
    assert connect_args["server_settings"] == {"statement_timeout": "15000", "lock_timeout": "5000"}
    context = connect_args["ssl"]
    assert isinstance(context, ssl.SSLContext)
    assert context.verify_mode == ssl.CERT_REQUIRED
    assert context.check_hostname


def test_unreadable_ca_fails_safely(settings: Settings, tmp_path: Path) -> None:
    certificate = tmp_path / "invalid-ca.pem"
    certificate.write_text("invalid certificate contents", encoding="utf-8")
    config = settings.model_copy(
        update={"database_tls": "verify-full", "db_tls_ca_file": certificate}
    )
    with pytest.raises(ConfigurationError, match="DIALO_DB_TLS_CA_FILE"):
        create_engine(config)


@pytest.mark.asyncio
async def test_lifespan_starts_without_connection_and_disposes_pools(
    app: FastAPI, monkeypatch: pytest.MonkeyPatch
) -> None:
    connect = AsyncMock(side_effect=AssertionError("startup must not connect"))
    monkeypatch.setattr("asyncpg.connect", connect)
    dispose = AsyncMock(side_effect=AsyncEngine.dispose)

    async def dispose_engine(engine: AsyncEngine) -> None:
        await dispose(engine)

    monkeypatch.setattr(AsyncEngine, "dispose", dispose_engine)
    async with app.router.lifespan_context(app):
        engine = app.state.database.engine
        trace_engine = app.state.trace_sessions.kw["bind"]
        assert trace_engine is not engine
        connect.assert_not_called()
    assert dispose.await_count == 2
    dispose.assert_any_await(engine)
    dispose.assert_any_await(trace_engine)


@pytest.mark.asyncio
async def test_database_dependency_closes_session_when_consumer_unwinds(app: FastAPI) -> None:
    async with app.router.lifespan_context(app):
        dependency = get_session(Request({"type": "http", "app": app}))
        session = await anext(dependency)
        assert session.bind is app.state.database.engine
        with patch.object(session, "close", wraps=session.close) as close:
            await dependency.aclose()
            close.assert_awaited_once()
