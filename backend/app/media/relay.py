"""Connect one authenticated device audio socket to a developer WSS socket."""

import asyncio
from base64 import b64decode, b64encode
from contextlib import suppress

from starlette.websockets import WebSocket
from websockets.asyncio.client import ClientConnection
from websockets.exceptions import ConnectionClosed

from app.media.protocol import (
    PCM_FRAME_BYTES,
    PCM_FRAME_DURATION_MS,
    Clear,
    Connected,
    Media,
    Start,
    Stop,
    StreamError,
    parse_inbound,
)


async def relay(
    device: WebSocket,
    external: ClientConnection,
    *,
    call_id: str,
    stream_id: str,
) -> None:
    """Relay bounded frames for the lifetime of the media sockets."""
    await external.send(Connected(stream_id=stream_id).model_dump_json())
    await external.send(Start(stream_id=stream_id, call_id=call_id).model_dump_json())

    async def capture() -> None:
        sequence = 0
        while True:
            message = await device.receive()
            if message["type"] == "websocket.disconnect":
                stopped = Stop(stream_id=stream_id, reason="ended").model_dump_json()
                with suppress(ConnectionClosed, TimeoutError):
                    async with asyncio.timeout(2):
                        await external.send(stopped)
                return
            pcm = message.get("bytes")
            if pcm is None or len(pcm) != PCM_FRAME_BYTES:
                raise ValueError("Invalid device audio frame")
            event = Media(
                stream_id=stream_id,
                sequence=sequence,
                timestamp_ms=sequence * PCM_FRAME_DURATION_MS,
                payload=b64encode(pcm).decode("ascii"),
            )
            async with asyncio.timeout(2):
                await external.send(event.model_dump_json())
            sequence += 1

    async def playback() -> None:
        last_sequence = -1
        async for message in external:
            if not isinstance(message, str):
                raise ValueError("Expected a JSON media message")
            event = parse_inbound(message, stream_id)
            async with asyncio.timeout(2):
                if isinstance(event, Media):
                    if event.sequence <= last_sequence:
                        continue
                    last_sequence = event.sequence
                    await device.send_bytes(b64decode(event.payload, validate=True))
                elif isinstance(event, Clear):
                    await device.send_text("clear")
                elif isinstance(event, (Stop, StreamError)):
                    return

    tasks = (asyncio.create_task(capture()), asyncio.create_task(playback()))
    try:
        done, _ = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
        for task in done:
            task.result()
    finally:
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)
