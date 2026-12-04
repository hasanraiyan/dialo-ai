import base64
import binascii
import json
import re
from dataclasses import dataclass
from typing import Any

from app.catalogue.schemas import UsageUnit

MAX_CLIENT_FRAME = 64 * 1024
MAX_PROVIDER_FRAME = 256 * 1024
MAX_AUDIO_BYTES = 8_000
MAX_TEXT_BYTES = 8_192
NAME = re.compile(r"[A-Za-z_][A-Za-z0-9_.-]{0,63}")
CALL_ID = re.compile(r"[A-Za-z0-9_.:-]{1,160}")
MODEL = re.compile(r"(?:models/)?([a-z0-9][a-z0-9_-]{0,79})")
LIVE_UNITS = (
    UsageUnit.INPUT_TOKEN,
    UsageUnit.AUDIO_INPUT_TOKEN,
    UsageUnit.OUTPUT_TOKEN,
    UsageUnit.AUDIO_OUTPUT_TOKEN,
)

CLOSE_CODES = {
    "session_ended": 4401,
    "insufficient_credits": 4402,
    "spending_cap": 4402,
    "feature_disabled": 4403,
    "android_required": 4403,
    "model_unavailable": 4404,
    "idle_timeout": 4408,
    "deadline": 4408,
    "live_session_active": 4409,
    "rate_limited": 4429,
    "invalid_frame": 4400,
    "invalid_setup": 4400,
    "setup_timeout": 4408,
    "provider_go_away": 1012,
    "provider_disconnected": 1012,
}


class LiveError(Exception):
    def __init__(self, code: str) -> None:
        self.code = code
        super().__init__(code)

    @property
    def close_code(self) -> int:
        return CLOSE_CODES.get(self.code, 1011)


def _nonstandard_number(_value: str) -> None:
    raise ValueError


def decode(raw: str | bytes, maximum: int, error: str) -> dict[str, Any]:
    try:
        size = len(raw.encode("utf-8")) if isinstance(raw, str) else len(raw)
        if size > maximum:
            raise ValueError
        text = raw if isinstance(raw, str) else raw.decode("utf-8")
        value = json.loads(text, parse_constant=_nonstandard_number)
        if not isinstance(value, dict):
            raise ValueError
        return value
    except (ValueError, RecursionError):
        raise LiveError(error) from None


def encode(value: dict[str, Any]) -> str:
    try:
        return json.dumps(value, separators=(",", ":"), ensure_ascii=True, allow_nan=False)
    except (ValueError, RecursionError):
        raise LiveError("invalid_frame") from None


def _object(value: Any, fields: set[str], code: str) -> dict[str, Any]:
    if not isinstance(value, dict) or not value.keys() <= fields:
        raise LiveError(code)
    return value


def _name(value: Any, pattern: re.Pattern[str], code: str) -> str:
    if not isinstance(value, str) or pattern.fullmatch(value) is None:
        raise LiveError(code)
    return value


def _text(value: Any, code: str, limit: int = MAX_TEXT_BYTES) -> str:
    if not isinstance(value, str) or not value:
        raise LiveError(code)
    try:
        within_limit = len(value.encode("utf-8")) <= limit
    except UnicodeError:
        within_limit = False
    if not within_limit:
        raise LiveError(code)
    return value


@dataclass(frozen=True)
class Setup:
    public_model: str
    config: dict[str, Any]
    tools: frozenset[str]
    manual_activity: bool

    def upstream(self, model: str, output_limit: int) -> dict[str, Any]:
        generation = self.config.get("generationConfig", {})
        wanted = generation.get("maxOutputTokens", output_limit)
        if wanted > output_limit:
            raise LiveError("invalid_setup")
        return {
            "setup": self.config
            | {
                "model": f"models/{model}",
                "generationConfig": generation
                | {
                    "responseModalities": ["AUDIO"],
                    "maxOutputTokens": wanted,
                },
            }
        }


