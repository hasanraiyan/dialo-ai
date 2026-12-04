"""Loopback-only HTTPS test server with signed fixture Google proofs."""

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
from app.credits.config import CreditSettings
from app.main import create_app
from tests.auth_fixtures import GoogleAuthority, make_auth_settings
from tests.postgres_fixtures import alembic, isolated_url

WEB = "https://app.dialo.localhost:3443"


class Proof(BaseModel):
    nonce: str
    subject: str = Field(pattern=r"^website-(owner|operator|other)-[a-f0-9-]{36}$")
    client: Client


def main() -> None:
    auth = make_auth_settings().model_copy(update={"browser_origins": (WEB,)})
    settings = Settings(
        environment="test",
        database_url=isolated_url(os.environ["DIALO_TEST_DATABASE_URL"]),
        database_tls="disable",
        auth=auth,
        credits=CreditSettings(starter_microcredits=15_000_000),
    )
    alembic(settings, "upgrade", "head")
    google = GoogleAuthority()
    provider = httpx.AsyncClient(transport=httpx.MockTransport(google.fetch))
    app = create_app(settings, identity_verifier=GoogleVerifier(auth, provider))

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
