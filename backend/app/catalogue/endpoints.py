import asyncio
import ipaddress
import re
import socket
from urllib.parse import urlsplit, urlunsplit

import httpx

_HOST = re.compile(r"(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z0-9-]{1,63}")
_PATH = re.compile(r"(?:/[A-Za-z0-9._~-]+)*/?")
_RESERVED = tuple(
    ipaddress.ip_network(network)
    for network in (
        "192.0.0.0/24",
        "192.88.99.0/24",
        "100.64.0.0/10",
        "2001::/23",
        "2002::/16",
        "3fff::/20",
    )
)
_GLOBAL_UNICAST = ipaddress.ip_network("2000::/3")


def public_address(value: str) -> str:
    address = ipaddress.ip_address(value)
    if (
        not address.is_global
        or address.is_multicast
        or address.is_reserved
        or getattr(address, "scope_id", None)
        or getattr(address, "ipv4_mapped", None)
        or (address.version == 6 and address not in _GLOBAL_UNICAST)
        or any(address in network for network in _RESERVED)
    ):
        raise ValueError("Provider endpoints must resolve to public addresses.")
    return address.compressed


def normalize_endpoint(value: str, scheme: str) -> str:
    if not value.isascii() or any(ord(char) <= 32 for char in value) or "\\" in value:
        raise ValueError("Invalid provider endpoint.")
    url = urlsplit(value)
    host = url.hostname
    if (
        url.scheme != scheme
        or not host
        or url.netloc.lower() not in {host, host + ":443", f"[{host}]", f"[{host}]:443"}
        or "@" in url.netloc
        or url.port not in (None, 443)
        or "?" in value
        or "#" in value
        or not _PATH.fullmatch(url.path)
        or any(part in {".", ".."} for part in url.path.split("/"))
    ):
        raise ValueError("Invalid provider endpoint.")
    try:
        address = ipaddress.ip_address(host)
    except ValueError:
        if (
            not _HOST.fullmatch(host)
            or len(host) > 253
            or host.rsplit(".", 1)[-1].isdigit()
            or host.endswith((".localhost", ".local", ".internal", ".home.arpa"))
        ):
            raise ValueError("Invalid provider hostname.") from None
        authority = host
    else:
        host = public_address(host)
        authority = f"[{host}]" if address.version == 6 else host
    return urlunsplit((scheme, authority, url.path.rstrip("/"), "", ""))


async def resolve_public(host: str) -> tuple[str, ...]:
    try:
        literal = ipaddress.ip_address(host)
    except ValueError:
        async with asyncio.timeout(4):
            answers = await asyncio.get_running_loop().getaddrinfo(
                host, 443, type=socket.SOCK_STREAM, proto=socket.IPPROTO_TCP
            )
        if not answers or len(answers) > 64:
            raise ValueError("Provider hostname did not resolve.") from None
        return tuple(dict.fromkeys(public_address(str(answer[4][0])) for answer in answers))
    return (public_address(literal.compressed),)


class ProviderTransport(httpx.AsyncBaseTransport):
    """Dial a validated numeric address while verifying TLS against the configured host."""

    def __init__(self) -> None:
        self.transport = httpx.AsyncHTTPTransport(
            trust_env=False,
            http2=False,
            limits=httpx.Limits(max_connections=50, max_keepalive_connections=0),
        )

    async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
        origin = request.url
        if origin.scheme != "https" or origin.port not in (None, 443) or origin.userinfo:
            raise httpx.ConnectError("Invalid provider origin.")
        try:
            addresses = await resolve_public(origin.host)
        except (ValueError, OSError, TimeoutError):
            raise httpx.ConnectError("Provider destination unavailable.") from None
        # The HTTP/1.1 pool closes idle connections. A TCP/TLS connection error occurs
        # before any HTTP request bytes, so trying another validated IP is safe.
        for address in addresses[:4]:
            headers = request.headers.copy()
            headers["Host"] = origin.netloc.decode("ascii")
            headers["Accept-Encoding"] = "identity"
            headers["Connection"] = "close"
            pinned = httpx.Request(
                request.method,
                origin.copy_with(host=address),
                headers=headers,
                stream=request.stream,
                extensions={**request.extensions, "sni_hostname": origin.host},
            )
            try:
                response = await self.transport.handle_async_request(pinned)
            except (httpx.ConnectError, httpx.ConnectTimeout):
                continue
            if response.headers.get("content-encoding", "identity").lower() != "identity":
                await response.aclose()
                raise httpx.RemoteProtocolError("Unsupported provider response encoding.")
            return response
        raise httpx.ConnectError("Provider connection unavailable.")

    async def aclose(self) -> None:
        await self.transport.aclose()
