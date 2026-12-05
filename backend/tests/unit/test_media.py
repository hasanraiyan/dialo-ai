import asyncio
import socket
from base64 import b64encode
from typing import cast
from unittest.mock import AsyncMock

import pytest
from starlette.websockets import WebSocket
from websockets.asyncio.client import connect
from websockets.asyncio.server import serve

from app.media.endpoint import resolve_destination
from app.media.protocol import PCM_FRAME_BYTES, Clear, Media, Stop, parse_inbound
from app.media.relay import relay


@pytest.mark.asyncio
async def test_endpoint_pins_public_dns_and_rejects_private_answers(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    loop = asyncio.get_running_loop()
    lookup = AsyncMock(return_value=[(socket.AF_INET, 1, 6, "", ("8.8.8.8", 443))])
    monkeypatch.setattr(loop, "getaddrinfo", lookup)

    endpoint = await resolve_destination("wss://media.example.com/dialo")
    assert endpoint.address == "8.8.8.8"
    assert endpoint.url == "wss://media.example.com/dialo"
    lookup.return_value.append((socket.AF_INET, 1, 6, "", ("127.0.0.1", 443)))
    with pytest.raises(ValueError, match="restricted network"):
        await resolve_destination("wss://media.example.com/dialo")

    lookup.reset_mock()
    for url in ("ws://media.example.com", "wss://name@media.example.com", "wss://host:9443"):
        with pytest.raises(ValueError):
            await resolve_destination(url)
    lookup.assert_not_awaited()


def test_protocol_rejects_wrong_stream_and_payload() -> None:
    frame = Media(
        stream_id="one",
        sequence=0,
        timestamp_ms=20,
        payload=b64encode(bytes(PCM_FRAME_BYTES)).decode(),
    )
    assert parse_inbound(frame.model_dump_json(), "one") == frame
    with pytest.raises(ValueError, match="does not match"):
        parse_inbound(frame.model_dump_json(), "two")
    with pytest.raises(ValueError):
        parse_inbound(
            frame.model_copy(update={"payload": "A" * len(frame.payload)}).model_dump_json(), "one"
        )
    with pytest.raises(ValueError):
        parse_inbound(" " * 2049, "one")


@pytest.mark.asyncio
async def test_relay_moves_audio_both_ways_and_forwards_clear() -> None:
    captured = b"\x11" * PCM_FRAME_BYTES
    injected = b"\x22" * PCM_FRAME_BYTES
    incoming: asyncio.Queue[dict[str, object]] = asyncio.Queue()
    outgoing: asyncio.Queue[bytes | str] = asyncio.Queue()

    class DeviceSocket:
        receive = incoming.get
        send_bytes = outgoing.put
        send_text = outgoing.put

    async def handler(connection):
        assert '"event":"connected"' in await connection.recv()
        assert '"event":"start"' in await connection.recv()
        capture = parse_inbound(await connection.recv(), "stream")
        assert isinstance(capture, Media)
        assert capture.payload == b64encode(captured).decode()
        packet = Media(
            stream_id="stream",
            sequence=0,
            timestamp_ms=0,
            payload=b64encode(injected).decode(),
        ).model_dump_json()
        await connection.send(packet)
        await connection.send(packet)  # A duplicate must not be played.
        await connection.send(Clear(stream_id="stream").model_dump_json())
        await connection.send(Stop(stream_id="stream", reason="remote_stop").model_dump_json())

    await incoming.put({"type": "websocket.receive", "bytes": captured})
    async with asyncio.timeout(5), serve(handler, "127.0.0.1", 0) as endpoint:
        port = endpoint.sockets[0].getsockname()[1]
        async with connect(f"ws://127.0.0.1:{port}") as connection:
            await relay(
                cast(WebSocket, DeviceSocket()), connection, call_id="call", stream_id="stream"
            )

    assert outgoing.get_nowait() == injected
    assert outgoing.get_nowait() == "clear"
    assert outgoing.empty()
