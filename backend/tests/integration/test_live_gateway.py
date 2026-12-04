import asyncio
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from datetime import timedelta
from decimal import Decimal
from uuid import UUID

import httpx
import pytest
import pytest_asyncio
from fastapi import FastAPI
from sqlalchemy import func, select, update
from starlette.types import Message, Scope

from app.auth.models import DeviceSession
from app.auth.settings import AuthSettings
from app.auth.types import Client
from app.catalogue.schemas import Capability, UsageUnit
from app.catalogue.secrets import MemorySecrets
from app.core.config import Settings
from app.core.identifiers import new_uuid7
from app.credits.config import CreditSettings
from app.credits.models import Budget, CreditTransaction, LiveLease, Reservation, Wallet
from app.credits.service import Credits
from app.credits.wallet import CreditError, clock
from app.live import service as live_service
from app.live.protocol import LIVE_UNITS, LiveError, decode, encode
from app.main import create_app
from app.observability.models import TraceContent, TraceSpan
from tests.live_fixtures import (
    AUDIO,
    COMPLETE,
    MODEL,
    PCM,
    SETUP,
    Provider,
    ProviderFactory,
    seed_device,
    seed_model,
)
from tests.postgres_fixtures import alembic

pytestmark = [pytest.mark.postgres, pytest.mark.asyncio]
EXPECTED = dict(zip(LIVE_UNITS, (10, 20, 3, 6), strict=True))


class Peer:
    def __init__(self, app: FastAPI, token: str | None) -> None:
        self.client: asyncio.Queue[Message] = asyncio.Queue()
        self.server: asyncio.Queue[Message] = asyncio.Queue()
        self.trace_id = new_uuid7()
        self.parent_span_id = new_uuid7()
        self.backend_span_id: UUID | None = None
        headers = [(b"authorization", f"Bearer {token}".encode())] if token is not None else []
        headers.extend(
            [
                (b"x-dialo-trace-id", str(self.trace_id).encode()),
                (b"x-dialo-parent-span-id", str(self.parent_span_id).encode()),
            ]
        )
        scope: Scope = {
            "type": "websocket",
            "asgi": {"version": "3.0", "spec_version": "2.4"},
            "scheme": "wss",
            "path": "/v1/live",
            "query_string": b"",
            "headers": headers,
            "server": ("localhost", 443),
            "subprotocols": [],
            "extensions": {"websocket.http.response": {}},
        }
        self.client.put_nowait({"type": "websocket.connect"})
        self.task = asyncio.create_task(app(scope, self.client.get, self.server.put))

    async def read(self) -> Message:
        async with asyncio.timeout(5):
            return await self.server.get()

    async def write(self, frame: dict[str, object]) -> None:
        await self.client.put({"type": "websocket.receive", "text": encode(frame)})

    async def accepted(self) -> UUID:
        start = await self.read()
        assert start["type"] == "websocket.accept"
        headers = dict(start["headers"])
        assert UUID(headers[b"x-request-id"].decode())
        assert UUID(headers[b"x-dialo-trace-id"].decode()) == self.trace_id
        self.backend_span_id = UUID(headers[b"x-dialo-backend-span-id"].decode())
        return UUID(headers[b"x-dialo-inference-id"].decode())

    async def payload(self) -> dict[str, object]:
        msg = await self.read()
        assert msg["type"] == "websocket.send", msg
        return decode(msg["text"], 262144, "invalid_response")

    async def close(self, expected: str) -> None:
        msg = await self.read()
        assert msg["type"] == "websocket.close", msg
        assert msg["reason"] == expected
        await self.task

    async def disconnect(self) -> None:
        if not self.task.done():
            await self.client.put({"type": "websocket.disconnect", "code": 1006})
        async with asyncio.timeout(5):
            await self.task


@asynccontextmanager
async def connect(app: FastAPI, token: str | None) -> AsyncIterator[Peer]:
    peer = Peer(app, token)
    try:
        yield peer
    finally:
        await peer.disconnect()


@pytest.fixture(scope="module")
def live_schema(integration_settings: Settings) -> Settings:
    alembic(integration_settings, "downgrade", "base")
    alembic(integration_settings, "upgrade", "head")
    return integration_settings


