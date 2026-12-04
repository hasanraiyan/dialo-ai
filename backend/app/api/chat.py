import asyncio
import json
from collections.abc import AsyncGenerator
from contextlib import suppress
from typing import cast

from anyio import CancelScope, create_task_group
from fastapi import APIRouter, Request
from pydantic import ValidationError
from starlette.exceptions import HTTPException
from starlette.requests import ClientDisconnect
from starlette.responses import JSONResponse, Response, StreamingResponse
from starlette.types import Receive, Scope, Send

from app.auth.http import Db, current_principal, get_auth
from app.auth.types import InvalidCredential
from app.catalogue.adapters import ProviderError
from app.catalogue.chat_types import Finish
from app.catalogue.chat_wire import openai_call
from app.catalogue.schemas import Capability, UsageUnit
from app.catalogue.secrets import CredentialUnavailable
from app.catalogue.service import ModelUnavailable
from app.chat.schemas import MAX_BODY_BYTES, Completion
from app.chat.service import Flight, TurnResult, prepare
from app.core.logging import request_id_context
from app.credits.service import Credits
from app.credits.wallet import CreditError
from app.images.adapter import BILLING_UNITS, OPENAI_IMAGE_MODELS
from app.observability.service import parse_trace_context

router = APIRouter(prefix="/v1", tags=["inference"])

_ERRORS: dict[str, tuple[int, str, str]] = {
    "unauthorized": (401, "authentication_error", "Sign in to Dialo and try again."),
    "session_ended": (401, "authentication_error", "Your Dialo session ended. Sign in again."),
    "chat_entitlement_required": (
        403,
        "permission_error",
        "Cloud chat requires a Dialo Android session.",
    ),
    "inactive_user": (403, "permission_error", "Your Dialo account cannot send chat requests."),
    "feature_disabled": (403, "permission_error", "This Dialo Cloud feature is disabled."),
    "model_not_found": (404, "invalid_request_error", "This model is unavailable."),
    "invalid_chat_payload": (
        400,
        "invalid_request_error",
        "The chat payload or attachment is invalid.",
    ),
    "invalid_request": (400, "invalid_request_error", "The chat payload is unsupported."),
    "body_too_large": (413, "invalid_request_error", "The request exceeds the upload limit."),
    "unsupported_chat_feature": (
        400,
        "invalid_request_error",
        "This model does not support the requested chat feature.",
    ),
    "image_input_unavailable": (
        400,
        "invalid_request_error",
        "This model does not support the requested image input.",
    ),
    "model_limit": (400, "invalid_request_error", "The request exceeds this model's limits."),
    "insufficient_credits": (
        429,
        "insufficient_quota",
        "You do not have enough Dialo Credits for this request.",
    ),
    "spending_cap": (
        429,
        "insufficient_quota",
        "Dialo's provider spending limit has been reached.",
    ),
    "rate_limited": (429, "rate_limit_error", "Rate limit reached. Try again shortly."),
    "provider_rate_limited": (
        429,
        "rate_limit_error",
        "The model provider is busy. Try again shortly.",
    ),
    "request_rejected": (400, "invalid_request_error", "The provider rejected this request."),
    "upstream_timeout": (504, "server_error", "The model took too long to respond."),
    "authorization_unavailable": (503, "server_error", "Dialo could not verify your session."),
    "accounting_unavailable": (503, "server_error", "Dialo could not finalize this request."),
    "credential_unavailable": (503, "server_error", "The selected provider is unavailable."),
    "reservation_not_startable": (
        409,
        "invalid_request_error",
        "The request could not start. Try a new request.",
    ),
    "client_disconnected": (499, "invalid_request_error", "The client disconnected."),
}
_ERRORS.update(
    {
        "image_entitlement_required": (
            403,
            "permission_error",
            "Cloud images require an Android session.",
        ),
        "invalid_image_payload": (400, "invalid_request_error", "The image request is invalid."),
        "invalid_image": (400, "invalid_request_error", "Use a valid bounded JPEG, PNG, or WebP."),
        "invalid_image_mask": (
            400,
            "invalid_request_error",
            "Use a matching PNG mask with transparency.",
        ),
        "unsupported_image_model": (
            400,
            "invalid_request_error",
            "This model cannot generate cloud images.",
        ),
        "unsupported_image_operation": (
            400,
            "invalid_request_error",
            "Image editing is disabled for this model.",
        ),
        "duplicate_request": (
            409,
            "invalid_request_error",
            "This image request was already accepted.",
        ),
    }
)
_DEFAULT_ERROR = (502, "server_error", "The model returned an incomplete or unavailable response.")


