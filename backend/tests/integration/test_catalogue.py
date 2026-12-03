import asyncio
from collections.abc import AsyncGenerator
from decimal import Decimal
from pathlib import Path

import httpx
import pytest
from pydantic import SecretStr
from sqlalchemy import delete, select
from sqlalchemy.exc import DBAPIError

from app.auth.models import DeviceSession, User
from app.auth.service import Principal
from app.catalogue.adapters import ChatEvent, ChatRequest, Message
from app.catalogue.models import PricingVersion
from app.catalogue.schemas import (
    Capability,
    ModelConfig,
    Price,
    PricingInput,
    ProviderConfig,
    RequestLimits,
    UsageUnit,
)
from app.catalogue.secrets import Credentials, ProviderSettings
from app.catalogue.service import Catalogue, CatalogueAdmin, ModelUnavailable
from app.core.config import Settings
from app.main import create_app
from tests.postgres_fixtures import alembic

pytestmark = [pytest.mark.postgres, pytest.mark.asyncio]


class MockAdapter:
    capabilities = frozenset({Capability.CHAT})

    async def complete(self, model: str, key: SecretStr, request: ChatRequest) -> ChatEvent:
        assert model == "upstream-model"
        assert key.get_secret_value() == "mock-key"
        return ChatEvent(request.messages[0].text, "stop")

    async def stream(
        self, model: str, key: SecretStr, request: ChatRequest
    ) -> AsyncGenerator[ChatEvent, None]:
        yield await self.complete(model, key, request)


def pricing(value: str) -> PricingInput:
    rate = Price(
        credits_per_unit=Decimal(value),
        provider_cost_usd=Decimal("0.000001"),
        markup_multiplier=Decimal("1.5"),
    )
    return PricingInput(rates={UsageUnit.INPUT_TOKEN: rate, UsageUnit.OUTPUT_TOKEN: rate})


async def test_catalogue_versions_and_mock_extension(
    integration_settings: Settings, tmp_path: Path
) -> None:
    alembic(integration_settings, "downgrade", "base")
    alembic(integration_settings, "upgrade", "head")
    app = create_app(integration_settings)
    reference = "projects/dialo-cloud/secrets/mock/versions/1"
    actor = Principal(User(role="super_admin", status="active"), DeviceSession())
    app_client = httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test")
    async with app.router.lifespan_context(app), app_client as client:
        settings = ProviderSettings(secret_references={"mock": reference})
        (tmp_path / "mock").write_text("mock-key", encoding="ascii")
        credentials = Credentials(settings, local=False, mount_dir=tmp_path)
        catalogue = Catalogue({"mock": MockAdapter()}, credentials)
        app.state.catalogue = catalogue
        admin = CatalogueAdmin(catalogue)
        model = ModelConfig(
            upstream_id="upstream-model",
            display_name="Example",
            capabilities=frozenset({Capability.CHAT}),
            limits=RequestLimits(max_output_tokens=32),
        )
        provider = ProviderConfig(
            adapter="mock", display_name="Test provider", secret_ref=reference, enabled=True
        )
        sessions = app.state.database.sessions
        async with sessions.begin() as db:
            with pytest.raises(PermissionError):
                await admin.configure_provider(
                    db,
                    Principal(User(role="user", status="active"), DeviceSession()),
                    "test",
                    provider,
                )
            await admin.configure_provider(db, actor, "test", provider)
            await admin.configure_model(db, actor, "example", "test", model)
            await admin.publish_pricing(db, actor, "example", pricing("1.25"))

        assert (await client.get("/api/v1/models")).json() == []
        async with sessions.begin() as db:
            await admin.configure_model(
                db, actor, "example", "test", model.model_copy(update={"enabled": True})
            )
            with pytest.raises(ModelUnavailable):
                await catalogue.lookup(db, "example", Capability.IMAGE)

        async with sessions() as db:
            request = ChatRequest((Message("user", "example"),), 12)
            assert await catalogue.chat(db, "example", request) == ChatEvent("example", "stop")
            assert [event async for event in catalogue.stream_chat(db, "example", request)] == [
                ChatEvent("example", "stop"),
            ]

        async def publish(value: str) -> None:
            async with sessions.begin() as db:
                await admin.publish_pricing(db, actor, "example", pricing(value))

        await asyncio.gather(publish("2"), publish("3"))
        response = await client.get("/api/v1/models/example")
        assert response.status_code == 200
        assert reference not in response.text
        assert response.json()["capabilities"] == ["chat"]
        assert response.json()["pricing"]["version"] == 3
        assert response.json()["pricing"]["credits_per_unit"]["input_token"] in {"2", "3"}
        assert (await client.get("/api/v1/models")).json() == [response.json()]

        async with sessions() as db:
            history = (
                await db.scalars(select(PricingVersion).order_by(PricingVersion.version))
            ).all()
            assert [price.version for price in history] == [1, 2, 3]
            assert history[0].rates["input_token"]["credits_per_unit"] == "1.25"
            with pytest.raises(DBAPIError, match="immutable"):
                await db.execute(delete(PricingVersion))

        async with sessions.begin() as db:
            await admin.configure_provider(
                db, actor, "test", provider.model_copy(update={"enabled": False})
            )
        assert (await client.get("/api/v1/models/example")).status_code == 404
