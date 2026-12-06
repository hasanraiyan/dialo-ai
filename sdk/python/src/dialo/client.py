from __future__ import annotations

import asyncio
import math
from collections.abc import AsyncIterator, Iterator
from dataclasses import dataclass
from time import monotonic, sleep
from typing import Any, Literal, Required, Self, TypedDict, Unpack
from urllib.parse import quote, urlsplit
from uuid import uuid4

import httpx
from pydantic import TypeAdapter

from .models import Call, CallEvent, CallPage, Capabilities, Device, DeviceStatus, Sim

_RETRY_STATUSES = {429, 502, 503, 504}


class DialoApiError(Exception):
    def __init__(self, response: httpx.Response) -> None:
        self.status = response.status_code
        try:
            body = response.json()
        except ValueError:
            body = {}
        error = body.get("error") if isinstance(body, dict) else None
        detail = error if isinstance(error, dict) else {}
        self.code = detail.get("code")
        self.request_id = detail.get("request_id")
        super().__init__(
            detail.get("message") or f"Dialo API request failed (HTTP {self.status})"
        )


class DialoTimeoutError(TimeoutError):
    pass


def _positive(value: float, name: str) -> None:
    if not math.isfinite(value) or value <= 0:
        raise ValueError(f"{name} must be positive and finite")


def _settings(
    api_key: str, base_url: str, timeout: float, retries: int
) -> dict[str, Any]:
    parsed = urlsplit(base_url)
    if (
        not parsed.hostname
        or parsed.username is not None
        or parsed.password is not None
        or parsed.query
        or parsed.fragment
        or not (
            parsed.scheme == "https"
            or (
                parsed.scheme == "http"
                and parsed.hostname in {"localhost", "127.0.0.1", "::1"}
            )
        )
    ):
        raise ValueError("base_url must use HTTPS or loopback HTTP")
    _positive(timeout, "timeout")
    if not isinstance(retries, int) or not 0 <= retries <= 5:
        raise ValueError("max_retries must be between zero and five")
    if not api_key.strip():
        raise ValueError("api_key is required")
    return {
        "base_url": base_url.rstrip("/") + "/api/v1/",
        "headers": {"Authorization": f"Bearer {api_key}"},
        "timeout": timeout,
        "follow_redirects": False,
    }


def _retry_delay(response: httpx.Response | None, attempt: int) -> float:
    seconds = response.headers.get("Retry-After", "") if response is not None else ""
    return (
        min(int(seconds), 60)
        if seconds.isascii() and seconds.isdecimal() and len(seconds) <= 8
        else 0.1 * 2**attempt
    )


@dataclass(frozen=True)
class _Request:
    method: str
    path: str
    params: dict[str, str | int] | None = None
    body: dict[str, Any] | None = None
    key: str | None = None

    @property
    def can_retry(self) -> bool:
        return self.method == "GET" or self.key is not None

    def arguments(self) -> dict[str, Any]:
        return {
            "params": self.params,
            "json": self.body,
            "headers": {"Idempotency-Key": self.key} if self.key else None,
        }


class Agent(TypedDict, total=False):
    instructions: Required[str]
    language: str


class MediaConfig(TypedDict, total=False):
    url: Required[str]
    direction: Literal["bidirectional"]
    encoding: Literal["pcm_s16le"]
    sample_rate: Literal[16000]


class CreateOptions(TypedDict, total=False):
    mode: Literal["native", "managed_ai", "external_media"]
    sim_id: str | None
    agent: Agent | None
    media: MediaConfig | None
    if_busy: Literal["reject", "queue"]
    max_duration_seconds: int
    idempotency_key: str | None


def _create(
    to: str,
    device_id: str,
    *,
    mode: Literal["native", "managed_ai", "external_media"] = "native",
    sim_id: str | None = None,
    agent: Agent | None = None,
    media: MediaConfig | None = None,
    if_busy: Literal["reject", "queue"] = "reject",
    max_duration_seconds: int = 180,
    idempotency_key: str | None = None,
) -> _Request:
    key = str(uuid4()) if idempotency_key is None else idempotency_key
    if not key.strip() or len(key) > 128:
        raise ValueError("idempotency_key must contain 1 to 128 characters")
    body: dict[str, Any] = {
        "to": to,
        "device_id": device_id,
        "mode": mode,
        "sim_id": sim_id,
        "agent": agent,
        "if_busy": if_busy,
        "max_duration_seconds": max_duration_seconds,
    }
    if media is not None:
        body["media"] = media
    return _Request(
        "POST",
        "calls",
        body=body,
        key=key,
    )


def _path(resource: str, identifier: str, operation: str = "") -> str:
    if identifier in {"", ".", ".."}:
        raise ValueError("identifier is required")
    return f"{resource}/{quote(identifier, safe='')}{operation}"