def wire_error(code: str) -> tuple[int, dict[str, object]]:
    status, category, message = _ERRORS.get(code, _DEFAULT_ERROR)
    return status, {
        "error": {
            "code": code,
            "type": category,
            "message": message,
            "param": None,
            "request_id": request_id_context.get(),
        }
    }


def code_for(error: Exception) -> str:
    if isinstance(error, ProviderError):
        return "provider_rate_limited" if error.code == "rate_limited" else error.code
    if isinstance(error, CreditError):
        return str(error)
    if isinstance(error, InvalidCredential):
        return "unauthorized"
    if isinstance(error, ClientDisconnect):
        return "client_disconnected"
    if isinstance(error, HTTPException):
        return "unauthorized" if error.status_code == 401 else "authorization_unavailable"
    if isinstance(error, ModelUnavailable):
        return "model_not_found"
    if isinstance(error, CredentialUnavailable):
        return "credential_unavailable"
    return "invalid_chat_payload"


def error_reply(error: Exception) -> JSONResponse:
    status, payload = wire_error(code_for(error))
    headers = {"Cache-Control": "no-store"}
    if status == 401:
        headers["WWW-Authenticate"] = "Bearer"
    return JSONResponse(payload, status_code=status, headers=headers)


async def read_payload(request: Request) -> Completion:
    body = bytearray()
    async for chunk in request.stream():
        if len(body) + len(chunk) > MAX_BODY_BYTES:
            raise CreditError("body_too_large")
        body.extend(chunk)
    try:
        # Reject nonstandard JSON constants before the request is authorized for forwarding.
        data = json.loads(body, parse_constant=_invalid_constant)
        return Completion.model_validate(data)
    except (ValueError, RecursionError):
        raise CreditError("invalid_chat_payload") from None


def _invalid_constant(_value: str) -> None:
    raise ValueError("Nonfinite JSON number.")


def usage_payload(usage: dict[UsageUnit, int] | None) -> dict[str, int] | None:
    if not usage or UsageUnit.INPUT_TOKEN not in usage or UsageUnit.OUTPUT_TOKEN not in usage:
        return None
    prompt = usage[UsageUnit.INPUT_TOKEN]
    completion = usage[UsageUnit.OUTPUT_TOKEN]
    return {
        "prompt_tokens": prompt,
        "completion_tokens": completion,
        "total_tokens": prompt + completion,
    }


def finish_reason(finish: Finish | None) -> str:
    if finish in {"stop", "length", "tool_calls"}:
        return finish
    return "content_filter"


def envelope(flight: Flight, stream: bool) -> dict[str, object]:
    return {
        "id": f"chatcmpl-{flight.id}",
        "created": flight.created,
        "model": flight.model,
        "object": "chat.completion.chunk" if stream else "chat.completion",
    }


def completion(flight: Flight, result: TurnResult) -> dict[str, object]:
    content = "".join(result.parts)
    calls = result.proposals()
    message: dict[str, object] = {"role": "assistant", "content": content or None}
    if calls:
        message["tool_calls"] = [openai_call(call) for call in calls]
    return envelope(flight, stream=False) | {
        "choices": [
            {"index": 0, "message": message, "finish_reason": finish_reason(result.finish)}
        ],
        "usage": usage_payload(result.usage),
    }


def sse(payload: dict[str, object]) -> str:
    return f"data: {json.dumps(payload, separators=(',', ':'), ensure_ascii=True)}\n\n"


async def chunks(flight: Flight, include_usage: bool) -> AsyncGenerator[str, None]:
    base = envelope(flight, stream=True)

    def chunk(delta: dict[str, object], finish: str | None = None) -> str:
        extras: dict[str, object] = {"usage": None} if include_usage else {}
        return sse(
            base | extras | {"choices": [{"index": 0, "delta": delta, "finish_reason": finish}]}
        )

    yield chunk({"role": "assistant"})
    events = flight.events()
    try:
        async for event in events:
            delta: dict[str, object] = {}
            if event.text:
                delta["content"] = event.text
            if event.tools:
                delta["tool_calls"] = [openai_call(call, stream=True) for call in event.tools]
            if delta:
                yield chunk(delta)
    except (ProviderError, CreditError, InvalidCredential) as error:
        yield sse(wire_error(code_for(error))[1])
        return
    finally:
        with CancelScope(shield=True):
            await events.aclose()
    yield chunk({}, finish_reason(flight.result.finish))
    if include_usage:
        metrics = usage_payload(flight.result.usage)
        if metrics:
            yield sse(base | {"choices": [], "usage": metrics})
    yield "data: [DONE]\n\n"


