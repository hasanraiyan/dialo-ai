import base64
import binascii
import json
from typing import Annotated, Literal, Self

from pydantic import BaseModel, ConfigDict, Field, JsonValue, StringConstraints, model_validator

from app.catalogue.chat_types import ChatRequest, Image, Message, Role, Tool, ToolDelta
from app.catalogue.schemas import PublicID

MAX_BODY_BYTES = 4 * 1024 * 1024
MAX_IMAGE_BYTES = 2 * 1024 * 1024
MAX_IMAGES = 4
MAX_PIXELS = 2048
MAX_TEXT_BYTES = 128 * 1024

ToolName = Annotated[str, StringConstraints(pattern=r"^[A-Za-z_][A-Za-z0-9_-]{0,63}$")]
CallID = Annotated[str, StringConstraints(pattern=r"^[A-Za-z0-9_.:-]{1,12000}$")]


class Input(BaseModel):
    model_config = ConfigDict(extra="forbid", hide_input_in_errors=True)


class TextPart(Input):
    type: Literal["text"]
    text: str


class ImageURL(Input):
    url: str
    detail: Literal["auto"] = "auto"


class ImagePart(Input):
    type: Literal["image_url"]
    image_url: ImageURL


Part = Annotated[TextPart | ImagePart, Field(discriminator="type")]


class FunctionCall(Input):
    name: ToolName
    arguments: str = Field(max_length=32_768)

    @model_validator(mode="after")
    def valid_arguments(self) -> Self:
        if not isinstance(json.loads(self.arguments), dict):
            raise ValueError("Tool arguments must be a JSON object.")
        return self


class ToolCall(Input):
    id: CallID
    type: Literal["function"]
    function: FunctionCall


class FunctionDefinition(Input):
    name: ToolName
    description: str | None = Field(default=None, max_length=2048)
    parameters: dict[str, JsonValue] | None = None

    @model_validator(mode="after")
    def object_parameters(self) -> Self:
        if self.parameters is not None and self.parameters.get("type") != "object":
            raise ValueError("Tool parameters must use an object schema.")
        return self


class ToolDefinition(Input):
    type: Literal["function"]
    function: FunctionDefinition


class Turn(Input):
    role: Role
    content: str | list[Part] | None = None
    tool_calls: list[ToolCall] = Field(default_factory=list, max_length=16)
    tool_call_id: CallID | None = None

    @model_validator(mode="after")
    def correct_shape(self) -> Self:
        if self.role == "tool":
            if not self.tool_call_id or not isinstance(self.content, str) or self.tool_calls:
                raise ValueError("A tool result needs its call ID and a text result.")
        elif self.tool_call_id is not None:
            raise ValueError("Unexpected tool result ID.")
        elif self.role == "assistant":
            if isinstance(self.content, list) or (self.content is None and not self.tool_calls):
                raise ValueError("Invalid assistant message.")
        elif self.tool_calls or self.content is None or self.content == "":
            raise ValueError("Invalid message.")
        elif isinstance(self.content, list) and (
            self.role != "user" or not 1 <= len(self.content) <= 16
        ):
            raise ValueError("Invalid multimodal content.")
        return self


class StreamOptions(Input):
    include_usage: bool = False


class OutputSchema(Input):
    name: ToolName
    description: str | None = Field(default=None, max_length=500)
    schema_definition: dict[str, JsonValue] = Field(alias="schema", min_length=1, max_length=128)
    strict: bool = True


class OutputFormat(Input):
    type: Literal["json_object", "json_schema"]
    json_schema: OutputSchema | None = None

    @model_validator(mode="after")
    def validate_format(self) -> Self:
        if (self.type == "json_schema") != (self.json_schema is not None):
            raise ValueError("A schema is required for JSON Schema output.")
        return self


