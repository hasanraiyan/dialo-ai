import json
import re
from abc import ABC, abstractmethod
from collections.abc import AsyncGenerator, AsyncIterator
from dataclasses import dataclass, field
from typing import Any, Literal, Protocol

import httpx
from pydantic import SecretStr

from app.catalogue.schemas import Capability, UsageUnit
from app.catalogue.secrets import ProviderSettings

_MODEL = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,159}")


@dataclass(frozen=True)
class Message:
    role: Literal["user", "assistant"]
    text: str


@dataclass(frozen=True)
class ChatRequest:
    messages: tuple[Message, ...]
    max_output_tokens: int
    system: str | None = None


@dataclass(frozen=True)
class ChatEvent:
    text: str = ""
    finish: Literal["stop", "length", "blocked", "other"] | None = None
    usage: dict[UsageUnit, int] | None = field(default=None)


class ProviderError(Exception):
    def __init__(self, code: str) -> None:
        self.code = code
        super().__init__(code)


class Adapter(Protocol):
    capabilities: frozenset[Capability]

    async def complete(self, model: str, key: SecretStr, request: ChatRequest) -> ChatEvent: ...

    def stream(
        self, model: str, key: SecretStr, request: ChatRequest
    ) -> AsyncGenerator[ChatEvent, None]: ...


def usage(payload: dict[str, Any], input_key: str, output_key: str) -> dict[UsageUnit, int] | None:
    counts = {}
    for unit, key in ((UsageUnit.INPUT_TOKEN, input_key), (UsageUnit.OUTPUT_TOKEN, output_key)):
        if key in payload:
            value = payload[key]
            if type(value) is not int or value < 0:
                raise ProviderError("invalid_response")
            counts[unit] = value
    return counts or None


def check_status(status: int) -> None:
    if 200 <= status < 300:
        return
    code = {
        400: "request_rejected",
        401: "credential_rejected",
        403: "credential_rejected",
        404: "model_unavailable",
        429: "rate_limited",
    }.get(status, "upstream_unavailable")
    raise ProviderError(code)


async def sse_data(response: httpx.Response) -> AsyncIterator[str]:
    if response.headers.get("content-type", "").split(";")[0].strip() != "text/event-stream":
        raise ProviderError("invalid_response")
    data: list[str] = []
    async for line in response.aiter_lines():
        if not line:
            if data:
                yield "\n".join(data)
                data.clear()
        elif line.startswith("data:"):
            data.append(line[5:].removeprefix(" "))


class HTTPChatAdapter(ABC):
    capabilities = frozenset({Capability.CHAT})
    requires_done_marker = False

    def __init__(self, client: httpx.AsyncClient) -> None:
        self.client = client

    @abstractmethod
    def build(
        self, model: str, key: SecretStr, request: ChatRequest, *, stream: bool
    ) -> httpx.Request: ...

    @abstractmethod
    def normalize(self, payload: dict[str, Any], *, stream: bool) -> ChatEvent: ...

    def parse(self, data: str, *, stream: bool) -> ChatEvent:
        try:
            payload = json.loads(data)
            if not isinstance(payload, dict):
                raise ValueError
            if "error" in payload:
                raise ProviderError("upstream_error")
            return self.normalize(payload, stream=stream)
        except (ValueError, TypeError, AttributeError, KeyError, IndexError):
            raise ProviderError("invalid_response") from None

    def request(
        self, model: str, key: SecretStr, request: ChatRequest, *, stream: bool
    ) -> httpx.Request:
        if not _MODEL.fullmatch(model) or request.max_output_tokens < 1 or not request.messages:
            raise ProviderError("invalid_request")
        return self.build(model, key, request, stream=stream)

    async def complete(self, model: str, key: SecretStr, request: ChatRequest) -> ChatEvent:
        try:
            response = await self.client.send(
                self.request(model, key, request, stream=False), follow_redirects=False
            )
            check_status(response.status_code)
            return self.parse(response.text, stream=False)
        except httpx.TimeoutException:
            raise ProviderError("upstream_timeout") from None
        except httpx.HTTPError:
            raise ProviderError("upstream_unavailable") from None

    async def stream(
        self, model: str, key: SecretStr, request: ChatRequest
    ) -> AsyncGenerator[ChatEvent, None]:
        finished = False
        try:
            response = await self.client.send(
                self.request(model, key, request, stream=True),
                stream=True,
                follow_redirects=False,
            )
            try:
                check_status(response.status_code)
                async for data in sse_data(response):
                    if data == "[DONE]" and self.requires_done_marker:
                        if finished:
                            return
                        break
                    event = self.parse(data, stream=True)
                    finished |= event.finish is not None
                    if event.text or event.finish or event.usage:
                        yield event
                if not finished or self.requires_done_marker:
                    raise ProviderError("stream_incomplete")
            finally:
                await response.aclose()
        except httpx.TimeoutException:
            raise ProviderError("upstream_timeout") from None
        except httpx.HTTPError:
            raise ProviderError("upstream_unavailable") from None


