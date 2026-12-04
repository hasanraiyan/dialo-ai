import json

import httpx
import pytest
from pydantic import SecretStr

from app.catalogue.adapters import (
    ChatRequest,
    GeminiAdapter,
    Message,
    OpenAIAdapter,
    OpenAICompatibleAdapter,
    ProviderError,
)
from app.catalogue.schemas import UsageUnit

REQUEST = ChatRequest((Message("user", "Hi"),), 16)
KEY = SecretStr("test-only-key")


@pytest.mark.asyncio
@pytest.mark.parametrize("engine", ["openai", "gemini"])
async def test_provider_http_contract(engine: str) -> None:
    def upstream(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        if engine == "openai":
            assert request.url.host == "openai.example.test"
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
        assert request.url.host == "gemini.example.test"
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
        base = (
            "https://openai.example.test/v1"
            if engine == "openai"
            else "https://gemini.example.test/v1beta"
        )
        adapter = adapter_type(client, base)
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
        assert request.url.host == "openai.example.test"
        return httpx.Response(
            status,
            headers={"Location": "https://other.test"},
            text="test-only-key",
        )

    async with httpx.AsyncClient(transport=httpx.MockTransport(upstream)) as client:
        adapter = OpenAIAdapter(client, "https://openai.example.test/v1")
        with pytest.raises(ProviderError, match=r"^(upstream_unavailable|rate_limited)$"):
            await adapter.complete("example", KEY, REQUEST)
        with pytest.raises(ProviderError, match=r"^invalid_request$"):
            await adapter.complete("../escape", KEY, REQUEST)


@pytest.mark.asyncio
async def test_openai_stream_requires_completion_marker() -> None:
    def upstream(_request: httpx.Request) -> httpx.Response:
        return stream_response(
            [{"choices": [{"delta": {"content": "hi"}, "finish_reason": "stop"}]}]
        )

    async with httpx.AsyncClient(transport=httpx.MockTransport(upstream)) as client:
        adapter = OpenAIAdapter(client, "https://openai.example.test/v1")
        with pytest.raises(ProviderError, match=r"^stream_incomplete$"):
            _ = [event async for event in adapter.stream("example", KEY, REQUEST)]


@pytest.mark.asyncio
async def test_compatible_chat_uses_instance_prefix_and_structured_output() -> None:
    def upstream(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        assert request.url.path == "/provider/prefix/v1/chat/completions"
        assert body["model"] == "catalog/model:free"
        assert body["max_tokens"] == 16
        assert body["response_format"] == {"type": "json_object"}
        return httpx.Response(
            200,
            json={
                "choices": [{"message": {"content": "{}"}, "finish_reason": "stop"}],
                "usage": {"prompt_tokens": 2, "completion_tokens": 1},
            },
        )

    async with httpx.AsyncClient(transport=httpx.MockTransport(upstream)) as client:
        adapter = OpenAICompatibleAdapter(
            client, "https://compatible.example.test/provider/prefix/v1"
        )
        request = ChatRequest(REQUEST.messages, 16, response_format={"type": "json_object"})
        assert (await adapter.complete("catalog/model:free", KEY, request)).text == "{}"


@pytest.mark.asyncio
async def test_split_credential_reflection_is_blocked_in_stream() -> None:
    def upstream(request: httpx.Request) -> httpx.Response:
        return stream_response(
            [
                {"choices": [{"delta": {"content": "safe test-only-"}}]},
                {"choices": [{"delta": {"content": "key"}, "finish_reason": "stop"}]},
                "[DONE]",
            ]
        )

    seen = []
    async with httpx.AsyncClient(transport=httpx.MockTransport(upstream)) as client:
        adapter = OpenAIAdapter(client, "https://openai.example.test/v1")
        with pytest.raises(ProviderError, match="invalid_response"):
            async for event in adapter.stream("example", KEY, REQUEST):
                seen.append(event.text)
    assert seen == ["safe "]
