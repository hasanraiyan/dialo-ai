import asyncio
import base64
import json
from collections.abc import AsyncIterator
from dataclasses import dataclass
from decimal import Decimal
from functools import lru_cache
from io import BytesIO
from uuid import UUID

import httpx
import pytest
import pytest_asyncio
from fastapi import FastAPI
from PIL import Image
from sqlalchemy import select
from starlette.types import Message, Scope

from app.auth.models import DeviceSession, User
from app.auth.service import Principal
from app.auth.settings import AuthSettings
from app.auth.types import Client
from app.catalogue.schemas import (
    Capability,
    ModelConfig,
    Price,
    PricingInput,
    RequestLimits,
    UsageUnit,
)
from app.catalogue.service import CatalogueAdmin
from app.core.config import Settings
from app.core.identifiers import new_uuid7
from app.core.logging import JsonFormatter
from app.credits.models import CreditTransaction, Reservation
from app.credits.service import Credits
from app.images.adapter import BILLING_UNITS
from app.images.protocol import DIMENSIONS
from app.main import create_app
from app.observability.models import TraceContent, TraceSpan
from tests.live_fixtures import seed_device, seed_provider
from tests.postgres_fixtures import alembic, seed_billing_policy

pytestmark = [pytest.mark.postgres, pytest.mark.asyncio]
GEN = "/v1/images/generations"
EDIT = "/v1/images/edits"
PROMPT = "A private smoke prompt"
USAGE = {
    "input_tokens": 5,
    "output_tokens": 8,
    "total_tokens": 13,
    "input_tokens_details": {"text_tokens": 5, "image_tokens": 0},
}


@lru_cache
def raster(size: tuple[int, int], fmt: str, mask: bool = False) -> bytes:
    output = BytesIO()
    with Image.new("RGBA" if mask else "RGB", size, (1, 2, 3, 0) if mask else (1, 2, 3)) as image:
        image.save(output, fmt)
    return output.getvalue()


