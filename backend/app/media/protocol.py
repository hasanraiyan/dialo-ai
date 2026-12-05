"""Wire format for one Dialo bidirectional media stream."""

from base64 import b64decode
from binascii import Error
from typing import Annotated, Literal

from pydantic import BaseModel, ConfigDict, Field, TypeAdapter, field_validator

VERSION: Literal[1] = 1
PCM_SAMPLE_RATE: Literal[16000] = 16_000
PCM_FRAME_DURATION_MS: Literal[20] = 20
PCM_FRAME_BYTES = PCM_SAMPLE_RATE * PCM_FRAME_DURATION_MS // 1000 * 2
BASE64_FRAME_SIZE = (PCM_FRAME_BYTES + 2) // 3 * 4
MAX_MESSAGE_BYTES = 2048


class Message(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)

    stream_id: str = Field(min_length=1, max_length=64)


class Connected(Message):
    event: Literal["connected"] = "connected"
    version: Literal[1] = VERSION


class Start(Message):
    event: Literal["start"] = "start"
    call_id: str = Field(min_length=1, max_length=64)
    encoding: Literal["pcm_s16le"] = "pcm_s16le"
    channels: Literal[1] = 1
    sample_rate: Literal[16000] = PCM_SAMPLE_RATE
    frame_duration_ms: Literal[20] = PCM_FRAME_DURATION_MS


class Media(Message):
    event: Literal["media"] = "media"
    sequence: int = Field(ge=0, le=2**53 - 1)
    timestamp_ms: int = Field(ge=0, le=2**53 - 1)
    payload: str = Field(min_length=BASE64_FRAME_SIZE, max_length=BASE64_FRAME_SIZE)

    @field_validator("payload")
    @classmethod
    def validate_pcm(cls, payload: str) -> str:
        try:
            pcm = b64decode(payload, validate=True)
        except (Error, ValueError):
            raise ValueError("Invalid base64-encoded PCM") from None
        if len(pcm) != PCM_FRAME_BYTES:
            raise ValueError("Expected one 20 ms PCM frame")
        return payload


class Clear(Message):
    event: Literal["clear"] = "clear"


class Stop(Message):
    event: Literal["stop"] = "stop"
    reason: Literal["ended", "remote_stop", "transport_lost", "takeover"]


class StreamError(Message):
    event: Literal["error"] = "error"
    code: Literal["invalid_message", "stream_mismatch", "audio_unavailable", "backpressure"]


Inbound = Annotated[Media | Clear | Stop | StreamError, Field(discriminator="event")]
InboundAdapter: TypeAdapter[Inbound] = TypeAdapter(Inbound)


def parse_inbound(message: str, stream_id: str) -> Inbound:
    if len(message) > MAX_MESSAGE_BYTES or len(message.encode()) > MAX_MESSAGE_BYTES:
        raise ValueError("Media message is too large")
    event = InboundAdapter.validate_json(message)
    if event.stream_id != stream_id:
        raise ValueError("Media message does not match the active stream")
    return event