@pytest_asyncio.fixture
async def replicas(
    live_schema: Settings,
    auth_settings: AuthSettings,
) -> AsyncIterator[tuple[FastAPI, FastAPI, ProviderFactory, Credits]]:
    factory = ProviderFactory()
    settings = live_schema.model_copy(
        update={
            "auth": auth_settings,
            "credits": CreditSettings(
                starter_microcredits=100_000,
                global_cap_usd=Decimal(5),
                provider_caps_usd={"gemini": Decimal(5)},
            ),
        }
    )
    secrets = MemorySecrets()
    first, second = [
        create_app(settings, live_connector=factory, secret_store=secrets) for _ in range(2)
    ]
    async with first.router.lifespan_context(first), second.router.lifespan_context(second):
        credits = first.state.credits
        await seed_model(credits)
        yield first, second, factory, credits


async def start_session(peer: Peer, factory: ProviderFactory) -> tuple[UUID, Provider]:
    inference_id = await peer.accepted()
    await peer.write(SETUP)
    async with asyncio.timeout(5):
        provider = await factory.created.get()
        setup = await provider.outbound.get()
    assert setup["setup"]["model"] == "models/gemini-live-example"
    assert setup["setup"]["generationConfig"]["maxOutputTokens"] == 64
    await provider.inbound.put('{"setupComplete":{}}')
    assert await peer.payload() == {"setupComplete": {}}
    return inference_id, provider


async def complete_turn(peer: Peer, upstream: Provider) -> None:
    await peer.write(PCM)
    async with asyncio.timeout(5):
        assert await upstream.outbound.get() == PCM
    await upstream.inbound.put(encode(AUDIO))
    assert await peer.payload() == AUDIO
    await upstream.inbound.put(encode(COMPLETE))
    assert await peer.payload() == COMPLETE


async def test_audio_tools_interruption_usage_and_clean_close(
    replicas: tuple[FastAPI, FastAPI, ProviderFactory, Credits],
    auth_settings: AuthSettings,
) -> None:
    first, _, factory, credits = replicas
    user, _, token = await seed_device(credits, auth_settings)
    async with httpx.AsyncClient(
        transport=httpx.ASGITransport(app=first), base_url="http://test"
    ) as client:
        listed = await client.get("/v1/models", headers={"Authorization": f"Bearer {token}"})
        assert listed.status_code == 200
        assert any(
            item["id"] == MODEL and "live" in item["dialo_capabilities"]
            for item in listed.json()["data"]
        )
    async with connect(first, token) as peer:
        inference, upstream = await start_session(peer, factory)
        await peer.write(PCM)
        async with asyncio.timeout(5):
            assert await upstream.outbound.get() == PCM
        proposal = {"toolCall": {"functionCalls": [{"id": "local_1", "name": "local_lookup"}]}}
        await upstream.inbound.put(encode(proposal))
        assert await peer.payload() == proposal
        result = {
            "toolResponse": {
                "functionResponses": [
                    {
                        "id": "local_1",
                        "name": "local_lookup",
                        "response": {"okay": True},
                    }
                ]
            }
        }
        await peer.write(result)
        async with asyncio.timeout(5):
            assert await upstream.outbound.get() == result
        interrupted = {"serverContent": {"interrupted": True}}
        await upstream.inbound.put(encode(interrupted))
        assert await peer.payload() == interrupted
        await upstream.inbound.put(encode(AUDIO))
        assert await peer.payload() == AUDIO
        await upstream.inbound.put(encode(COMPLETE))
        assert await peer.payload() == COMPLETE
    assert upstream.closed.is_set()
    assert peer.backend_span_id is not None
    span = None
    for _ in range(20):
        async with credits.sessions() as db:
            span = await db.scalar(
                select(TraceSpan).where(
                    TraceSpan.id == peer.backend_span_id,
                    TraceSpan.trace_id == peer.trace_id,
                )
            )
        if span is not None:
            break
        await asyncio.sleep(0.01)
    assert span is not None
    assert span.parent_span_id == peer.parent_span_id
    assert span.correlation_id == inference
    assert span.source == "backend"
    async with credits.sessions() as db:
        row = await db.get(Reservation, inference)
        assert row and row.state == "settled" and row.usage == EXPECTED and row.charged == 39
        assert await db.get(LiveLease, user) is None
        assert await db.get(TraceContent, (span.user_id, peer.backend_span_id)) is None


