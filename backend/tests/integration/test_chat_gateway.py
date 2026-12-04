import asyncio
import json
from collections.abc import AsyncIterator
from contextlib import suppress
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from pathlib import Path
from typing import Any
from uuid import UUID, uuid4

import httpx
import pytest
import pytest_asyncio
from fastapi import FastAPI
from pydantic import SecretStr
from sqlalchemy import func, select, update
from sqlalchemy.exc import SQLAlchemyError
from starlette.types import Message, Scope

from app.auth.google import GoogleVerifier
from app.auth.models import DeviceSession, User
from app.auth.service import Principal
from app.auth.settings import AuthSettings
from app.auth.types import Client
from app.catalogue.adapters import GeminiAdapter, OpenAIAdapter
from app.catalogue.schemas import (
    Capability,
    ModelConfig,
    Price,
    PricingInput,
    ProviderConfig,
    RequestLimits,
    UsageUnit,
)
from app.catalogue.service import CatalogueAdmin
from app.chat import service as chat_service
from app.core.config import Settings
from app.core.identifiers import new_uuid7
from app.credits.config import CreditSettings
from app.credits.models import CreditTransaction, Reservation
from app.credits.service import Credits
from app.main import create_app
from app.observability import service as observability
from app.observability.models import TraceContent, TraceSpan
from tests.auth_fixtures import WEB_HEADERS, GoogleAuthority
from tests.postgres_fixtures import alembic

pytestmark = [pytest.mark.postgres, pytest.mark.asyncio]
ROUTE = "/v1/chat/completions"
FIXTURE = (
    Path(__file__).resolve().parents[3]
    / "android-companion/app/src/test/resources/chat/gateway-tool-stream.sse"
)
IMAGE = (
    "data:image/png;base64,"
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAACklEQVR4nGMAAQAABQABDQottAAAAABJRU5ErkJggg=="
)
DEFINITION = {
    "type": "function",
    "function": {
        "name": "local_lookup",
        "description": "Read a local item.",
        "parameters": {
            "type": "object",
            "properties": {"query": {"type": "string"}},
            "required": ["query"],
        },
    },
}


def chat_body(model: str, *, stream: bool = False, tools: bool = True) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "model": model,
        "stream": stream,
        "messages": [
            {"role": "system", "content": "Use tools only when requested."},
            {
                "role": "user",
                "content": [
                    {"type": "text", "text": "Check this."},
                    {"type": "image_url", "image_url": {"url": IMAGE}},
                ],
            },
        ],
        "max_completion_tokens": 32,
    }
    if tools:
        payload["tools"] = [
            DEFINITION,
            {
                "type": "function",
                "function": {
                    "name": "local_no_args",
                    "parameters": {"type": "object"},
                },
            },
        ]
    if stream:
        payload["stream_options"] = {"include_usage": True}
    return payload


def events(text: str) -> list[Any]:
    return [
        json.loads(item) if item != "[DONE]" else item
        for line in text.splitlines()
        if line.startswith("data: ")
        for item in [line.removeprefix("data: ")]
    ]


def response_stream(payloads: list[object]) -> httpx.Response:
    wire = "".join(
        f"data: {item if isinstance(item, str) else json.dumps(item)}\n\n" for item in payloads
    )
    return httpx.Response(200, text=wire, headers={"Content-Type": "text/event-stream"})


class SlowStream(httpx.AsyncByteStream):
    def __init__(self) -> None:
        self.started = asyncio.Event()
        self.closed = asyncio.Event()

    async def __aiter__(self) -> AsyncIterator[bytes]:
        self.started.set()
        await asyncio.Event().wait()
        yield b""

    async def aclose(self) -> None:
        self.closed.set()


