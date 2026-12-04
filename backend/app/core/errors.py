from http import HTTPStatus
from typing import cast

from fastapi import Request
from pydantic import BaseModel
from starlette.exceptions import HTTPException
from starlette.responses import JSONResponse

from app.core.logging import request_id_context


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


async def handle_http_error(_request: Request, error: Exception) -> JSONResponse:
    exc = cast(HTTPException, error)
    try:
        status = HTTPStatus(exc.status_code)
    except ValueError:
        return error_response(exc.status_code, "http_error", "The request failed.")
    if status >= 500:
        return error_response(status, "internal_error", "The request could not be completed.")
    headers = dict(exc.headers or {})
    safe_headers = {
        key: value
        for key, value in headers.items()
        if key.lower() in {"allow", "www-authenticate", "retry-after"}
    }
    return error_response(status, status.name.lower(), status.phrase, safe_headers)


async def handle_validation_error(_request: Request, _exc: Exception) -> JSONResponse:
    return error_response(422, "validation_error", "The request is invalid.")


async def handle_policy_unavailable(_request: Request, _exc: Exception) -> JSONResponse:
    return error_response(
        503, "billing_policy_unavailable", "Dialo's runtime policy is unavailable."
    )
