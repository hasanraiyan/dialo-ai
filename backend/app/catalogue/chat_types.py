from dataclasses import dataclass
from typing import Literal

from app.catalogue.schemas import UsageUnit

Role = Literal["system", "developer", "user", "assistant", "tool"]
Finish = Literal["stop", "length", "blocked", "tool_calls", "other"]


@dataclass(frozen=True)
class Image:
    mime: Literal["image/jpeg", "image/png"]
    base64: str


@dataclass(frozen=True)
class ToolDelta:
    index: int
    id: str | None = None
    name: str | None = None
    arguments: str | None = None


@dataclass(frozen=True)
class Tool:
    name: str
    description: str | None
    parameters: dict[str, object] | None


@dataclass(frozen=True)
class Message:
    role: Role
    text: str
    parts: tuple[str | Image, ...] = ()
    calls: tuple[ToolDelta, ...] = ()
    result_id: str | None = None


@dataclass(frozen=True)
class ChatRequest:
    messages: tuple[Message, ...]
    max_output_tokens: int
    system: str | None = None
    tools: tuple[Tool, ...] = ()
    response_format: dict[str, object] | None = None


@dataclass(frozen=True)
class ChatEvent:
    text: str = ""
    finish: Finish | None = None
    usage: dict[UsageUnit, int] | None = None
    tools: tuple[ToolDelta, ...] = ()
