import logging
from http import HTTPStatus
from typing import cast

from fastapi import Request
from fastapi.exceptions import RequestValidationError
from pydantic import BaseModel
from starlette.exceptions import HTTPException
from starlette.responses import JSONResponse

from app.core.logging import request_id_context

_logger = logging.getLogger(__name__)
_METHODS = {"GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "CONNECT", "TRACE"}


def _request_metadata(request: Request, status: int, code: str) -> dict[str, object]:
    return {
        "method": request.method if request.method in _METHODS else "OTHER",
        "route": getattr(request.scope.get("route"), "path", None),
        "status": status,
        "code": code,
    }


class ErrorDetail(BaseModel):
    code: str
    message: str
    request_id: str | None


class ErrorEnvelope(BaseModel):
    error: ErrorDetail


def error_response(
    status: int, code: str, message: str, headers: dict[str, str] | None = None
) -> JSONResponse:
    body = ErrorEnvelope(
        error=ErrorDetail(code=code, message=message, request_id=request_id_context.get())
    )
    return JSONResponse(body.model_dump(), status_code=status, headers=headers)


async def handle_http_error(request: Request, error: Exception) -> JSONResponse:
    exc = cast(HTTPException, error)
    detail = exc.detail if isinstance(exc.detail, str) else None
    try:
        status = HTTPStatus(exc.status_code)
    except ValueError:
        extra = _request_metadata(request, exc.status_code, "http_error")
        if detail is not None:
            extra["detail"] = detail
        _logger.error("http_error", extra=extra)
        return error_response(exc.status_code, "http_error", "The request failed.")
    if status >= 500:
        extra = _request_metadata(request, int(status), "internal_error")
        if detail is not None:
            extra["detail"] = detail
        _logger.error("http_error", extra=extra)
        return error_response(status, "internal_error", "The request could not be completed.")
    headers = dict(exc.headers or {})
    safe_headers = {
        key: value
        for key, value in headers.items()
        if key.lower() in {"allow", "www-authenticate", "retry-after"}
    }
    code = status.name.lower()
    extra = _request_metadata(request, int(status), code)
    if detail is not None:
        extra["detail"] = detail
    _logger.warning("http_error", extra=extra)
    return error_response(status, code, status.phrase, safe_headers)


async def handle_validation_error(request: Request, exc: Exception) -> JSONResponse:
    validation_exc = cast(RequestValidationError, exc)
    errors = [
        {
            "loc": [str(part) for part in item.get("loc", ())],
            "msg": str(item.get("msg", "")),
            "type": str(item.get("type", "")),
        }
        for item in validation_exc.errors()
    ]
    extra = _request_metadata(request, 422, "validation_error")
    extra["errors"] = errors
    _logger.warning("validation_error", extra=extra)
    return error_response(422, "validation_error", "The request is invalid.")


async def handle_policy_unavailable(request: Request, _exc: Exception) -> JSONResponse:
    _logger.error(
        "policy_unavailable",
        extra=_request_metadata(request, 503, "billing_policy_unavailable"),
    )
    return error_response(
        503, "billing_policy_unavailable", "Dialo's runtime policy is unavailable."
    )
