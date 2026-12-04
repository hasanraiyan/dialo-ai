"""Loopback-only HTTPS test server with signed fixture Google proofs."""

import asyncio
import os
from uuid import UUID

import httpx
import uvicorn
from pydantic import BaseModel, Field
from sqlalchemy import update

from app.auth.google import GoogleVerifier
from app.auth.models import User
from app.auth.types import Client
from app.core.config import Settings
from app.db.session import Database
from app.main import create_app
from tests.auth_fixtures import GoogleAuthority, make_auth_settings
from tests.postgres_fixtures import alembic, isolated_url, seed_billing_policy

WEB = "https://app.dialo.localhost:3443"


class Proof(BaseModel):
    nonce: str
    subject: str = Field(pattern=r"^website-(owner|operator|other)-[a-f0-9-]{36}$")
    client: Client


async def seed(settings: Settings) -> None:
    database = Database(settings)
    try:
        async with database.sessions.begin() as db:
            await seed_billing_policy(db, starter=15_000_000)
    finally:
        await database.close()


def main() -> None:
    auth = make_auth_settings().model_copy(update={"browser_origins": (WEB,)})
    settings = Settings(
        environment="test",
        database_url=isolated_url(os.environ["DIALO_TEST_DATABASE_URL"]),
        database_tls="disable",
        auth=auth,
    )
    alembic(settings, "upgrade", "head")
    asyncio.run(seed(settings))
    google = GoogleAuthority()
    provider = httpx.AsyncClient(transport=httpx.MockTransport(google.fetch))
    rotated = False

    def fake_provider(request: httpx.Request) -> httpx.Response:
        if request.url.host != "providers.example.test":
            return httpx.Response(404)
        authorization = request.headers.get("Authorization")
        allowed_keys = {"Bearer e2e-provider-key", "Bearer e2e-provider-next-key"}
        if authorization not in allowed_keys:
            return httpx.Response(401)
        if request.url.path == "/v1/models":
            return httpx.Response(200, json={"data": [{"id": "demo-chat", "name": "Demo Chat"}]})
        if request.url.path != "/v1/chat/completions":
            return httpx.Response(404)
        if rotated and authorization != "Bearer e2e-provider-next-key":
            return httpx.Response(401)
        return httpx.Response(
            200,
            headers={"x-request-id": "fixture-provider-chat"},
            json={
                "choices": [
                    {"message": {"content": "Hello from the fixture."}, "finish_reason": "stop"}
                ],
                "usage": {"prompt_tokens": 8, "completion_tokens": 3},
            },
        )

    app = create_app(
        settings,
        identity_verifier=GoogleVerifier(auth, provider),
        provider_transport=httpx.MockTransport(fake_provider),
    )

    @app.post("/_test/provider-rotation")
    async def provider_rotation() -> dict[str, bool]:
        nonlocal rotated
        rotated = True
        return {"ok": True}

    @app.post("/_test/proof")
    async def proof(body: Proof) -> dict[str, str]:
        return {"credential": google.issue(body.nonce, body.subject, body.client)}

    @app.post("/_test/role/{account_id}")
    async def role(account_id: UUID) -> dict[str, bool]:
        async with app.state.database.sessions() as db:
            await db.execute(update(User).where(User.id == account_id).values(role="super_admin"))
            await db.commit()
        return {"ok": True}

    @app.get("/_test/openapi")
    async def openapi() -> dict:
        return app.openapi()

    uvicorn.run(
        app,
        host="127.0.0.1",
        port=3444,
        ssl_certfile=os.environ["DIALO_E2E_CERT"],
        ssl_keyfile=os.environ["DIALO_E2E_KEY"],
        access_log=False,
    )


if __name__ == "__main__":
    main()