def parse_setup(message: dict[str, Any]) -> Setup:
    code = "invalid_setup"
    _object(message, {"setup"}, code)
    setup = _object(
        message.get("setup"),
        {
            "model",
            "generationConfig",
            "systemInstruction",
            "tools",
            "realtimeInputConfig",
            "inputAudioTranscription",
            "outputAudioTranscription",
        },
        code,
    )
    raw_model = setup.get("model")
    match = MODEL.fullmatch(raw_model) if isinstance(raw_model, str) else None
    if match is None:
        raise LiveError(code)
    generation = _object(
        setup.get("generationConfig", {}),
        {"responseModalities", "maxOutputTokens", "speechConfig"},
        code,
    )
    if generation.get("responseModalities", ["AUDIO"]) != ["AUDIO"]:
        raise LiveError(code)
    if "maxOutputTokens" in generation and (
        type(generation["maxOutputTokens"]) is not int or generation["maxOutputTokens"] <= 0
    ):
        raise LiveError(code)
    if "speechConfig" in generation:
        speech = _object(generation["speechConfig"], {"voiceConfig"}, code)
        voice = _object(speech.get("voiceConfig"), {"prebuiltVoiceConfig"}, code)
        named = _object(voice.get("prebuiltVoiceConfig"), {"voiceName"}, code)
        _name(named.get("voiceName"), NAME, code)
    if "systemInstruction" in setup:
        instruction = _object(setup["systemInstruction"], {"parts"}, code)
        text_parts(instruction.get("parts"), code)
    for field in ("inputAudioTranscription", "outputAudioTranscription"):
        if field in setup and setup[field] != {}:
            raise LiveError(code)
    names: set[str] = set()
    groups = setup.get("tools", [])
    if not isinstance(groups, list) or len(groups) > 8:
        raise LiveError(code)
    for group in groups:
        functions = _object(group, {"functionDeclarations"}, code).get("functionDeclarations")
        if not isinstance(functions, list) or not 1 <= len(functions) <= 32:
            raise LiveError(code)
        for function in functions:
            definition = _object(
                function,
                {
                    "name",
                    "description",
                    "parameters",
                    "parametersJsonSchema",
                },
                code,
            )
            name = _name(definition.get("name"), NAME, code)
            if name in names or len(names) >= 32:
                raise LiveError(code)
            names.add(name)
            if "description" in definition:
                _text(definition["description"], code, 2048)
            for key in ("parameters", "parametersJsonSchema"):
                if key in definition and not isinstance(definition[key], dict):
                    raise LiveError(code)
            if {"parameters", "parametersJsonSchema"} <= definition.keys():
                raise LiveError(code)
    config = _object(
        setup.get("realtimeInputConfig", {}),
        {"automaticActivityDetection", "activityHandling"},
        code,
    )
    if config.get("activityHandling", "START_OF_ACTIVITY_INTERRUPTS") != (
        "START_OF_ACTIVITY_INTERRUPTS"
    ):
        raise LiveError(code)
    detection = _object(config.get("automaticActivityDetection", {}), {"disabled"}, code)
    if type(detection.get("disabled", False)) is not bool:
        raise LiveError(code)
    return Setup(match[1], setup, frozenset(names), detection.get("disabled", False))


def text_parts(parts: Any, code: str) -> None:
    if not isinstance(parts, list) or not 1 <= len(parts) <= 8:
        raise LiveError(code)
    for part in parts:
        item = _object(part, {"text"}, code)
        _text(item.get("text"), code)


@dataclass(frozen=True)
class ClientFrame:
    content: dict[str, Any]
    audio_bytes: int = 0
    tool_ids: tuple[str, ...] = ()

    @property
    def realtime_kind(self) -> str | None:
        value = self.content.get("realtimeInput")
        return next(iter(value)) if value else None