def _read(path: str, **params: str | int | None) -> _Request:
    return _Request(
        "GET", path, {key: value for key, value in params.items() if value is not None}
    )


class Dialo:
    def __init__(
        self,
        *,
        api_key: str,
        base_url: str,
        timeout: float = 10,
        max_retries: int = 2,
        transport: httpx.BaseTransport | None = None,
    ) -> None:
        self._http = httpx.Client(
            **_settings(api_key, base_url, timeout, max_retries), transport=transport
        )
        self._retries = max_retries
        self.devices = _Devices(self)
        self.calls = _Calls(self)

    def __enter__(self) -> Self:
        return self

    def __exit__(self, *_: object) -> None:
        self.close()

    def close(self) -> None:
        self._http.close()

    def _request(self, request: _Request, *, deadline: float | None = None) -> Any:
        retries = self._retries if request.can_retry else 0
        for attempt in range(retries + 1):
            response = None
            options = request.arguments()
            if deadline is not None:
                remaining = deadline - monotonic()
                if remaining <= 0:
                    raise DialoTimeoutError("Timed out waiting for the call")
                options["timeout"] = min(
                    remaining, self._http.timeout.read or remaining
                )
            try:
                response = self._http.request(request.method, request.path, **options)
            except httpx.TransportError as exc:
                if attempt == retries:
                    if isinstance(exc, httpx.TimeoutException):
                        raise DialoTimeoutError("Dialo API request timed out") from exc
                    raise
            if response is not None:
                if response.is_success:
                    return response.json()
                if attempt == retries or response.status_code not in _RETRY_STATUSES:
                    raise DialoApiError(response)
            pause = _retry_delay(response, attempt)
            sleep(
                min(pause, max(0, deadline - monotonic()))
                if deadline is not None
                else pause
            )


