from collections.abc import AsyncIterator, Iterator
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from uuid import UUID, uuid4

import httpx
import pytest
import pytest_asyncio

from app.auth.models import DeviceSession, User
from app.auth.settings import AuthSettings
from app.auth.tokens import Tokens
from app.auth.types import Client
from app.control.models import RuntimeConfig
from app.core.config import Settings
from app.db.session import Database
from app.main import create_app
from tests.postgres_fixtures import alembic

pytestmark = [pytest.mark.postgres, pytest.mark.asyncio]
ADMIN = "/api/v1/admin"
CONFIG = "/api/v1/config"


@dataclass(frozen=True)
class Account:
    id: UUID
    headers: dict[str, str]


@dataclass(frozen=True)
class Control:
    api: httpx.AsyncClient
    database: Database
    user: Account
    admin: Account
    super_admin: Account

    async def settings(self) -> dict:
        response = await self.api.get(f"{ADMIN}/settings", headers=self.super_admin.headers)
        assert response.status_code == 200, response.text
        return response.json()

    async def patch_settings(self, **changes: object) -> httpx.Response:
        current = await self.settings()
        return await self.api.patch(
            f"{ADMIN}/settings",
            headers=self.super_admin.headers,
            json={
                "version": current["version"],
                "reason": "update limits",
                "settings": current["settings"] | changes,
            },
        )


@pytest.fixture(scope="module")
def schema(integration_settings: Settings) -> Iterator[Settings]:
    alembic(integration_settings, "downgrade", "0013_drop_deprecated_modules")
    alembic(integration_settings, "upgrade", "head")
    yield integration_settings
    alembic(integration_settings, "downgrade", "0013_drop_deprecated_modules")
    alembic(integration_settings, "upgrade", "head")


@pytest_asyncio.fixture
async def control(schema: Settings, auth_settings: AuthSettings) -> AsyncIterator[Control]:
    settings = schema.model_copy(update={"auth": auth_settings})
    app = create_app(settings)
    tokens = Tokens(auth_settings)
    async with (
        app.router.lifespan_context(app),
        httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as client,
    ):
        database: Database = app.state.database
        async with database.sessions.begin() as db:
            row = await db.get(RuntimeConfig, 1)
            assert row is not None
            original = dict(row.settings)
        accounts = []
        for role in ("user", "admin", "super_admin"):
            now = datetime.now(UTC)
            async with database.sessions.begin() as db:
                user = User(
                    google_issuer="https://accounts.google.com",
                    google_subject_digest=uuid4().bytes,
                    role=role,
                    created_at=now,
                )
                db.add(user)
                await db.flush()
                session = DeviceSession(
                    user_id=user.id,
                    client=Client.ANDROID,
                    created_at=now,
                    last_activity_at=now,
                    expires_at=now + timedelta(days=7),
                )
                db.add(session)
                await db.flush()
                token = tokens.access(user.id, session.id)
                accounts.append(Account(user.id, {"Authorization": f"Bearer {token}"}))
        yield Control(client, database, *accounts)
        async with database.sessions.begin() as db:
            await db.merge(RuntimeConfig(id=1, version=0, flags={}, settings=original))


async def test_admin_access_and_suspension(control: Control) -> None:
    api, admin, user, super_admin = control.api, control.admin, control.user, control.super_admin
    assert (await api.get(f"{ADMIN}/overview")).status_code == 401
    assert (await api.get(f"{ADMIN}/overview", headers=user.headers)).status_code == 403
    overview = await api.get(f"{ADMIN}/overview", headers=admin.headers)
    assert overview.status_code == 200, overview.text
    assert overview.json()["database_ready"]
    assert (await api.get(f"{ADMIN}/settings", headers=admin.headers)).status_code == 403
    body = {"role": "super_admin", "reason": "test attempted escalation"}
    assert (
        await api.patch(f"{ADMIN}/users/{admin.id}/role", headers=admin.headers, json=body)
    ).status_code == 403
    promoted = await api.patch(
        f"{ADMIN}/users/{user.id}/role",
        headers=super_admin.headers,
        json={"role": "admin", "reason": "promote operator"},
    )
    assert promoted.status_code == 200 and promoted.json()["role"] == "admin"
    suspended = await api.patch(
        f"{ADMIN}/users/{user.id}/status",
        headers=super_admin.headers,
        json={"suspended": True, "reason": "abuse"},
    )
    assert suspended.status_code == 200 and suspended.json()["status"] == "suspended"


async def test_config_and_settings_versioning(control: Control) -> None:
    cfg = await control.api.get(CONFIG, headers=control.user.headers)
    assert cfg.status_code == 200
    updated = await control.patch_settings(user_requests_per_minute=120)
    assert updated.status_code == 200
    assert updated.json()["settings"]["user_requests_per_minute"] == 120
    audit = await control.api.get(f"{ADMIN}/audit", headers=control.admin.headers)
    assert audit.status_code == 200
    assert any(item["action"] == "settings.configure" for item in audit.json())