async def test_denials_never_open_provider(
    replicas: tuple[FastAPI, FastAPI, ProviderFactory, Credits],
    auth_settings: AuthSettings,
) -> None:
    first, _, factory, credits = replicas
    _, _, web = await seed_device(credits, auth_settings, Client.WEB)
    _, _, android = await seed_device(credits, auth_settings)
    _, _, empty = await seed_device(credits, auth_settings, starter=0)
    for token, status in ((None, 401), (web, 403)):
        async with connect(first, token) as peer:
            denial = await peer.read()
            assert denial["status"] == status
    async with connect(first, android) as peer:
        await peer.accepted()
        await peer.write({"setup": {"model": MODEL, "sessionResumption": {"handle": "bad"}}})
        await peer.close("invalid_setup")
    async with connect(first, empty) as peer:
        await peer.accepted()
        await peer.write(SETUP)
        await peer.close("insufficient_credits")
    credits.config = credits.config.model_copy(update={"global_cap_usd": Decimal(0)})
    async with connect(first, android) as peer:
        await peer.accepted()
        await peer.write(SETUP)
        await peer.close("spending_cap")
    assert factory.opened == 0


async def test_shared_lease_and_session_revocation(
    replicas: tuple[FastAPI, FastAPI, ProviderFactory, Credits],
    auth_settings: AuthSettings,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    first, second, factory, credits = replicas
    monkeypatch.setattr(live_service, "CHECK_INTERVAL", 0.05)
    user, session, token = await seed_device(credits, auth_settings)
    async with connect(first, token) as left:
        inference, upstream = await start_session(left, factory)
        async with connect(second, token) as right:
            await right.accepted()
            await right.write(SETUP)
            await right.close("live_session_active")
        assert factory.opened == 1
        async with second.state.database.sessions.begin() as db:
            await db.execute(
                update(DeviceSession)
                .where(DeviceSession.id == session)
                .values(revoked_at=func.now(), revocation_reason="logout")
            )
        await left.close("session_ended")
        assert upstream.closed.is_set()
    async with credits.sessions() as db:
        row = await db.get(Reservation, inference)
        assert row and row.state == "pending"
        assert await db.get(LiveLease, user) is None


async def test_exhaustion_closes_both_and_settles_verified_once(
    replicas: tuple[FastAPI, FastAPI, ProviderFactory, Credits],
    auth_settings: AuthSettings,
) -> None:
    first, _, factory, credits = replicas
    user, _, token = await seed_device(credits, auth_settings, starter=1280)
    async with connect(first, token) as peer:
        inference, upstream = await start_session(peer, factory)
        await peer.write(PCM)
        assert await upstream.outbound.get() == PCM
        await upstream.inbound.put(encode(AUDIO))
        assert await peer.payload() == AUDIO
        await upstream.inbound.put(encode(COMPLETE))
        await peer.close("insufficient_credits")
    assert upstream.closed.is_set()
    assert await credits.settle(user, inference, EXPECTED) == 39
    async with credits.sessions() as db:
        wallet = await db.get(Wallet, user)
        assert wallet and (wallet.available, wallet.reserved) == (1241, 0)
        assert await db.get(LiveLease, user) is None


async def test_provider_failure_preserves_verified_turn_and_reconciles_tail(
    replicas: tuple[FastAPI, FastAPI, ProviderFactory, Credits],
    auth_settings: AuthSettings,
) -> None:
    first, _, factory, credits = replicas
    user, _, token = await seed_device(credits, auth_settings)
    async with connect(first, token) as peer:
        inference, upstream = await start_session(peer, factory)
        await complete_turn(peer, upstream)
        await peer.write({"realtimeInput": {"text": "Another turn."}})
        assert "realtimeInput" in await upstream.outbound.get()
        await upstream.inbound.put('{"error":{"message":"private provider payload"}}')
        await peer.close("provider_unavailable")
    assert upstream.closed.is_set()
    async with credits.sessions() as db:
        row = await db.get(Reservation, inference)
        assert row and row.state == "pending" and row.charged == 39 and row.usage == EXPECTED
        assert await db.get(LiveLease, user) is None
    # A retry of cleanup and the authoritative reconciliation totals are both idempotent.
    await credits.mark_live_pending(user, inference)
    actual = EXPECTED | {UsageUnit.INPUT_TOKEN: 12}
    assert await credits.settle(user, inference, actual) == 41
    assert await credits.settle(user, inference, actual) == 41
    async with credits.sessions() as db:
        debits = (
            await db.scalars(
                select(CreditTransaction.amount).where(CreditTransaction.request_id == inference)
            )
        ).all()
        assert sorted(debits) == [-39, -2]


async def test_recovery_debits_durable_turns_once_after_instance_loss(
    replicas: tuple[FastAPI, FastAPI, ProviderFactory, Credits],
    auth_settings: AuthSettings,
) -> None:
    _, second, _, credits = replicas
    user, _, _ = await seed_device(credits, auth_settings)
    inference = new_uuid7()
    await credits.reserve(
        user_id=user,
        request_id=inference,
        model_id=MODEL,
        capability=Capability.LIVE,
        maximum=dict.fromkeys(LIVE_UNITS, 256),
        duration_seconds=30,
    )
    await credits.start(user, inference)
    await credits.checkpoint_live(user, inference, EXPECTED)
    async with credits.sessions.begin() as db:
        expired = await clock(db) - timedelta(seconds=1)
        await db.execute(
            update(Reservation)
            .where(Reservation.id == inference)
            .values(deadline=expired, recover_at=expired)
        )
    replica: Credits = second.state.credits
    assert sum(await asyncio.gather(replica.recover(), credits.recover())) == 1
    async with credits.sessions() as db:
        row = await db.get(Reservation, inference)
        assert row and row.state == "pending" and row.usage == EXPECTED and row.charged == 39
        assert row.provider_cost == Decimal("0.000985")
        wallet = await db.get(Wallet, user)
        assert wallet and (wallet.available, wallet.reserved) == (99_961, 0)
        assert await db.get(LiveLease, user) is None
        budget = await db.get(Budget, "provider:gemini")
        assert budget and budget.spent >= Decimal("0.000039")
    assert await replica.settle(user, inference, EXPECTED) == 39
    assert await credits.settle(user, inference, EXPECTED) == 39


async def test_incomplete_modality_report_and_native_goaway(
    replicas: tuple[FastAPI, FastAPI, ProviderFactory, Credits],
    auth_settings: AuthSettings,
) -> None:
    first, _, factory, credits = replicas
    _, _, token = await seed_device(credits, auth_settings)
    async with connect(first, token) as peer:
        inference, upstream = await start_session(peer, factory)
        await peer.write(PCM)
        assert await upstream.outbound.get() == PCM
        await upstream.inbound.put(encode(AUDIO))
        assert await peer.payload() == AUDIO
        await upstream.inbound.put(
            '{"serverContent":{"turnComplete":true},"usageMetadata":{"promptTokenCount":2}}'
        )
        await peer.close("usage_unverified")
    async with credits.sessions() as db:
        row = await db.get(Reservation, inference)
        assert row and row.state == "pending" and row.charged is None
    async with connect(first, token) as peer:
        _, upstream = await start_session(peer, factory)
        notice = {"goAway": {"timeLeft": "5s"}}
        await upstream.inbound.put(encode(notice))
        assert await peer.payload() == notice
        await peer.close("provider_go_away")


async def test_transport_close_maps_safe_terminal_error(
    replicas: tuple[FastAPI, FastAPI, ProviderFactory, Credits],
    auth_settings: AuthSettings,
) -> None:
    first, _, factory, credits = replicas
    _, _, token = await seed_device(credits, auth_settings)
    async with connect(first, token) as peer:
        _, upstream = await start_session(peer, factory)
        await upstream.inbound.put(LiveError("provider_disconnected"))
        await peer.close("provider_disconnected")
    assert upstream.closed.is_set()


async def test_unclassified_usage_preserves_turns_without_guessing_the_token_rate(
    replicas: tuple[FastAPI, FastAPI, ProviderFactory, Credits],
    auth_settings: AuthSettings,
) -> None:
    first, _, factory, credits = replicas
    user, _, token = await seed_device(credits, auth_settings)
    report = COMPLETE | {"usageMetadata": COMPLETE["usageMetadata"] | {"promptTokenCount": 52}}
    async with connect(first, token) as peer:
        inference, upstream = await start_session(peer, factory)
        await peer.write(PCM)
        assert await upstream.outbound.get() == PCM
        await upstream.inbound.put(encode(AUDIO))
        assert await peer.payload() == AUDIO
        await upstream.inbound.put(encode(report))
        assert await peer.payload() == report
        async with credits.sessions() as db:
            row = await db.get(Reservation, inference)
            assert row and row.unclassified_input == 22
            assert row.maximum_units["input_token"] == 512 + 10 + 22
            assert row.maximum_units["audio_input_token"] == 512 + 20 + 22
        await complete_turn(peer, upstream)
    async with credits.sessions() as db:
        row = await db.get(Reservation, inference)
        assert row and row.state == "pending" and row.charged == 78
        assert row.unclassified_input == 22 and row.unclassified_output == 0
        assert await db.get(LiveLease, user) is None
    with pytest.raises(CreditError, match="reconciliation_actor_required"):
        await credits.settle(user, inference, {unit: count * 2 for unit, count in EXPECTED.items()})