class ChatStreamResponse(StreamingResponse):
    def __init__(self, flight: Flight, include_usage: bool, headers: dict[str, str]) -> None:
        self.flight = flight
        self.events = chunks(flight, include_usage)
        super().__init__(self.events, media_type="text/event-stream", headers=headers)

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        # Listen for disconnects even when the upstream is silent and ASGI supports send errors.
        try:
            async with create_task_group() as group:

                async def send_chunks() -> None:
                    try:
                        await self.stream_response(send)
                    except OSError:
                        pass
                    finally:
                        group.cancel_scope.cancel()

                group.start_soon(send_chunks)
                await self.listen_for_disconnect(receive)
                group.cancel_scope.cancel()
        finally:
            with CancelScope(shield=True):
                await self.events.aclose()
                await self.flight.close()


async def watch_disconnect(request: Request, flight: Flight) -> None:
    while (await request.receive())["type"] != "http.disconnect":
        pass
    flight.stop()


@router.get("/models")
async def list_models(request: Request, db: Db) -> Response:
    try:
        await current_principal(request, get_auth(request), db)
    except (HTTPException, InvalidCredential) as error:
        return error_reply(error)
    credits = cast(Credits, request.app.state.credits)
    models = await credits.catalogue.list(db)
    return JSONResponse(
        {
            "object": "list",
            "data": [
                {
                    "id": model.id,
                    "object": "model",
                    "created": 0,
                    "owned_by": model.provider_id,
                    "dialo_capabilities": [
                        capability
                        for capability in model.capabilities
                        if capability != Capability.IMAGE_EDIT
                        or model.limits.image_input_token_ceiling is not None
                    ],
                }
                for model in models
                if Capability.CHAT in model.capabilities
                or (
                    Capability.IMAGE in model.capabilities
                    and model.upstream_id in OPENAI_IMAGE_MODELS
                    and model.limits.max_output_tokens is not None
                    and BILLING_UNITS <= model.pricing.credits_per_unit.keys()
                )
            ],
        },
        headers={"Cache-Control": "no-store"},
    )


@router.post("/chat/completions")
async def chat(request: Request, db: Db) -> Response:
    try:
        auth = get_auth(request)
        principal = await current_principal(request, auth, db)
        payload = await read_payload(request)
        credits = cast(Credits, request.app.state.credits)
        trace_id, parent_span_id = parse_trace_context(
            request.headers.getlist("x-dialo-trace-id"),
            request.headers.getlist("x-dialo-parent-span-id"),
        )

        async def check() -> None:
            async with credits.sessions() as session:
                await auth.authenticate_identity(session, principal.identity)

        flight = await prepare(
            credits,
            principal,
            payload,
            check,
            request.app.state.chat_timeout,
            trace_id,
            parent_span_id,
            request.app.state.trace_retention_days,
            request.app.state.trace_sample_rate,
            request.app.state.trace_sessions,
        )
    except (
        HTTPException,
        InvalidCredential,
        CreditError,
        CredentialUnavailable,
        ModelUnavailable,
        ValidationError,
        ClientDisconnect,
    ) as error:
        return error_reply(error)
    headers = {
        "Cache-Control": "no-store",
        "X-Dialo-Inference-ID": str(flight.id),
        "X-Dialo-Trace-ID": str(flight.trace_id),
        "X-Dialo-Backend-Span-ID": str(flight.backend_span_id),
    }
    if payload.stream:
        headers["X-Accel-Buffering"] = "no"
        return ChatStreamResponse(
            flight,
            bool(payload.stream_options and payload.stream_options.include_usage),
            headers,
        )
    watcher = asyncio.create_task(watch_disconnect(request, flight))
    try:
        result = await flight.complete()
        return JSONResponse(completion(flight, result), headers=headers)
    except (ProviderError, CreditError, InvalidCredential) as error:
        response = error_reply(error)
        response.headers["X-Dialo-Inference-ID"] = str(flight.id)
        response.headers["X-Dialo-Trace-ID"] = str(flight.trace_id)
        response.headers["X-Dialo-Backend-Span-ID"] = str(flight.backend_span_id)
        return response
    finally:
        watcher.cancel()
        with CancelScope(shield=True):
            with suppress(asyncio.CancelledError):
                await watcher
            await flight.close()