class OpenAIAdapter(HTTPChatAdapter):
    requires_done_marker = True

    def __init__(self, client: httpx.AsyncClient, settings: ProviderSettings) -> None:
        super().__init__(client)
        self.base_url = settings.openai_base_url

    def build(
        self, model: str, key: SecretStr, request: ChatRequest, *, stream: bool
    ) -> httpx.Request:
        messages = [{"role": msg.role, "content": msg.text} for msg in request.messages]
        if request.system:
            messages.insert(0, {"role": "system", "content": request.system})
        body = {
            "model": model,
            "messages": messages,
            "max_completion_tokens": request.max_output_tokens,
            "stream": stream,
        }
        if stream:
            body["stream_options"] = {"include_usage": True}
        return self.client.build_request(
            "POST",
            self.base_url + "/chat/completions",
            headers={"Authorization": f"Bearer {key.get_secret_value()}"},
            json=body,
        )

    def normalize(self, payload: dict[str, Any], *, stream: bool) -> ChatEvent:
        metrics = usage(payload.get("usage") or {}, "prompt_tokens", "completion_tokens")
        choices = payload["choices"]
        if stream and choices == [] and metrics:
            return ChatEvent(usage=metrics)
        choice = choices[0]
        text = choice["delta" if stream else "message"].get("content")
        if text is not None and not isinstance(text, str):
            raise ValueError
        finish = choice.get("finish_reason")
        reason: Literal["stop", "length", "blocked", "other"] | None = None
        if finish is not None:
            reasons: dict[str, Literal["stop", "length", "blocked", "other"]] = {
                "stop": "stop",
                "length": "length",
                "content_filter": "blocked",
            }
            reason = reasons.get(finish, "other")
        if not stream and reason is None:
            raise ValueError
        return ChatEvent(text or "", reason, metrics)


class GeminiAdapter(HTTPChatAdapter):
    def __init__(self, client: httpx.AsyncClient, settings: ProviderSettings) -> None:
        super().__init__(client)
        self.base_url = settings.gemini_base_url

    def build(
        self, model: str, key: SecretStr, request: ChatRequest, *, stream: bool
    ) -> httpx.Request:
        body = {
            "contents": [
                {
                    "role": "model" if msg.role == "assistant" else "user",
                    "parts": [{"text": msg.text}],
                }
                for msg in request.messages
            ],
            "generationConfig": {"maxOutputTokens": request.max_output_tokens},
        }
        if request.system:
            body["systemInstruction"] = {"parts": [{"text": request.system}]}
        method = "streamGenerateContent" if stream else "generateContent"
        return self.client.build_request(
            "POST",
            f"{self.base_url}/models/{model}:{method}",
            headers={"x-goog-api-key": key.get_secret_value()},
            params={"alt": "sse"} if stream else None,
            json=body,
        )

    def normalize(self, payload: dict[str, Any], *, stream: bool) -> ChatEvent:
        raw_usage = payload.get("usageMetadata") or {}
        metrics = usage(raw_usage, "promptTokenCount", "candidatesTokenCount")
        if "thoughtsTokenCount" in raw_usage:
            thoughts = raw_usage["thoughtsTokenCount"]
            if type(thoughts) is not int or thoughts < 0 or metrics is None:
                raise ValueError
            metrics[UsageUnit.OUTPUT_TOKEN] = metrics.get(UsageUnit.OUTPUT_TOKEN, 0) + thoughts
        candidates = payload.get("candidates")
        if not candidates:
            if (payload.get("promptFeedback") or {}).get("blockReason"):
                return ChatEvent(finish="blocked", usage=metrics)
            if stream and metrics:
                return ChatEvent(usage=metrics)
            raise ValueError
        candidate = candidates[0]
        parts = candidate.get("content", {}).get("parts", [])
        text = "".join(part.get("text", "") for part in parts if not part.get("thought"))
        finish = candidate.get("finishReason")
        reason: Literal["stop", "length", "blocked", "other"] | None = None
        if finish is not None:
            reasons: dict[str, Literal["stop", "length", "blocked", "other"]] = {
                "STOP": "stop",
                "MAX_TOKENS": "length",
                "SAFETY": "blocked",
                "RECITATION": "blocked",
                "BLOCKLIST": "blocked",
                "PROHIBITED_CONTENT": "blocked",
            }
            reason = reasons.get(finish, "other")
        if not stream and reason is None:
            raise ValueError
        return ChatEvent(text, reason, metrics)
