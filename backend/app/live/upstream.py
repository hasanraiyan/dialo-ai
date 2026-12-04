import asyncio
import ipaddress
import logging
import socket
from collections.abc import AsyncIterator
from contextlib import AbstractAsyncContextManager, asynccontextmanager
from typing import Protocol
from urllib.parse import urlsplit

from pydantic import SecretStr
from websockets.asyncio.client import connect
from websockets.exceptions import ConnectionClosedOK, InvalidStatus, WebSocketException

from app.catalogue.adapters import ProviderError
from app.catalogue.endpoints import normalize_endpoint, resolve_public
from app.live.protocol import MAX_PROVIDER_FRAME, LiveError


class Socket(Protocol):
    async def send(self, message: str) -> None: ...
    async def recv(self) -> str | bytes: ...


class Connector(Protocol):
    def __call__(self, url: str, key: SecretStr) -> AbstractAsyncContextManager[Socket]: ...


class FixedEndpointConnect(connect):
    def process_redirect(self, exc: Exception) -> Exception:
        # A redirect may change the host that receives the provider credential.
        return exc


@asynccontextmanager
async def gemini_connection(url: str, key: SecretStr) -> AsyncIterator[Socket]:
    logger = logging.getLogger("app.live.transport")
    connection: socket.socket | None = None
    try:
        url = normalize_endpoint(url, "wss")
        hostname = urlsplit(url).hostname
        if hostname is None:
            raise ValueError
        async with asyncio.timeout(5):
            addresses = await resolve_public(hostname)
            loop = asyncio.get_running_loop()
            for address in addresses[:4]:
                family = (
                    socket.AF_INET6
                    if ipaddress.ip_address(address).version == 6
                    else socket.AF_INET
                )
                connection = socket.socket(family, socket.SOCK_STREAM)
                connection.setblocking(False)
                try:
                    await loop.sock_connect(connection, (address, 443))
                    break
                except OSError:
                    connection.close()
                    connection = None
        if connection is None:
            raise OSError
        async with FixedEndpointConnect(
            url,
            sock=connection,
            server_hostname=hostname,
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
        ) as upstream:
            yield upstream
    except ConnectionClosedOK:
        raise LiveError("provider_disconnected") from None
    except InvalidStatus as error:
        code = {401: "credential_rejected", 403: "credential_rejected", 429: "rate_limited"}
        raise ProviderError(code.get(error.response.status_code, "upstream_unavailable")) from None
    except (WebSocketException, ValueError, OSError, TimeoutError):
        raise LiveError("provider_unavailable") from None
    finally:
        if connection is not None:
            connection.close()
