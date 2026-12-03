import json
from pathlib import Path

import httpx
import pytest
from pydantic import SecretStr, ValidationError

from app.catalogue.adapters import ChatRequest, GeminiAdapter, Message, OpenAIAdapter, ProviderError
from app.catalogue.schemas import UsageUnit
from app.catalogue.secrets import Credentials, CredentialUnavailable, ProviderSettings
from app.core.config import ConfigurationError, load_settings

REQUEST = ChatRequest((Message("user", "Hi"),), 16)
KEY = SecretStr("test-only-key")


@pytest.mark.asyncio
@pytest.mark.parametrize("engine", ["openai", "gemini"])
async def test_provider_http_contract(engine: str) -> None:
    def upstream(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        if engine == "openai":
            assert request.url.host == "api.openai.com"
            assert request.url.path == "/v1/chat/completions"
            assert request.headers["authorization"] == "Bearer test-only-key"
            assert body["max_completion_tokens"] == 16
            if body["stream"]:
                assert body["stream_options"] == {"include_usage": True}
                payloads = [
                    {"choices": [{"delta": {"content": "hi"}, "finish_reason": "stop"}]},
                    {"choices": [], "usage": {"prompt_tokens": 2, "completion_tokens": 1}},
                    "[DONE]",
                ]
                return stream_response(payloads)
            return httpx.Response(
                200,
                json={
                    "choices": [{"message": {"content": "hi"}, "finish_reason": "stop"}],
                    "usage": {"prompt_tokens": 2, "completion_tokens": 1},
                },
            )
        assert request.url.host == "generativelanguage.googleapis.com"
        assert request.headers["x-goog-api-key"] == "test-only-key"
        assert "key" not in request.url.params
        assert body["generationConfig"] == {"maxOutputTokens": 16}
        payload = {
            "candidates": [{"content": {"parts": [{"text": "hi"}]}, "finishReason": "STOP"}],
            "usageMetadata": {"promptTokenCount": 2, "candidatesTokenCount": 1},
        }
        if request.url.params.get("alt") == "sse":
            assert request.url.path == "/v1beta/models/example:streamGenerateContent"
            return stream_response([payload])
        assert request.url.path == "/v1beta/models/example:generateContent"
        return httpx.Response(200, json=payload)

    async with httpx.AsyncClient(transport=httpx.MockTransport(upstream)) as client:
        adapter_type = OpenAIAdapter if engine == "openai" else GeminiAdapter
        adapter = adapter_type(client, ProviderSettings())
        result = await adapter.complete("example", KEY, REQUEST)
        assert (result.text, result.finish, result.usage) == (
            "hi",
            "stop",
            {UsageUnit.INPUT_TOKEN: 2, UsageUnit.OUTPUT_TOKEN: 1},
        )
        events = [event async for event in adapter.stream("example", KEY, REQUEST)]
        assert "".join(event.text for event in events) == "hi"
        assert any(event.finish == "stop" for event in events)
        assert events[-1].usage == result.usage


def stream_response(payloads: list[object]) -> httpx.Response:
    wire = "".join(
        f"data: {item if isinstance(item, str) else json.dumps(item)}\r\n\r\n" for item in payloads
    )
    return httpx.Response(200, text=wire, headers={"Content-Type": "text/event-stream"})


@pytest.mark.asyncio
@pytest.mark.parametrize("status", [302, 429])
async def test_error_body_and_redirect_are_ignored(status: int) -> None:
    def upstream(request: httpx.Request) -> httpx.Response:
        assert request.url.host == "api.openai.com"
        return httpx.Response(
            status,
            headers={"Location": "https://other.test"},
            text="test-only-key",
        )

    async with httpx.AsyncClient(transport=httpx.MockTransport(upstream)) as client:
        adapter = OpenAIAdapter(client, ProviderSettings())
        with pytest.raises(ProviderError, match=r"^(upstream_unavailable|rate_limited)$"):
            await adapter.complete("example", KEY, REQUEST)
        with pytest.raises(ProviderError, match=r"^invalid_request$"):
            await adapter.complete("../escape", KEY, REQUEST)


def test_credentials_are_provider_scoped() -> None:
    first = "projects/dialo-cloud/secrets/openai/versions/2"
    second = "projects/dialo-cloud/secrets/gemini/versions/3"
    settings = ProviderSettings(secret_references={"openai": first, "gemini": second})
    credentials = Credentials(settings, local=False)
    credentials.validate("openai", first)
    for value in (second, "../secret", first.replace("/2", "/latest"), "env:openai"):
        with pytest.raises(CredentialUnavailable):
            credentials.validate("openai", value)
    with pytest.raises(ValidationError):
        ProviderSettings.model_validate({"openai_base_url": "https://127.0.0.1/v1"})


def test_local_dotenv_and_unsafe_base_url(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.chdir(tmp_path)
    monkeypatch.setenv("DIALO_ENVIRONMENT", "local")
    monkeypatch.setenv("DIALO_DATABASE_URL", "postgresql://test@localhost/test")
    monkeypatch.delenv("OPENAI_API_KEY", raising=False)
    monkeypatch.delenv("OPENAI_BASE_URL", raising=False)
    (tmp_path / ".env").write_text(
        "OPENAI_API_KEY=test-only-key\nOPENAI_BASE_URL=https://api.openai.com/v1\n",
        encoding="ascii",
    )
    settings = load_settings().provider_settings()
    assert Credentials(settings, local=True).resolve("openai", "env:openai") == KEY
    assert "test-only-key" not in repr(settings)
    monkeypatch.setenv("OPENAI_BASE_URL", "https://example.test/test-only-key")
    with pytest.raises(ConfigurationError, match="OPENAI_BASE_URL") as exc:
        load_settings()
    assert "test-only-key" not in str(exc.value)


@pytest.mark.asyncio
async def test_openai_stream_requires_completion_marker() -> None:
    def upstream(_request: httpx.Request) -> httpx.Response:
        return stream_response(
            [{"choices": [{"delta": {"content": "hi"}, "finish_reason": "stop"}]}]
        )

    async with httpx.AsyncClient(transport=httpx.MockTransport(upstream)) as client:
        adapter = OpenAIAdapter(client, ProviderSettings())
        with pytest.raises(ProviderError, match=r"^stream_incomplete$"):
            _ = [event async for event in adapter.stream("example", KEY, REQUEST)]
