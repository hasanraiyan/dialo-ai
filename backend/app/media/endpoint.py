"""Validate and pin the destination of an outbound media connection."""

import asyncio
import ipaddress
import socket
from dataclasses import dataclass
from urllib.parse import urlsplit

from websockets.asyncio.client import ClientConnection, connect

from app.media.protocol import MAX_MESSAGE_BYTES

_NAT64_PREFIXES = tuple(map(ipaddress.ip_network, ("64:ff9b::/96", "64:ff9b:1::/48")))


@dataclass(frozen=True)
class Destination:
    url: str
    address: str


def _public_ip(address: str) -> bool:
    ip = ipaddress.ip_address(address)
    if isinstance(ip, ipaddress.IPv6Address):
        if ip.ipv4_mapped is not None:
            ip = ip.ipv4_mapped
        elif (
            ip.sixtofour is not None
            or ip.teredo is not None
            or any(ip in network for network in _NAT64_PREFIXES)
        ):
            return False
    return ip.is_global and not (ip.is_multicast or ip.is_reserved or ip.is_link_local)


async def resolve_destination(url: str) -> Destination:
    return await resolve_public_endpoint(url, scheme="wss")


async def resolve_public_endpoint(url: str, *, scheme: str) -> Destination:
    if len(url) > 2048 or any(ord(char) <= 32 or char == "\\" for char in url):
        raise ValueError("Invalid media endpoint URL")
    parsed = urlsplit(url)
    if (
        parsed.scheme != scheme
        or not parsed.hostname
        or parsed.username is not None
        or parsed.password is not None
        or parsed.fragment
        or parsed.port not in (None, 443)
    ):
        raise ValueError(f"Endpoints must use {scheme.upper()} on port 443")
    try:
        async with asyncio.timeout(3):
            answers = await asyncio.get_running_loop().getaddrinfo(
                parsed.hostname, 443, type=socket.SOCK_STREAM
            )
    except (OSError, TimeoutError):
        raise ValueError("Media endpoint hostname could not be resolved") from None
    addresses = [str(answer[4][0]) for answer in answers]
    if not addresses or any(not _public_ip(address) for address in addresses):
        raise ValueError("Media endpoint resolves to a restricted network")
    return Destination(url, addresses[0])


class PinnedConnect(connect):
    def process_redirect(self, exc: Exception) -> Exception:
        # Redirects must never bypass the pinned address or change the TLS hostname.
        return exc


async def connect_destination(destination: Destination) -> ClientConnection:
    return await PinnedConnect(
        destination.url,
        host=destination.address,
        port=443,
        proxy=None,
        compression=None,
        open_timeout=5,
        close_timeout=1,
        max_size=MAX_MESSAGE_BYTES,
        max_queue=10,
        write_limit=8192,
    )