class SilentResponse(httpx.AsyncByteStream):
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
        self.requests: list[httpx.Request] = []
        self.status = 200
        self.omit_usage = False
        self.url_only = False
        self.silent: SilentResponse | None = None

    async def request(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        assert request.url.host == "openai.example.test"
        assert request.headers["authorization"] == "Bearer image-test-canary"
        headers = {"X-Request-ID": "provider-image-reference"}
        if self.silent is not None:
            return httpx.Response(200, stream=self.silent, headers=headers)
        if self.status != 200:
            return httpx.Response(self.status, text="private provider failure", headers=headers)
        if request.url.path.endswith("/edits"):
            assert b'name="image"; filename="source.jpeg"' in request.content
            assert b"image/jpeg" in request.content and raster((120, 64), "JPEG") in request.content
            assert b"gpt-image-2.6-flare" in request.content
            image = raster(DIMENSIONS["1024x1024"], "PNG")
            usage = USAGE | {
                "input_tokens": 8,
                "total_tokens": 16,
                "input_tokens_details": {"text_tokens": 5, "image_tokens": 3},
            }
        else:
            assert request.url.path == "/v1/images/generations"
            values = json.loads(request.content)
            assert values["model"] == "gpt-image-2.6-flare"
            assert values["n"] == 1 and values["prompt"] == PROMPT and values["quality"] == "low"
            image = raster(DIMENSIONS[values["size"]], values["output_format"].upper())
            usage = USAGE
        result = (
            {"url": "https://never-fetch.example/private"}
            if self.url_only
            else {"b64_json": base64.b64encode(image).decode()}
        )
        payload = {"data": [result]}
        if not self.omit_usage:
            payload["usage"] = usage
        return httpx.Response(200, json=payload, headers=headers)


@dataclass
class Gateway:
    app: FastAPI
    client: httpx.AsyncClient
    upstream: Upstream
    credits: Credits
    auth: AuthSettings

    async def headers(self, client: Client = Client.ANDROID) -> dict[str, str]:
        _, _, token = await seed_device(self.credits, self.auth, client)
        return {"Authorization": f"Bearer {token}"}


async def seed_images(credits: Credits) -> None:
    admin = CatalogueAdmin(credits.catalogue)
    actor = Principal(User(role="super_admin", status="active"), DeviceSession())
    rate = Price(
        credits_per_unit=Decimal("0.000001"),
        provider_cost_usd=Decimal("0.000001"),
        markup_multiplier=Decimal(1),
    )
    async with credits.sessions.begin() as db:
        await seed_provider(
            db,
            credits.catalogue,
            actor,
            "openai",
            "openai",
            "image-test-canary",
            "https://openai.example.test/v1",
        )
        for public, upstream, editing in (
            ("image-beta", "gpt-image-2.6-flare", True),
            ("generation-only", "gpt-image-2.6-sunburst", False),
            ("unsupported-image", "retired-example-model", True),
        ):
            capabilities = {Capability.IMAGE}
            if editing:
                capabilities.add(Capability.IMAGE_EDIT)
            model = ModelConfig(
                upstream_id=upstream,
                display_name=public,
                capabilities=frozenset(capabilities),
                limits=RequestLimits(
                    max_input_tokens=10_000,
                    max_output_tokens=15_000,
                    image_input_token_ceiling=2_000,
                    max_images=1,
                ),
            )
            await admin.configure_model(db, actor, public, "openai", model)
            await admin.publish_pricing(
                db,
                actor,
                public,
                PricingInput(rates=dict.fromkeys(BILLING_UNITS | {UsageUnit.OUTPUT_TOKEN}, rate)),
            )
            if public != "unsupported-image":
                await admin.configure_model(
                    db,
                    actor,
                    public,
                    "openai",
                    model.model_copy(update={"enabled": True, "published": True}),
                )


@pytest.fixture(scope="module")
def schema(integration_settings: Settings) -> Settings:
    alembic(integration_settings, "downgrade", "base")
    alembic(integration_settings, "upgrade", "head")
    return integration_settings


@pytest_asyncio.fixture
async def gateway(schema: Settings, auth_settings: AuthSettings) -> AsyncIterator[Gateway]:
    upstream = Upstream()
    settings = schema.model_copy(update={"auth": auth_settings})
    app = create_app(settings, provider_transport=httpx.MockTransport(upstream.request))
    async with (
        app.router.lifespan_context(app),
        httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://local") as http,
    ):
        credits = app.state.credits
        async with credits.sessions.begin() as db:
            await seed_billing_policy(
                db, starter=100_000, global_cap_usd="5", provider_caps_usd={"openai": "5"}
            )
        await seed_images(credits)
        yield Gateway(app, http, upstream, credits, auth_settings)


@pytest.mark.parametrize("edit", [False, True])
async def test_image_wire_contract_and_verified_settlement(
    gateway: Gateway,
    edit: bool,
    caplog: pytest.LogCaptureFixture,
) -> None:
    caplog.set_level("INFO", logger="app.images.service")
    headers = await gateway.headers()
    trace_id = new_uuid7()
    parent_span_id = new_uuid7()
    headers.update(
        {
            "X-Dialo-Trace-ID": str(trace_id),
            "X-Dialo-Parent-Span-ID": str(parent_span_id),
        }
    )
    if edit:
        response = await gateway.client.post(
            EDIT,
            headers=headers,
            data={"model": "image-beta", "prompt": PROMPT},
            files={
                "image": ("source.jpg", raster((120, 64), "JPEG"), "image/jpeg"),
                "mask": ("mask.png", raster((120, 64), "PNG", True), "image/png"),
            },
        )
        assert b'name="mask"; filename="mask.png"' in gateway.upstream.requests[0].content
        expected = raster(DIMENSIONS["1024x1024"], "PNG")
    else:
        response = await gateway.client.post(
            GEN,
            headers=headers,
            json={
                "model": "image-beta",
                "prompt": PROMPT,
                "n": 1,
                "size": "1536x1024",
                "quality": "low",
                "output_format": "jpeg",
            },
        )
        expected = raster(DIMENSIONS["1536x1024"], "JPEG")
    assert response.status_code == 200, response.text[:300]
    assert response.headers["Cache-Control"] == "no-store"
    assert response.headers["X-Dialo-Trace-ID"] == str(trace_id)
    backend_span_id = UUID(response.headers["X-Dialo-Backend-Span-ID"])
    inline = response.json()["data"][0]["b64_json"]
    assert base64.b64decode(inline) == expected
    inference = UUID(response.headers["X-Dialo-Inference-ID"])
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
    assert span.correlation_id == inference
    assert span.source == "backend" and span.status == "ok"
    async with gateway.credits.sessions() as db:
        item = await db.get(Reservation, inference)
        assert item and item.state == "settled" and item.charged == (16 if edit else 13)
        assert item.provider_request_id == "provider-image-reference"
        assert await db.get(TraceContent, (span.user_id, backend_span_id)) is None
    output = "\n".join(JsonFormatter().format(item) for item in caplog.records)
    assert "image_reserved" in output and str(inference) in output
    assert PROMPT not in output and "image-test-canary" not in output and inline not in output


async def test_denied_or_malformed_images_do_not_reach_provider(gateway: Gateway) -> None:
    headers = await gateway.headers()
    web = await gateway.headers(Client.WEB)
    params = {"model": "image-beta", "prompt": PROMPT, "quality": "low"}
    assert (await gateway.client.post(GEN, json=params)).status_code == 401
    assert (await gateway.client.post(GEN, headers=web, json=params)).status_code == 403
    listed = await gateway.client.get("/v1/models", headers=headers)
    available = {entry["id"]: entry["dialo_capabilities"] for entry in listed.json()["data"]}
    assert set(available["image-beta"]) == {"image", "image_edit"}
    assert available["generation-only"] == ["image"]
    assert "unsupported-image" not in available
    unavailable = await gateway.client.post(
        GEN, headers=headers, json=params | {"model": "unsupported-image"}
    )
    assert unavailable.status_code == 404
    for change in (
        {"n": 2},
        {"size": "2048x2048"},
        {"url": "https://bad.test"},
    ):
        result = await gateway.client.post(GEN, headers=headers, json=params | change)
        assert result.status_code == 400
    source = {"image": ("a.jpg", raster((120, 64), "JPEG"), "image/jpeg")}
    for files, model in (
        (source, "generation-only"),
        ({"image": ("a.jpg", b"invalid", "image/jpeg")}, "image-beta"),
        ({"image": ("a.png", raster((2049, 1), "PNG"), "image/png")}, "image-beta"),
        (source | {"mask": ("bad.png", raster((30, 30), "PNG", True), "image/png")}, "image-beta"),
    ):
        result = await gateway.client.post(
            EDIT,
            headers=headers,
            data=params | {"model": model},
            files=files,
        )
        assert result.status_code == 400
    result = await gateway.client.post(
        GEN, headers=headers | {"Content-Type": "application/json"}, content=b"x" * 40_000
    )
    assert result.status_code == 413
    async with gateway.credits.sessions.begin() as db:
        await seed_billing_policy(db, provider_caps_usd={})
    denied = await gateway.client.post(GEN, headers=headers, json=params)
    assert denied.status_code == 429 and denied.json()["error"]["code"] == "spending_cap"
    assert not gateway.upstream.requests


async def test_idempotency_and_unknown_usage(gateway: Gateway) -> None:
    headers = await gateway.headers()
    headers["Idempotency-Key"] = "image-job-1"
    gateway.upstream.omit_usage = True
    body = {"model": "image-beta", "prompt": PROMPT, "quality": "low"}
    outcomes = await asyncio.gather(
        *(gateway.client.post(GEN, headers=headers, json=body) for _ in range(2))
    )
    assert sorted(response.status_code for response in outcomes) == [200, 409]
    assert len(gateway.upstream.requests) == 1
    ok = next(response for response in outcomes if response.status_code == 200)
    async with gateway.credits.sessions() as db:
        item = await db.get(Reservation, UUID(ok.headers["X-Dialo-Inference-ID"]))
        assert item and item.state == "pending" and item.charged is None
    assert (
        await gateway.client.post(
            GEN, headers=(await gateway.headers()) | {"Idempotency-Key": "image-job-1"}, json=body
        )
    ).status_code == 200


@pytest.mark.parametrize("status", [429, 200])
async def test_upstream_error_or_url_is_safe(gateway: Gateway, status: int) -> None:
    headers = await gateway.headers()
    gateway.upstream.status = status
    gateway.upstream.url_only = True
    response = await gateway.client.post(
        GEN,
        headers=headers,
        json={
            "model": "image-beta",
            "prompt": PROMPT,
            "quality": "low",
        },
    )
    assert response.status_code == (429 if status == 429 else 502)
    assert "private provider" not in response.text and "never-fetch" not in response.text
    assert len(gateway.upstream.requests) == 1
    async with gateway.credits.sessions() as db:
        request_id = UUID(response.headers["X-Dialo-Inference-ID"])
        item = await db.get(Reservation, request_id)
        assert item and item.state == ("pending" if status == 429 else "settled")
        debits = (
            await db.scalars(
                select(CreditTransaction).where(CreditTransaction.request_id == request_id)
            )
        ).all()
        assert len(debits) == (0 if status == 429 else 1)


async def test_disconnect_closes_upstream_and_preserves_pending_hold(gateway: Gateway) -> None:
    headers = await gateway.headers()
    silent = SilentResponse()
    gateway.upstream.silent = silent
    scope: Scope = {
        "type": "http",
        "asgi": {"version": "3.0", "spec_version": "2.4"},
        "method": "POST",
        "path": GEN,
        "scheme": "http",
        "query_string": b"",
        "headers": [
            (b"authorization", headers["Authorization"].encode()),
            (b"content-type", b"application/json"),
        ],
        "server": ("local", 80),
    }
    body = json.dumps({"model": "image-beta", "prompt": PROMPT, "quality": "low"}).encode()
    messages: list[Message] = []
    first = True

    async def receive() -> Message:
        nonlocal first
        if first:
            first = False
            return {"type": "http.request", "body": body, "more_body": False}
        await silent.started.wait()
        return {"type": "http.disconnect"}

    async def send(value: Message) -> None:
        messages.append(value)

    async with asyncio.timeout(5):
        await gateway.app(scope, receive, send)
    assert silent.closed.is_set()
    inference = UUID(dict(messages[0]["headers"])[b"x-dialo-inference-id"].decode())
    async with gateway.credits.sessions() as db:
        item = await db.get(Reservation, inference)
        assert (
            item
            and item.state == "pending"
            and item.provider_request_id == "provider-image-reference"
        )
