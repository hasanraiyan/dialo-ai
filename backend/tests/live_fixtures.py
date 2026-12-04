import asyncio
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from secrets import token_bytes
from uuid import UUID

from pydantic import SecretStr
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.models import DeviceSession, User
from app.auth.service import Principal
from app.auth.settings import AuthSettings
from app.auth.tokens import Tokens
from app.auth.types import AccessIdentity, Client
from app.catalogue.models import Provider as ProviderRow
from app.catalogue.models import ProviderCredential
from app.catalogue.schemas import (
    Capability,
    ModelConfig,
    Price,
    PricingInput,
    ProviderConfig,
    RequestLimits,
)
from app.catalogue.secrets import CredentialUnavailable
from app.catalogue.service import Catalogue, CatalogueAdmin
from app.control.models import RuntimeConfig
from app.core.identifiers import new_uuid7
from app.credits.service import Credits
from app.credits.wallet import CreditAccountHooks
from app.live.protocol import LIVE_UNITS, LiveError, decode

MODEL = "voice-beta"
SETUP = {
    "setup": {
        "model": "models/voice-beta",
        "generationConfig": {
            "responseModalities": ["AUDIO"],
            "speechConfig": {
                "voiceConfig": {"prebuiltVoiceConfig": {"voiceName": "Kore"}},
            },
        },
        "systemInstruction": {"parts": [{"text": "Speak clearly."}]},
        "inputAudioTranscription": {},
        "outputAudioTranscription": {},
        "tools": [{"functionDeclarations": [{"name": "local_lookup"}]}],
    }
}
PCM = {"realtimeInput": {"audio": {"mimeType": "audio/pcm;rate=16000", "data": "AQIDBA=="}}}
AUDIO = {
    "serverContent": {
        "modelTurn": {
            "parts": [{"inlineData": {"data": "AQIDBA==", "mimeType": "audio/pcm;rate=24000"}}]
        },
        "outputTranscription": {"text": "Hello."},
    }
}
COMPLETE = {
    "serverContent": {"turnComplete": True},
    "usageMetadata": {
        "promptTokenCount": 30,
        "promptTokensDetails": [
            {"modality": "TEXT", "tokenCount": 10},
            {"modality": "AUDIO", "tokenCount": 20},
        ],
        "responseTokenCount": 7,
        "responseTokensDetails": [
            {"modality": "AUDIO", "tokenCount": 6},
            {"modality": "TEXT", "tokenCount": 1},
        ],
        "thoughtsTokenCount": 2,
    },
}


class Provider:
    def __init__(self) -> None:
        self.inbound: asyncio.Queue[str | bytes | LiveError] = asyncio.Queue()
        self.outbound: asyncio.Queue[dict[str, object]] = asyncio.Queue()
        self.closed = asyncio.Event()

    async def send(self, message: str) -> None:
        await self.outbound.put(decode(message, 262_144, "seeding_error"))

    async def recv(self) -> str | bytes:
        frame = await self.inbound.get()
        if isinstance(frame, LiveError):
            raise frame
        return frame


class ProviderFactory:
    def __init__(self) -> None:
        self.created: asyncio.Queue[Provider] = asyncio.Queue()
        self.opened = 0

    @asynccontextmanager
    async def __call__(self, url: str, key: SecretStr) -> AsyncIterator[Provider]:
        assert url == "wss://gemini.example.test/ws/gemini-live"
        assert key.get_secret_value() == "live-mock-key"
        provider = Provider()
        self.opened += 1
        await self.created.put(provider)
        try:
            yield provider
        finally:
            provider.closed.set()


async def seed_model(credits: Credits, upstream_model: str = "gemini-live-example") -> None:
    model = ModelConfig(
        upstream_id=upstream_model,
        display_name="Test Voice",
        capabilities=frozenset({Capability.LIVE}),
        limits=RequestLimits(max_input_tokens=256, max_output_tokens=64),
    )
    price = Price(
        credits_per_unit=Decimal("0.000001"),
        provider_cost_usd=Decimal("0.000001"),
        markup_multiplier=Decimal(1),
    )
    actor = Principal(User(role="super_admin", status="active"), DeviceSession())
    admin = CatalogueAdmin(credits.catalogue)
    async with credits.sessions.begin() as db:
        await seed_provider(
            db,
            credits.catalogue,
            actor,
            "gemini",
            "gemini",
            "live-mock-key",
            "https://gemini.example.test/v1beta",
            "wss://gemini.example.test/ws/gemini-live",
        )
        await admin.configure_model(db, actor, MODEL, "gemini", model)
        await admin.publish_pricing(
            db, actor, MODEL, PricingInput(rates=dict.fromkeys(LIVE_UNITS, price))
        )
        await admin.configure_model(
            db,
            actor,
            MODEL,
            "gemini",
            model.model_copy(update={"enabled": True, "published": True}),
        )


async def seed_provider(
    db: AsyncSession,
    catalogue: Catalogue,
    actor: Principal,
    provider_id: str,
    adapter: str,
    key: str,
    base_url: str,
    live_url: str | None = None,
) -> None:
    admin = CatalogueAdmin(catalogue)
    config = ProviderConfig(
        adapter=adapter,
        display_name=adapter,
        base_url=base_url,
        live_url=live_url,
    )
    provider = await db.get(ProviderRow, provider_id)
    if provider is None:
        await admin.configure_provider(db, actor, provider_id, config)
        provider = await db.get(ProviderRow, provider_id)
    assert provider is not None
    current = await db.scalar(
        select(ProviderCredential).where(ProviderCredential.provider_id == provider_id)
    )
    if current and current.secret_ref:
        try:
            await catalogue.secrets.access(db, current.secret_ref, current.id)
            return
        except CredentialUnavailable:
            await catalogue.secrets.remove(db, current.id)
            await db.delete(current)
    credential_id = new_uuid7()
    credential = ProviderCredential(
        id=credential_id,
        provider_id=provider_id,
        label="Fixture",
        priority=100,
        enabled=False,
        secret_ref=None,
        endpoint_revision=provider.endpoint_revision,
    )
    db.add(credential)
    await db.flush()
    credential.secret_ref = await catalogue.secrets.create(db, credential_id, SecretStr(key))
    credential.enabled = True
    await db.flush()
    await admin.configure_provider(
        db, actor, provider_id, config.model_copy(update={"enabled": True})
    )


async def seed_device(
    credits: Credits,
    auth: AuthSettings,
    client: Client = Client.ANDROID,
    starter: int | None = None,
) -> tuple[UUID, UUID, str]:
    now = datetime.now(UTC)
    user = User(
        id=new_uuid7(),
        google_issuer="https://accounts.google.com",
        google_subject_digest=token_bytes(32),
        created_at=now,
    )
    device = DeviceSession(
        id=new_uuid7(),
        user_id=user.id,
        client=client,
        created_at=now,
        last_activity_at=now,
        expires_at=now + timedelta(hours=1),
    )
    async with credits.sessions.begin() as db:
        policy = (
            await db.get(RuntimeConfig, 1, with_for_update=True) if starter is not None else None
        )
        if policy is not None and starter is not None:
            previous = policy.starter_microcredits
            policy.starter_microcredits = starter
        db.add(user)
        await db.flush()
        db.add(device)
        await CreditAccountHooks().initialize(db, user.id)
        if policy is not None and starter is not None:
            policy.starter_microcredits = previous
    jwt = Tokens(auth).access(
        AccessIdentity(user.id, device.id), now, now + timedelta(seconds=auth.access_seconds)
    )
    return user.id, device.id, jwt
