import logging
import traceback
from time import perf_counter
from uuid import UUID, uuid4

from starlette.datastructures import Headers, MutableHeaders
from starlette.types import ASGIApp, Message, Receive, Scope, Send

from app.core.errors import error_response
from app.core.logging import request_id_context

_logger = logging.getLogger(__name__)
_METHODS = {"GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "CONNECT", "TRACE"}
_REQUEST_ID_HEADER = "x-request-id"


def request_id_from_scope(scope: Scope) -> str:
    supplied = Headers(scope=scope).getlist(_REQUEST_ID_HEADER)
    if len(supplied) == 1 and len(supplied[0]) == 36:
        try:
            candidate = UUID(supplied[0])
            if candidate.version in {4, 7} and str(candidate) == supplied[0].lower():
                return str(candidate)
        except ValueError:
            pass
    return str(uuid4())


class RequestMiddleware:
    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        request_id = request_id_from_scope(scope)
        token = request_id_context.set(request_id)
        scope.setdefault("state", {})["request_id"] = request_id
        started_at = perf_counter()
        status = 500
        response_started = False

        def log_metadata() -> dict[str, str | int | float | None]:
            return {
                "method": scope["method"] if scope["method"] in _METHODS else "OTHER",
                "route": getattr(scope.get("route"), "path", None),
                "status": status,
                "duration_ms": round((perf_counter() - started_at) * 1000, 3),
            }

        async def send_with_request_id(message: Message) -> None:
            nonlocal status, response_started
            if message["type"] == "http.response.start":
                status = message["status"]
                MutableHeaders(scope=message)[_REQUEST_ID_HEADER] = request_id
                response_started = True
            await send(message)

        try:
            await self.app(scope, receive, send_with_request_id)
        except Exception as exc:
            extra: dict[str, object] = {
                **log_metadata(),
                "error_type": type(exc).__name__,
                "traceback": [
                    f"{frame.filename}:{frame.lineno} in {frame.name}"
                    for frame in traceback.extract_tb(exc.__traceback__)
                ],
            }
            _logger.error("internal_error", extra=extra)
            if response_started:
                raise
            response = error_response(500, "internal_error", "The request could not be completed.")
            await response(scope, receive, send_with_request_id)
        finally:
            try:
                _logger.info("request_completed", extra=log_metadata())
            finally:
                request_id_context.reset(token)
