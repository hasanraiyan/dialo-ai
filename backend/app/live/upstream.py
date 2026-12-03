import logging
from collections.abc import AsyncIterator
from contextlib import AbstractAsyncContextManager, asynccontextmanager
from typing import Protocol

from pydantic import SecretStr
from websockets.asyncio.client import connect
from websockets.exceptions import ConnectionClosedOK, WebSocketException

from app.live.protocol import MAX_PROVIDER_FRAME, LiveError

GEMINI_LIVE_URL = (
    "wss://generativelanguage.googleapis.com/ws/"
    "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
)


class Socket(Protocol):
    async def send(self, message: str) -> None: ...
    async def recv(self) -> str | bytes: ...


class Connector(Protocol):
    def __call__(self, key: SecretStr) -> AbstractAsyncContextManager[Socket]: ...


class FixedEndpointConnect(connect):
    def process_redirect(self, exc: Exception) -> Exception:
        # A redirect may change the host that receives the provider credential.
        return exc


@asynccontextmanager
async def gemini_connection(key: SecretStr) -> AsyncIterator[Socket]:
    logger = logging.getLogger("app.live.transport")
    try:
        async with FixedEndpointConnect(
            GEMINI_LIVE_URL,
            additional_headers={"x-goog-api-key": key.get_secret_value()},
            proxy=None,
            compression=None,
            max_queue=1,
            max_size=MAX_PROVIDER_FRAME,
            open_timeout=6,
            close_timeout=2,
            ping_interval=15,
            ping_timeout=10,
            logger=logger,
        ) as socket:
            yield socket
    except ConnectionClosedOK:
        raise LiveError("provider_disconnected") from None
    except (WebSocketException, OSError, TimeoutError):
        raise LiveError("provider_unavailable") from None
