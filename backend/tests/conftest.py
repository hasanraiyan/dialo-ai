from collections.abc import AsyncIterator
from os import environ

import pytest
import pytest_asyncio
from fastapi import FastAPI
from httpx import ASGITransport, AsyncClient
from pydantic import SecretStr

from app.core.config import Settings
from app.main import create_app

pytest_plugins = ["tests.auth_fixtures"]


@pytest.fixture(autouse=True)
def isolate_settings(monkeypatch: pytest.MonkeyPatch) -> None:
    selectors = {
        "DIALO_TEST_DATABASE_URL",
        "DIALO_REQUIRE_POSTGRES_TESTS",
        "DIALO_RUN_PROVIDER_SMOKE",
    }
    for key in tuple(environ):
        if key.upper() == "PORT" or (key.upper().startswith("DIALO_") and key not in selectors):
            monkeypatch.delenv(key, raising=False)


@pytest.fixture
def settings() -> Settings:
    return Settings(
        environment="test",
        database_url=SecretStr("postgresql+asyncpg://dialo_test@127.0.0.1:55433/dialo_test"),
        database_tls="disable",
        readiness_timeout=0.05,
    )


@pytest.fixture
def app(settings: Settings) -> FastAPI:
    return create_app(settings)


@pytest_asyncio.fixture
async def client(app: FastAPI) -> AsyncIterator[AsyncClient]:
    async with (
        app.router.lifespan_context(app),
        AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client,
    ):
        yield client