class Upstream:
    def __init__(self) -> None:
        self.slow: SlowStream | None = None
        self.calls: list[httpx.Request] = []
        self.timeout = False

    async def handle(self, request: httpx.Request) -> httpx.Response:
        self.calls.append(request)
        if self.timeout:
            raise httpx.ReadTimeout("private upstream error example", request=request)
        if self.slow is not None:
            return httpx.Response(
                200,
                stream=self.slow,
                headers={"Content-Type": "text/event-stream", "X-Request-ID": "mock-upstream-id"},
            )
        body = json.loads(request.content)
        if request.url.host == "api.openai.com":
            assert request.headers["authorization"] == "Bearer test-openai-key"
            assert body["messages"][1]["content"][1]["image_url"]["url"] == IMAGE
            assert body["tools"][0]["function"]["name"] == "local_lookup"
            assert body["tools"][1]["function"]["parameters"] == {"type": "object"}
            assert body["max_completion_tokens"] == 32
            if len(body["messages"]) > 2:
                assert body["messages"][-1] == {
                    "role": "tool",
                    "tool_call_id": "call_local",
                    "content": '{"found":true}',
                }
                return httpx.Response(
                    200,
                    json={
                        "choices": [{"message": {"content": "Found."}, "finish_reason": "stop"}],
                        "usage": {"prompt_tokens": 12, "completion_tokens": 2},
                    },
                )
            call = {
                "id": "call_local",
                "type": "function",
                "function": {"name": "local_lookup", "arguments": '{"query":"photo"}'},
            }
            if not body["stream"]:
                return httpx.Response(
                    200,
                    json={
                        "choices": [
                            {
                                "message": {"content": "Looking.", "tool_calls": [call]},
                                "finish_reason": "tool_calls",
                            }
                        ],
                        "usage": {"prompt_tokens": 10, "completion_tokens": 3},
                    },
                )
            assert body["stream_options"] == {"include_usage": True}
            return response_stream(
                [
                    {"choices": [{"delta": {"content": "Looking."}}]},
                    {
                        "choices": [
                            {
                                "delta": {
                                    "tool_calls": [
                                        {
                                            "index": 0,
                                            "id": "call_local",
                                            "type": "function",
                                            "function": {
                                                "name": "local_",
                                                "arguments": '{"query":',
                                            },
                                        }
                                    ]
                                }
                            }
                        ]
                    },
                    {
                        "choices": [
                            {
                                "delta": {
                                    "tool_calls": [
                                        {
                                            "index": 0,
                                            "function": {"name": "lookup", "arguments": '"photo"}'},
                                        }
                                    ]
                                }
                            }
                        ]
                    },
                    {"choices": [{"delta": {}, "finish_reason": "tool_calls"}]},
                    {"choices": [], "usage": {"prompt_tokens": 10, "completion_tokens": 3}},
                    "[DONE]",
                ]
            )
        assert request.url.host == "generativelanguage.googleapis.com"
        assert request.headers["x-goog-api-key"] == "test-gemini-key"
        assert body["contents"][0]["parts"][1]["inlineData"]["mimeType"] == "image/png"
        declaration = body["tools"][0]["functionDeclarations"][0]
        assert declaration["name"] == "local_lookup"
        assert declaration["parametersJsonSchema"]["type"] == "object"
        assert body["tools"][0]["functionDeclarations"][1] == {"name": "local_no_args"}
        usage = {"promptTokenCount": 10, "candidatesTokenCount": 3}
        if len(body["contents"]) > 1:
            call = body["contents"][1]["parts"][-1]
            assert call["thoughtSignature"] == "opaque-signature"
            assert call["functionCall"]["id"] == "native-gemini-id"
            assert body["contents"][2]["parts"][0]["functionResponse"] == {
                "name": "local_lookup",
                "response": {"found": True},
                "id": "native-gemini-id",
            }
            return httpx.Response(
                200,
                json={
                    "candidates": [
                        {
                            "content": {"parts": [{"text": "Found."}]},
                            "finishReason": "STOP",
                        }
                    ],
                    "usageMetadata": usage,
                },
            )
        tool_part = {
            "functionCall": {
                "name": "local_lookup",
                "id": "native-gemini-id",
                "args": {"query": "photo"},
            },
            "thoughtSignature": "opaque-signature",
        }
        if request.url.params.get("alt") == "sse":
            return response_stream(
                [
                    {"candidates": [{"content": {"parts": [{"text": "Looking."}]}}]},
                    {"candidates": [{"content": {"parts": [tool_part]}}]},
                    {"candidates": [{"finishReason": "STOP"}], "usageMetadata": usage},
                ]
            )
        return httpx.Response(
            200,
            json={
                "candidates": [
                    {
                        "content": {"parts": [{"text": "Looking."}, tool_part]},
                        "finishReason": "STOP",
                    }
                ],
                "usageMetadata": usage,
            },
        )