class Completion(Input):
    model: PublicID
    messages: list[Turn] = Field(min_length=1, max_length=96)
    stream: bool = False
    max_completion_tokens: int | None = Field(default=None, strict=True, gt=0, le=16384)
    max_tokens: int | None = Field(default=None, strict=True, gt=0, le=16384)
    tools: list[ToolDefinition] = Field(default_factory=list, max_length=32)
    stream_options: StreamOptions | None = None
    response_format: OutputFormat | None = None

    @model_validator(mode="after")
    def valid_history(self) -> Self:
        if self.max_tokens is not None and self.max_completion_tokens is not None:
            raise ValueError("Specify one output token limit.")
        if self.stream_options is not None and not self.stream:
            raise ValueError("Stream options require streaming.")
        tool_names = [tool.function.name for tool in self.tools]
        if len(set(tool_names)) != len(tool_names):
            raise ValueError("Duplicate tool definitions.")
        if not any(turn.role == "user" for turn in self.messages):
            raise ValueError("A user message is required.")
        pending: set[str] = set()
        seen: set[str] = set()
        past_instruction = False
        for turn in self.messages:
            if turn.role == "tool":
                if turn.tool_call_id not in pending:
                    raise ValueError("Tool result does not match a pending proposal.")
                pending.remove(turn.tool_call_id)
                continue
            if pending:
                raise ValueError("Supply every tool result before the next turn.")
            if turn.role in {"system", "developer"} and past_instruction:
                raise ValueError("Instructions must precede conversation turns.")
            past_instruction |= turn.role not in {"system", "developer"}
            for call in turn.tool_calls:
                if call.id in seen:
                    raise ValueError("Duplicate tool call ID.")
                pending.add(call.id)
                seen.add(call.id)
        if pending:
            raise ValueError("Supply the pending tool results.")
        return self

    def normalize(self, max_output: int) -> tuple[ChatRequest, int, int]:
        turns: list[Message] = []
        image_count = 0
        # Byte length bounds tokens for text, with extra headroom for message framing.
        input_bound = 32
        text_size = 0
        for item in self.messages:
            text = item.content if isinstance(item.content, str) else ""
            parts: list[str | Image] = []
            if isinstance(item.content, list):
                for part in item.content:
                    if isinstance(part, ImagePart):
                        image_count += 1
                        if image_count > MAX_IMAGES:
                            raise ValueError("Too many images.")
                        parts.append(parse_image(part.image_url.url))
                    else:
                        parts.append(part.text)
                        text_size += len(part.text.encode("utf-8"))
            text_size += len(text.encode("utf-8"))
            text_size += len((item.tool_call_id or "").encode("utf-8"))
            for call in item.tool_calls:
                text_size += len(call.model_dump_json().encode("utf-8"))
            input_bound += 64 + 32 * (len(parts) + len(item.tool_calls))
            turns.append(
                Message(
                    item.role,
                    text,
                    tuple(parts),
                    tuple(
                        ToolDelta(i, call.id, call.function.name, call.function.arguments)
                        for i, call in enumerate(item.tool_calls)
                    ),
                    item.tool_call_id,
                )
            )
        tools = tuple(
            Tool(
                t.function.name,
                t.function.description,
                dict(t.function.parameters) if t.function.parameters is not None else None,
            )
            for t in self.tools
        )
        text_size += sum(len(t.model_dump_json().encode("utf-8")) for t in self.tools)
        response_format = None
        if self.response_format is not None:
            response_format = self.response_format.model_dump(by_alias=True, exclude_none=True)
            text_size += len(self.response_format.model_dump_json(by_alias=True).encode("utf-8"))
        if text_size > MAX_TEXT_BYTES:
            raise ValueError("Text or tool schema limit exceeded.")
        input_bound += text_size + len(tools) * 64
        return (
            ChatRequest(tuple(turns), max_output, tools=tools, response_format=response_format),
            input_bound,
            image_count,
        )


def parse_image(url: str) -> Image:
    prefix, separator, encoded = url.partition(",")
    if not separator or len(encoded) > 4 * ((MAX_IMAGE_BYTES + 2) // 3):
        raise ValueError("Image size or format is unsupported.")
    if prefix == "data:image/jpeg;base64":
        mime: Literal["image/jpeg", "image/png"] = "image/jpeg"
    elif prefix == "data:image/png;base64":
        mime = "image/png"
    else:
        raise ValueError("Use an inline JPEG or PNG image.")
    try:
        data = base64.b64decode(encoded, validate=True)
    except (binascii.Error, ValueError):
        raise ValueError("Invalid inline image.") from None
    if not data or len(data) > MAX_IMAGE_BYTES:
        raise ValueError("Image size or format is unsupported.")
    if mime == "image/png":
        if not data.startswith(b"\x89PNG\r\n\x1a\n\x00\x00\x00\x0dIHDR") or len(data) < 33:
            raise ValueError("Invalid PNG header.")
        size = int.from_bytes(data[16:20]), int.from_bytes(data[20:24])
    else:
        size = jpeg_size(data)
    if any(not 1 <= dimension <= MAX_PIXELS for dimension in size):
        raise ValueError("Image dimensions exceed the supported range.")
    return Image(mime, encoded)


def jpeg_size(data: bytes) -> tuple[int, int]:
    if not data.startswith(b"\xff\xd8"):
        raise ValueError("Invalid JPEG header.")
    offset = 2
    while offset + 4 <= len(data) and data[offset] == 0xFF:
        offset += 1
        marker = data[offset]
        if marker == 0xFF:
            continue
        if marker in {0xDA, 0xD9, 0, 0xD8}:
            break
        size = int.from_bytes(data[offset + 1 : offset + 3])
        if size < 2 or offset + 1 + size > len(data):
            break
        if marker in {0xC0, 0xC1, 0xC2} and size >= 8:
            return int.from_bytes(data[offset + 4 : offset + 6]), int.from_bytes(
                data[offset + 6 : offset + 8]
            )
        offset += size + 1
    raise ValueError("Invalid JPEG dimensions.")
