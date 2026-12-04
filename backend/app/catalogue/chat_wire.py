import base64
import binascii
import json
import re
from typing import Any

from app.catalogue.chat_types import ChatRequest, Image, Message, Tool, ToolDelta
from app.core.identifiers import new_uuid7

_GEMINI_PREFIX = "dialo_g_"
_ID = re.compile(r"[A-Za-z0-9_.:-]{1,12000}")


def openai_turn(turn: Message) -> dict[str, object]:
    content: object = turn.text
    if turn.parts:
        content = [
            {"type": "text", "text": part}
            if isinstance(part, str)
            else {
                "type": "image_url",
                "image_url": {"url": f"data:{part.mime};base64,{part.base64}"},
            }
            for part in turn.parts
        ]
    if turn.calls:
        return {
            "role": turn.role,
            "content": content or None,
            "tool_calls": [openai_call(call) for call in turn.calls],
        }
    if turn.result_id:
        return {"role": "tool", "content": content, "tool_call_id": turn.result_id}
    return {"role": turn.role, "content": content}


def openai_call(call: ToolDelta, *, stream: bool = False) -> dict[str, object]:
    item: dict[str, object] = {}
    if stream:
        item["index"] = call.index
    if call.id is not None:
        item.update(id=call.id, type="function")
    function = {
        key: value
        for key, value in {"name": call.name, "arguments": call.arguments}.items()
        if value is not None
    }
    if function:
        item["function"] = function
    return item


def openai_delta(call: dict[str, Any], index: int) -> ToolDelta:
    function = call.get("function", {})
    if call.get("type", "function") != "function":
        raise ValueError
    if type(index) is not int or not 0 <= index < 16:
        raise ValueError
    values = (call.get("id"), function.get("name"), function.get("arguments"))
    if any(value is not None and not isinstance(value, str) for value in values):
        raise ValueError
    return ToolDelta(index, *values)


def declaration(tool: Tool, *, gemini: bool) -> dict[str, object]:
    result: dict[str, object] = {"name": tool.name}
    if tool.description:
        result["description"] = tool.description
    parameters = tool.parameters
    if parameters is not None:
        empty_object = parameters.keys() <= {"type", "properties"} and not parameters.get(
            "properties"
        )
        # Gemini's native Android path also omits unconstrained schemas for no-argument tools.
        if not gemini or not empty_object:
            result["parametersJsonSchema" if gemini else "parameters"] = parameters
    return result


def gemini_call(part: dict[str, Any], index: int) -> ToolDelta:
    function = part["functionCall"]
    name = function["name"]
    args = function.get("args", {})
    native_id = function.get("id")
    signature = part.get("thoughtSignature")
    if not isinstance(name, str) or not isinstance(args, dict):
        raise ValueError
    if native_id is not None and not isinstance(native_id, str):
        raise ValueError
    if signature is not None and not isinstance(signature, str):
        raise ValueError
    if (
        native_id
        and signature is None
        and _ID.fullmatch(native_id)
        and not native_id.startswith(_GEMINI_PREFIX)
    ):
        call_id = native_id
    else:
        # Android already round-trips call IDs. This keeps Gemini's opaque signature attached
        # to its original call without storing conversation content on the gateway.
        encoded = json.dumps([native_id, signature, str(new_uuid7())], separators=(",", ":"))
        call_id = _GEMINI_PREFIX + base64.urlsafe_b64encode(encoded.encode()).decode().rstrip("=")
        if len(call_id) > 12000:
            raise ValueError
    return ToolDelta(index, call_id, name, json.dumps(args, separators=(",", ":"), allow_nan=False))


def gemini_call_metadata(call_id: str) -> tuple[str | None, str | None]:
    if not call_id.startswith(_GEMINI_PREFIX):
        return call_id, None
    encoded = call_id.removeprefix(_GEMINI_PREFIX)
    try:
        native_id, signature, _ = json.loads(
            base64.b64decode(encoded + "=" * (-len(encoded) % 4), altchars=b"-_", validate=True)
        )
        if any(
            value is not None and not isinstance(value, str) for value in (native_id, signature)
        ):
            raise ValueError
        return native_id, signature
    except (ValueError, TypeError, binascii.Error):
        raise ValueError("Invalid Gemini call ID.") from None


def json_tool_result(text: str) -> dict[str, object]:
    try:
        value = json.loads(text)
        if isinstance(value, dict):
            return value
    except (ValueError, RecursionError):
        pass
    return {"result": text}


def gemini_body(request: ChatRequest) -> dict[str, object]:
    contents: list[dict[str, object]] = []
    instructions = [request.system] if request.system else []
    calls: dict[str, str] = {}
    results: list[dict[str, object]] = []
    for message in request.messages:
        if message.role == "tool" and message.result_id:
            native_id, _ = gemini_call_metadata(message.result_id)
            response: dict[str, object] = {
                "name": calls[message.result_id],
                "response": json_tool_result(message.text),
            }
            if native_id:
                response["id"] = native_id
            results.append({"functionResponse": response})
            continue
        if results:
            contents.append({"role": "user", "parts": results})
            results = []
        if message.role in {"system", "developer"}:
            instructions.append(message.text)
            continue
        parts: list[dict[str, object]] = []
        for part in message.parts:
            if isinstance(part, Image):
                parts.append({"inlineData": {"mimeType": part.mime, "data": part.base64}})
            else:
                parts.append({"text": part})
        if message.text:
            parts.append({"text": message.text})
        for call in message.calls:
            if call.id is None or call.name is None or call.arguments is None:
                raise ValueError("Invalid tool history.")
            native_id, signature = gemini_call_metadata(call.id)
            calls[call.id] = call.name
            function = {"name": call.name, "args": json.loads(call.arguments)}
            if native_id:
                function["id"] = native_id
            call_part: dict[str, object] = {"functionCall": function}
            if signature:
                call_part["thoughtSignature"] = signature
            parts.append(call_part)
        contents.append(
            {"role": "model" if message.role == "assistant" else "user", "parts": parts}
        )
    if results:
        contents.append({"role": "user", "parts": results})
    generation: dict[str, object] = {"maxOutputTokens": request.max_output_tokens}
    if request.response_format is not None:
        generation["responseMimeType"] = "application/json"
        schema = request.response_format.get("json_schema")
        if isinstance(schema, dict):
            generation["responseJsonSchema"] = schema["schema"]
    result: dict[str, object] = {"contents": contents, "generationConfig": generation}
    if instructions:
        result["systemInstruction"] = {"parts": [{"text": item} for item in instructions]}
    if request.tools:
        result["tools"] = [
            {"functionDeclarations": [declaration(tool, gemini=True) for tool in request.tools]}
        ]
    return result