@dataclass
class App:
    app: FastAPI
    http: httpx.AsyncClient
    upstream: Upstream
    credits: Credits
    google: GoogleAuthority

    async def sign_in(
        self, client: Client = Client.ANDROID
    ) -> tuple[dict[str, str], dict[str, Any]]:
        headers = WEB_HEADERS if client is Client.WEB else {}
        challenge = await self.http.post(
            "/api/v1/auth/challenge", json={"client": client}, headers=headers
        )
        token = self.google.issue(challenge.json()["nonce"], uuid4().hex, client)
        signed_in = await self.http.post(
            "/api/v1/auth/google", json={"id_token": token, "client": client}, headers=headers
        )
        assert signed_in.status_code == 200
        data = signed_in.json()
        return {"Authorization": "Bearer " + data["access_token"]}, data


@pytest.fixture(scope="module")
def schema(integration_settings: Settings) -> Settings:
    alembic(integration_settings, "downgrade", "base")
    alembic(integration_settings, "upgrade", "head")
    return integration_settings


@pytest_asyncio.fixture
async def gateway(
    schema: Settings,
    auth_settings: AuthSettings,
    google: GoogleAuthority,
) -> AsyncIterator[App]:
    upstream = Upstream()
    config = schema.model_copy(
        update={
            "auth": auth_settings,
            "openai_api_key": SecretStr("test-openai-key"),
            "gemini_api_key": SecretStr("test-gemini-key"),
            "credits": CreditSettings(
                starter_microcredits=10_000_000,
                global_cap_usd=Decimal(10),
                provider_caps_usd={"openai": Decimal(5), "gemini": Decimal(5)},
            ),
        }
    )
    async with (
        httpx.AsyncClient(transport=httpx.MockTransport(google.fetch)) as google_http,
        httpx.AsyncClient(transport=httpx.MockTransport(upstream.handle)) as provider_http,
    ):
        app = create_app(config, identity_verifier=GoogleVerifier(auth_settings, google_http))
        async with (
            app.router.lifespan_context(app),
            httpx.AsyncClient(
                transport=httpx.ASGITransport(app=app), base_url="http://localhost"
            ) as client,
        ):
            credits = app.state.credits
            catalogue = credits.catalogue
            catalogue.adapters.update(
                {
                    "openai": OpenAIAdapter(provider_http, config.provider_settings()),
                    "gemini": GeminiAdapter(provider_http, config.provider_settings()),
                }
            )
            yield App(app, client, upstream, credits, google)


async def seed(
    app: App, model_id: str, adapter: str, *, features: bool = True, enabled: bool = True
) -> None:
    admin = CatalogueAdmin(app.credits.catalogue)
    actor = Principal(User(role="super_admin", status="active"), DeviceSession())
    price = Price(
        credits_per_unit=Decimal("0.001"),
        provider_cost_usd=Decimal("0.00001"),
        markup_multiplier=Decimal(1),
    )
    model = ModelConfig(
        upstream_id=model_id,
        display_name=model_id,
        capabilities=frozenset(
            {
                Capability.CHAT,
                Capability.CHAT_TOOLS,
                Capability.CHAT_IMAGE_INPUT,
            }
            if features
            else {Capability.CHAT}
        ),
        limits=RequestLimits(
            max_output_tokens=100,
            max_input_tokens=10000,
            max_images=2,
            image_input_token_ceiling=2048,
        ),
    )
    async with app.credits.sessions.begin() as db:
        await admin.configure_provider(
            db,
            actor,
            adapter,
            ProviderConfig(
                adapter=adapter,
                display_name=adapter,
                secret_ref=f"env:{adapter}",
                enabled=True,
            ),
        )
        await admin.configure_model(db, actor, model_id, adapter, model)
        await admin.publish_pricing(
            db,
            actor,
            model_id,
            PricingInput(
                rates={
                    UsageUnit.INPUT_TOKEN: price,
                    UsageUnit.OUTPUT_TOKEN: price,
                }
            ),
        )
        if enabled:
            await admin.configure_model(
                db, actor, model_id, adapter, model.model_copy(update={"enabled": True})
            )


