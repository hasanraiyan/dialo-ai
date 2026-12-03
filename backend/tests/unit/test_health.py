import asyncio
from contextlib import asynccontextmanager
from unittest.mock import AsyncMock, Mock

import pytest
from asyncpg import InvalidPasswordError
from httpx import AsyncClient, Response
from sqlalchemy.exc import TimeoutError as PoolTimeout
from sqlalchemy.ext.asyncio import AsyncEngine

pytestmark = pytest.mark.asyncio


async def test_liveness_does_not_use_database(
    client: AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    connect = Mock(side_effect=AssertionError("liveness must never connect"))
    monkeypatch.setattr(AsyncEngine, "connect", connect)

    response = await client.get("/healthz")
    assert response.status_code == 200
    assert response.json() == {"status": "ok"}
    connect.assert_not_called()


async def test_readiness_executes_probe(
    client: AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    connection = Mock(execute=AsyncMock())

    @asynccontextmanager
    async def connect(_engine: AsyncEngine):
        yield connection

    monkeypatch.setattr(AsyncEngine, "connect", connect)
    response = await client.get("/readyz")

    assert response.status_code == 200
    assert response.json() == {"status": "ready"}
    connection.execute.assert_awaited_once()
    assert str(connection.execute.call_args.args[0]) == "SELECT 1"


def assert_unavailable(response: Response) -> None:
    assert response.status_code == 503
    assert response.json() == {
        "error": {
            "code": "database_unavailable",
            "message": "The service is not ready.",
            "request_id": response.headers["x-request-id"],
        }
    }


async def test_readiness_handles_database_and_pool_errors(
    client: AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    for error in [OSError, InvalidPasswordError, PoolTimeout]:
        connect = Mock(side_effect=error("sensitive-database-details"))
        monkeypatch.setattr(AsyncEngine, "connect", connect)
        assert_unavailable(await client.get("/readyz"))


async def test_readiness_cancels_slow_database_query(
    client: AsyncClient, monkeypatch: pytest.MonkeyPatch
) -> None:
    cancelled = False

    async def slow_query(_statement) -> None:
        nonlocal cancelled
        try:
            await asyncio.sleep(5)
        except asyncio.CancelledError:
            cancelled = True
            raise

    @asynccontextmanager
    async def connect(_engine: AsyncEngine):
        yield Mock(execute=slow_query)

    monkeypatch.setattr(AsyncEngine, "connect", connect)
    assert_unavailable(await client.get("/readyz"))
    assert cancelled