class AsyncDialo:
    def __init__(
        self,
        *,
        api_key: str,
        base_url: str,
        timeout: float = 10,
        max_retries: int = 2,
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self._http = httpx.AsyncClient(
            **_settings(api_key, base_url, timeout, max_retries), transport=transport
        )
        self._retries = max_retries
        self.devices = _AsyncDevices(self)
        self.calls = _AsyncCalls(self)

    async def __aenter__(self) -> Self:
        return self

    async def __aexit__(self, *_: object) -> None:
        await self.aclose()

    async def aclose(self) -> None:
        await self._http.aclose()

    async def _request(self, request: _Request) -> Any:
        retries = self._retries if request.can_retry else 0
        for attempt in range(retries + 1):
            response = None
            try:
                response = await self._http.request(
                    request.method, request.path, **request.arguments()
                )
            except httpx.TransportError as exc:
                if attempt == retries:
                    if isinstance(exc, httpx.TimeoutException):
                        raise DialoTimeoutError("Dialo API request timed out") from exc
                    raise
            if response is not None:
                if response.is_success:
                    return response.json()
                if attempt == retries or response.status_code not in _RETRY_STATUSES:
                    raise DialoApiError(response)
            await asyncio.sleep(_retry_delay(response, attempt))


_devices = TypeAdapter(list[Device])
_sims = TypeAdapter(list[Sim])
_events = TypeAdapter(list[CallEvent])


class _Devices:
    def __init__(self, client: Dialo) -> None:
        self._client = client

    def list(self) -> list[Device]:
        return _devices.validate_python(self._client._request(_read("devices")))

    def get(self, device_id: str) -> Device:
        return Device.model_validate(
            self._client._request(_read(_path("devices", device_id)))
        )

    def status(self, device_id: str) -> DeviceStatus:
        return DeviceStatus.model_validate(
            self._client._request(_read(_path("devices", device_id, "/status")))
        )

    def capabilities(self, device_id: str) -> Capabilities:
        return Capabilities.model_validate(
            self._client._request(_read(_path("devices", device_id, "/capabilities")))
        )

    def sims(self, device_id: str) -> list[Sim]:
        return _sims.validate_python(
            self._client._request(_read(_path("devices", device_id, "/sims")))
        )


class _Calls:
    def __init__(self, client: Dialo) -> None:
        self._client = client

    def get(self, call_id: str) -> Call:
        return Call.model_validate(
            self._client._request(_read(_path("calls", call_id)))
        )

    def list(self, *, limit: int | None = None, before: str | None = None) -> CallPage:
        return CallPage.model_validate(
            self._client._request(_read("calls", limit=limit, before=before))
        )

    def events(
        self, call_id: str, *, limit: int | None = None, after: str | None = None
    ) -> list[CallEvent]:
        return _events.validate_python(
            self._client._request(
                _read(_path("calls", call_id, "/events"), limit=limit, after=after)
            )
        )

    def cancel(self, call_id: str) -> Call:
        return Call.model_validate(
            self._client._request(_Request("POST", _path("calls", call_id, "/cancel")))
        )

    def hangup(self, call_id: str) -> Call:
        return Call.model_validate(
            self._client._request(_Request("POST", _path("calls", call_id, "/hangup")))
        )

    def play(self, call_id: str, *, url: str) -> Call:
        return Call.model_validate(
            self._client._request(
                _Request("POST", _path("calls", call_id, "/play"), body={"url": url})
            )
        )

    def create(self, to: str, device_id: str, **options: Unpack[CreateOptions]) -> Call:
        return Call.model_validate(
            self._client._request(_create(to, device_id, **options))
        )

    def iterate(self, *, limit: int | None = None) -> Iterator[Call]:
        before: str | None = None
        while True:
            page = self.list(limit=limit, before=before)
            for call in page.calls:
                yield call
            if page.next_cursor is None or page.next_cursor == before:
                return
            before = page.next_cursor

    def wait(
        self, call_id: str, *, timeout: float = 300, poll_interval: float = 1
    ) -> Call:
        _positive(timeout, "timeout")
        _positive(poll_interval, "poll_interval")
        deadline = monotonic() + timeout
        while True:
            call = Call.model_validate(
                self._client._request(_read(_path("calls", call_id)), deadline=deadline)
            )
            if call.terminal:
                return call
            sleep(min(poll_interval, max(0, deadline - monotonic())))


class _AsyncDevices:
    def __init__(self, client: AsyncDialo) -> None:
        self._client = client

    async def list(self) -> list[Device]:
        return _devices.validate_python(await self._client._request(_read("devices")))

    async def get(self, device_id: str) -> Device:
        return Device.model_validate(
            await self._client._request(_read(_path("devices", device_id)))
        )

    async def status(self, device_id: str) -> DeviceStatus:
        return DeviceStatus.model_validate(
            await self._client._request(_read(_path("devices", device_id, "/status")))
        )

    async def capabilities(self, device_id: str) -> Capabilities:
        return Capabilities.model_validate(
            await self._client._request(
                _read(_path("devices", device_id, "/capabilities"))
            )
        )

    async def sims(self, device_id: str) -> list[Sim]:
        return _sims.validate_python(
            await self._client._request(_read(_path("devices", device_id, "/sims")))
        )


class _AsyncCalls:
    def __init__(self, client: AsyncDialo) -> None:
        self._client = client

    async def get(self, call_id: str) -> Call:
        return Call.model_validate(
            await self._client._request(_read(_path("calls", call_id)))
        )

    async def list(
        self, *, limit: int | None = None, before: str | None = None
    ) -> CallPage:
        return CallPage.model_validate(
            await self._client._request(_read("calls", limit=limit, before=before))
        )

    async def events(
        self, call_id: str, *, limit: int | None = None, after: str | None = None
    ) -> list[CallEvent]:
        return _events.validate_python(
            await self._client._request(
                _read(_path("calls", call_id, "/events"), limit=limit, after=after)
            )
        )

    async def cancel(self, call_id: str) -> Call:
        return Call.model_validate(
            await self._client._request(
                _Request("POST", _path("calls", call_id, "/cancel"))
            )
        )

    async def hangup(self, call_id: str) -> Call:
        return Call.model_validate(
            await self._client._request(
                _Request("POST", _path("calls", call_id, "/hangup"))
            )
        )

    async def play(self, call_id: str, *, url: str) -> Call:
        return Call.model_validate(
            await self._client._request(
                _Request("POST", _path("calls", call_id, "/play"), body={"url": url})
            )
        )

    async def create(
        self, to: str, device_id: str, **options: Unpack[CreateOptions]
    ) -> Call:
        return Call.model_validate(
            await self._client._request(_create(to, device_id, **options))
        )

    async def iterate(self, *, limit: int | None = None) -> AsyncIterator[Call]:
        before: str | None = None
        while True:
            page = await self.list(limit=limit, before=before)
            for call in page.calls:
                yield call
            if page.next_cursor is None or page.next_cursor == before:
                return
            before = page.next_cursor

    async def wait(
        self, call_id: str, *, timeout: float = 300, poll_interval: float = 1
    ) -> Call:
        _positive(timeout, "timeout")
        _positive(poll_interval, "poll_interval")
        try:
            async with asyncio.timeout(timeout):
                while True:
                    call = await self.get(call_id)
                    if call.terminal:
                        return call
                    await asyncio.sleep(poll_interval)
        except DialoTimeoutError:
            raise
        except TimeoutError as exc:
            raise DialoTimeoutError("Timed out waiting for the call") from exc