@pytest.mark.parametrize("adapter", ["openai", "gemini"])
@pytest.mark.parametrize("stream", [True, False])
async def test_chat_contract_with_local_tool_round_trip(
    gateway: App, adapter: str, stream: bool
) -> None:
    model = f"{adapter}-{new_uuid7()}"
    await seed(gateway, model, adapter)
    headers, _ = await gateway.sign_in()
    trace_id = new_uuid7()
    parent_span_id = new_uuid7()
    headers.update(
        {
            "X-Dialo-Trace-ID": str(trace_id),
            "X-Dialo-Parent-Span-ID": str(parent_span_id),
        }
    )
    assert (
        await gateway.http.patch(
            "/api/v1/preferences", json={"trace_content_enabled": True}, headers=headers
        )
    ).status_code == 200
    request = chat_body(model, stream=stream)
    response = await gateway.http.post(ROUTE, json=request, headers=headers)
    assert response.status_code == 200, response.text
    assert response.headers["X-Dialo-Trace-ID"] == str(trace_id)
    backend_span_id = UUID(response.headers["X-Dialo-Backend-Span-ID"])
    if stream:
        frames = events(response.text)
        assert frames[-1] == "[DONE]"
        assert frames[-3]["choices"][0]["finish_reason"] == "tool_calls"
        assert frames[-2]["usage"]["total_tokens"] == 13
        deltas = [
            call
            for frame in frames[:-1]
            for choice in frame["choices"]
            for call in choice["delta"].get("tool_calls", [])
        ]
        call = {
            "id": deltas[0]["id"],
            "type": "function",
            "function": {
                field: "".join(delta.get("function", {}).get(field, "") for delta in deltas)
                for field in ("name", "arguments")
            },
        }
        if adapter == "openai":
            expected = events(FIXTURE.read_text(encoding="utf-8"))
            assert [frame.get("choices") for frame in frames[:-1]] == [
                frame.get("choices") for frame in expected[:-1]
            ]
    else:
        choice = response.json()["choices"][0]
        assert choice["finish_reason"] == "tool_calls"
        call = choice["message"]["tool_calls"][0]
    assert call["function"]["name"] == "local_lookup"
    assert json.loads(call["function"]["arguments"]) == {"query": "photo"}
    assert "test-openai-key" not in response.text and "test-gemini-key" not in response.text

    identifier = UUID(response.headers["X-Dialo-Inference-ID"])
    span = None
    for _ in range(20):
        async with gateway.credits.sessions() as db:
            span = await db.scalar(
                select(TraceSpan).where(
                    TraceSpan.id == backend_span_id, TraceSpan.trace_id == trace_id
                )
            )
        if span is not None:
            break
        await asyncio.sleep(0.01)
    assert span is not None
    assert span.parent_span_id == parent_span_id
    assert span.correlation_id == identifier
    assert span.source == "backend" and span.status == "ok"
    assert span.usage is not None and sum(span.usage.values()) == 13
    async with gateway.credits.sessions() as db:
        item = await db.get(Reservation, identifier)
        assert item and item.state == "settled" and item.charged == 13_000
        assert await db.get(TraceContent, (span.user_id, backend_span_id)) is None
        count = await db.scalar(
            select(func.count())
            .select_from(CreditTransaction)
            .where(
                CreditTransaction.request_id == identifier,
            )
        )
        assert count == 1

    # Android sends its local run after the gateway span already exists.
    now = datetime.now(UTC)
    ingested = await gateway.http.post(
        "/api/v1/traces/ingest",
        headers=headers,
        json={
            "spans": [
                {
                    "trace_id": str(trace_id),
                    "span_id": str(parent_span_id),
                    "name": "agent.run",
                    "status": "ok",
                    "started_at": (now - timedelta(seconds=2)).isoformat(),
                    "ended_at": now.isoformat(),
                    "usage": {"output_token": 999999},
                }
            ]
        },
    )
    assert ingested.json() == {"accepted": 1, "duplicates": 0}
    tree = (await gateway.http.get(f"/api/v1/traces/{trace_id}", headers=headers)).json()
    assert tree["partial"] is False
    by_id = {item["span_id"]: item for item in tree["spans"]}
    assert by_id[str(backend_span_id)]["parent_span_id"] == str(parent_span_id)
    assert by_id[str(parent_span_id)]["duration_ms"] == 2000
    assert by_id[str(parent_span_id)]["offset_ms"] == 0
    listed = await gateway.http.get(
        "/api/v1/traces",
        headers=headers,
        params={"model": model, "provider": adapter, "status": "ok"},
    )
    assert listed.status_code == 200, listed.text
    assert [(row["trace_id"], row["span_count"]) for row in listed.json()] == [(str(trace_id), 2)]
    filtered = await gateway.http.get(
        "/api/v1/traces", headers=headers, params={"model": model, "status": "error"}
    )
    assert filtered.json() == []
    async with gateway.credits.sessions() as db:
        reservation = await db.get(Reservation, identifier)
        assert reservation and reservation.charged == 13_000

    request["messages"] += [
        {"role": "assistant", "content": "Looking.", "tool_calls": [call]},
        {"role": "tool", "tool_call_id": call["id"], "content": '{"found":true}'},
    ]
    request.pop("stream_options", None)
    request["stream"] = False
    follow_up = await gateway.http.post(ROUTE, json=request, headers=headers)
    assert follow_up.status_code == 200, follow_up.text
    assert follow_up.json()["choices"][0]["message"]["content"] == "Found."