def client_frame(message: dict[str, Any], pending: dict[str, str], manual: bool) -> ClientFrame:
    code = "invalid_frame"
    if len(message) != 1:
        raise LiveError(code)
    if "realtimeInput" in message:
        realtime = _object(
            message["realtimeInput"],
            {
                "audio",
                "text",
                "audioStreamEnd",
                "activityStart",
                "activityEnd",
            },
            code,
        )
        if len(realtime) != 1:
            raise LiveError(code)
        if "audio" in realtime:
            audio = _object(realtime["audio"], {"data", "mimeType"}, code)
            if audio.get("mimeType") != "audio/pcm;rate=16000":
                raise LiveError(code)
            data = _text(audio.get("data"), code, 4 * ((MAX_AUDIO_BYTES + 2) // 3))
            try:
                raw = base64.b64decode(data, validate=True)
            except (ValueError, binascii.Error):
                raise LiveError(code) from None
            if not raw or len(raw) % 2 or len(raw) > MAX_AUDIO_BYTES:
                raise LiveError(code)
            return ClientFrame(message, audio_bytes=len(raw))
        if "text" in realtime:
            _text(realtime["text"], code)
        elif "audioStreamEnd" in realtime:
            if realtime["audioStreamEnd"] is not True or manual:
                raise LiveError(code)
        elif not manual or next(iter(realtime.values())) != {}:
            raise LiveError(code)
        return ClientFrame(message)
    if "clientContent" in message:
        content = _object(message["clientContent"], {"turns", "turnComplete"}, code)
        turns = content.get("turns")
        if (
            content.get("turnComplete") is not True
            or not isinstance(turns, list)
            or len(turns) != 1
        ):
            raise LiveError(code)
        turn = _object(turns[0], {"role", "parts"}, code)
        if turn.get("role") != "user":
            raise LiveError(code)
        text_parts(turn.get("parts"), code)
        return ClientFrame(message)
    if "toolResponse" in message:
        obj = _object(message["toolResponse"], {"functionResponses"}, code)
        results = obj.get("functionResponses")
        if not isinstance(results, list) or not 1 <= len(results) <= 16:
            raise LiveError(code)
        ids = []
        for result in results:
            entry = _object(result, {"id", "name", "response"}, code)
            identifier = _name(entry.get("id"), CALL_ID, code)
            if (
                identifier in ids
                or pending.get(identifier) != entry.get("name")
                or identifier not in pending
                or not isinstance(entry.get("response"), dict)
            ):
                raise LiveError(code)
            ids.append(identifier)
        return ClientFrame(message, tool_ids=tuple(ids))
    raise LiveError(code)


def update_tools(frame: dict[str, Any], pending: dict[str, str], declared: frozenset[str]) -> None:
    code = "provider_protocol_error"
    if "toolCall" in frame:
        call = _object(frame["toolCall"], {"functionCalls"}, code)
        functions = call.get("functionCalls")
        if not isinstance(functions, list) or not 1 <= len(functions) <= 16:
            raise LiveError(code)
        for entry in functions:
            if not isinstance(entry, dict):
                raise LiveError(code)
            identifier = _name(entry.get("id"), CALL_ID, code)
            name = _name(entry.get("name"), NAME, code)
            if (
                identifier in pending
                or len(pending) >= 32
                or name not in declared
                or not isinstance(entry.get("args", {}), dict)
            ):
                raise LiveError(code)
            pending[identifier] = name
    if "toolCallCancellation" in frame:
        cancel = _object(frame["toolCallCancellation"], {"ids"}, code)
        ids = cancel.get("ids")
        if not isinstance(ids, list) or len(ids) > 32:
            raise LiveError(code)
        for identifier in ids:
            pending.pop(_name(identifier, CALL_ID, code), None)


def _counts(metadata: dict[str, Any], total_key: str, details_key: str) -> tuple[int, int, int]:
    total = metadata.get(total_key)
    if type(total) is not int or not 0 <= total <= 10_000_000:
        raise ValueError
    details = metadata.get(details_key, [])
    if not isinstance(details, list) or len(details) > 2:
        raise ValueError
    split: dict[str, int] = {}
    for entry in details:
        if not isinstance(entry, dict):
            raise ValueError
        modality, count = entry.get("modality"), entry.get("tokenCount")
        if modality not in ("TEXT", "AUDIO") or modality in split:
            raise ValueError
        if type(count) is not int or not 0 <= count <= total:
            raise ValueError
        split[modality] = count
    gap = total - sum(split.values())
    if gap < 0:
        raise ValueError
    return split.get("TEXT", 0), split.get("AUDIO", 0), gap


@dataclass(frozen=True)
class UsageReport:
    confirmed: dict[UsageUnit, int]
    unclassified_input: int
    unclassified_output: int


def usage_report(metadata: Any) -> UsageReport | None:
    if not isinstance(metadata, dict):
        return None
    try:
        cached = metadata.get("cachedContentTokenCount", 0)
        if type(cached) is not int or cached != 0:
            return None
        input_text, input_audio, input_gap = _counts(
            metadata, "promptTokenCount", "promptTokensDetails"
        )
        output_text, output_audio, output_gap = _counts(
            metadata, "responseTokenCount", "responseTokensDetails"
        )
        if metadata.get("toolUsePromptTokenCount", 0) != 0:
            tool_text, tool_audio, tool_gap = _counts(
                metadata, "toolUsePromptTokenCount", "toolUsePromptTokensDetails"
            )
            input_text += tool_text
            input_audio += tool_audio
            input_gap += tool_gap
        thoughts = metadata.get("thoughtsTokenCount", 0)
        if type(thoughts) is not int or not 0 <= thoughts <= 10_000_000:
            return None
        confirmed = dict(
            zip(
                LIVE_UNITS,
                (
                    input_text,
                    input_audio,
                    output_text + thoughts,
                    output_audio,
                ),
                strict=True,
            )
        )
        return UsageReport(confirmed, input_gap, output_gap)
    except (ValueError, TypeError):
        return None