async def test_trace_storage_failure_does_not_affect_inference_or_settlement(
    gateway: App,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    model = f"outage-{new_uuid7()}"
    await seed(gateway, model, "openai")
    headers, _ = await gateway.sign_in()
    failed_write = asyncio.Event()

    async def unavailable(*_args: object, **_kwargs: object) -> None:
        failed_write.set()
        raise SQLAlchemyError("test-only trace storage failure")

    monkeypatch.setattr(observability, "_lock_active_owner", unavailable)
    response = await gateway.http.post(ROUTE, headers=headers, json=chat_body(model))
    assert response.status_code == 200
    await asyncio.wait_for(failed_write.wait(), 1)
    identifier = UUID(response.headers["X-Dialo-Inference-ID"])
    async with gateway.credits.sessions() as db:
        reservation = await db.get(Reservation, identifier)
        assert reservation and reservation.state == "settled" and reservation.charged == 13_000


async def test_denied_requests_never_invoke_upstream(gateway: App) -> None:
    disabled = f"disabled-{new_uuid7()}"
    text_only = f"text-{new_uuid7()}"
    image = f"image-{new_uuid7()}"
    await seed(gateway, disabled, "openai", enabled=False)
    await seed(gateway, text_only, "openai", features=False)
    await seed(gateway, image, "openai")
    headers, _ = await gateway.sign_in()
    web_headers, _ = await gateway.sign_in(Client.WEB)
    assert (await gateway.http.get("/v1/models")).status_code == 401
    models = (await gateway.http.get("/v1/models", headers=headers)).json()["data"]
    assert image in {item["id"] for item in models} and disabled not in {
        item["id"] for item in models
    }
    for model, auth, expected in (
        (image, {}, "unauthorized"),
        (image, web_headers, "chat_entitlement_required"),
        (disabled, headers, "model_not_found"),
        (text_only, headers, "unsupported_chat_feature"),
    ):
        response = await gateway.http.post(
            ROUTE,
            json=chat_body(model),
            headers=auth,
        )
        assert response.json()["error"]["code"] == expected
    invalid = chat_body(image)
    invalid["messages"][1]["content"][1]["image_url"]["url"] = "https://unapproved.test/image"
    assert (await gateway.http.post(ROUTE, json=invalid, headers=headers)).status_code == 400
    over = await gateway.http.post(ROUTE, content=b"x" * (4 * 1024 * 1024 + 1), headers=headers)
    assert over.status_code == 413

    hook = gateway.app.state.auth.hooks
    hook.config = hook.config.model_copy(update={"starter_microcredits": 0})
    exhausted, _ = await gateway.sign_in()
    response = await gateway.http.post(ROUTE, json=chat_body(image), headers=exhausted)
    assert response.json()["error"]["code"] == "insufficient_credits"

    gateway.credits.config = gateway.credits.config.model_copy(
        update={"global_cap_usd": Decimal(0)}
    )
    response = await gateway.http.post(ROUTE, json=chat_body(image), headers=headers)
    assert response.json()["error"]["code"] == "spending_cap"
    assert not gateway.upstream.calls


@pytest.mark.parametrize("stream", [True, False])
async def test_timeout_is_pending_and_never_leaks_provider_error(
    gateway: App, stream: bool
) -> None:
    model = f"timeout-{new_uuid7()}"
    await seed(gateway, model, "openai")
    headers, _ = await gateway.sign_in()
    gateway.upstream.timeout = True
    response = await gateway.http.post(ROUTE, json=chat_body(model, stream=stream), headers=headers)
    if stream:
        assert events(response.text)[-1]["error"]["code"] == "upstream_timeout"
        assert "[DONE]" not in response.text
    else:
        assert response.status_code == 504
        assert response.json()["error"]["code"] == "upstream_timeout"
    assert "private upstream error" not in response.text
    async with gateway.credits.sessions() as db:
        item = await db.get(Reservation, UUID(response.headers["X-Dialo-Inference-ID"]))
        assert item and item.state == "pending" and item.charged is None


@pytest.mark.parametrize("stream", [True, False])
async def test_disconnect_closes_silent_upstream_and_reconciles(gateway: App, stream: bool) -> None:
    model = f"disconnect-{new_uuid7()}"
    await seed(gateway, model, "openai")
    auth, _ = await gateway.sign_in()
    gateway.upstream.slow = SlowStream()
    body = json.dumps(chat_body(model, stream=stream)).encode()
    sent: list[Message] = []
    first = True
    scope: Scope = {
        "type": "http",
        "asgi": {"version": "3.0", "spec_version": "2.4"},
        "method": "POST",
        "path": ROUTE,
        "headers": [
            (b"authorization", auth["Authorization"].encode()),
            (b"content-type", b"application/json"),
        ],
        "query_string": b"",
        "scheme": "http",
        "server": ("localhost", 80),
    }

    async def receive() -> Message:
        nonlocal first
        if first:
            first = False
            return {"type": "http.request", "body": body, "more_body": False}
        assert gateway.upstream.slow is not None
        await gateway.upstream.slow.started.wait()
        return {"type": "http.disconnect"}

    async def send(message: Message) -> None:
        sent.append(message)

    async with asyncio.timeout(5):
        await gateway.app(scope, receive, send)
    assert gateway.upstream.slow.closed.is_set()
    identifier = dict(sent[0]["headers"])[b"x-dialo-inference-id"]
    async with gateway.credits.sessions() as db:
        item = await db.get(Reservation, UUID(identifier.decode()))
        assert item and item.state == "pending" and item.charged is None
        assert item.provider_request_id == "mock-upstream-id"


async def test_session_revocation_stops_an_active_stream(
    gateway: App,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr(chat_service, "SESSION_CHECK_SECONDS", 0.05)
    model = f"revocation-{new_uuid7()}"
    await seed(gateway, model, "openai")
    auth, identity = await gateway.sign_in()
    slow = SlowStream()
    gateway.upstream.slow = slow
    request = asyncio.create_task(
        gateway.http.post(ROUTE, json=chat_body(model, stream=True), headers=auth)
    )
    try:
        async with asyncio.timeout(5):
            await slow.started.wait()
            async with gateway.credits.sessions.begin() as db:
                await db.execute(
                    update(DeviceSession)
                    .where(DeviceSession.id == UUID(identity["session_id"]))
                    .values(revoked_at=func.now(), revocation_reason="logout")
                )
            response = await request
        assert events(response.text)[-1]["error"]["code"] == "session_ended"
        assert "[DONE]" not in response.text
        assert slow.closed.is_set()
    finally:
        if not request.done():
            request.cancel()
            with suppress(asyncio.CancelledError):
                await request
