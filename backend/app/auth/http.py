import logging
from collections.abc import Callable
from typing import Annotated, cast

from fastapi import Depends, HTTPException, Request, Response
from sqlalchemy.ext.asyncio import AsyncSession
from starlette.types import ASGIApp, Message, Receive, Scope, Send

from app.auth.service import AuthService, Principal
from app.auth.types import Client, Role
from app.core.errors import error_response
from app.db.session import get_session

REFRESH_COOKIE = "__Host-dialo_refresh"
_BODY_LIMIT = 16_384
_CONVERSATION_BODY_LIMIT = 2_097_152
_TRACE_BODY_LIMIT = 2_097_152


class AuthBodyLimit:
    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        path = scope.get("path", "").rstrip("/")
        method = scope.get("method", "")
        is_auth_body = method == "POST" and path.startswith("/api/v1/auth/")
        is_account_deletion = method == "DELETE" and path == "/api/v1/me"
        is_conversation_upload = method == "POST" and path == "/api/v1/conversations"
        is_preference_update = method == "PATCH" and path == "/api/v1/preferences"
        is_admin_body = method in {"POST", "PUT", "PATCH", "DELETE"} and path.startswith(
            "/api/v1/admin/"
        )
        is_trace_upload = method == "POST" and path == "/api/v1/traces/ingest"
        if scope["type"] == "http" and (
            is_auth_body
            or is_account_deletion
            or is_conversation_upload
            or is_trace_upload
            or is_preference_update
            or is_admin_body
        ):
            limit = (
                _BODY_LIMIT
                if is_auth_body or is_account_deletion or is_preference_update or is_admin_body
                else _CONVERSATION_BODY_LIMIT
                if is_conversation_upload
                else _TRACE_BODY_LIMIT
            )
            size = 0

            async def read() -> Message:
                nonlocal size
                message = await receive()
                if message["type"] == "http.request":
                    size += len(message.get("body", b""))
                    if size > limit:
                        raise HTTPException(413)
                return message

            await self.app(scope, read, send)
        else:
            await self.app(scope, receive, send)


def get_auth(request: Request) -> AuthService:
    service = cast(AuthService | None, request.app.state.auth)
    if service is None:
        raise HTTPException(503)
    return service


Auth = Annotated[AuthService, Depends(get_auth)]
Db = Annotated[AsyncSession, Depends(get_session)]


def check_transport(request: Request, auth: AuthService, client: Client) -> None:
    origins = request.headers.getlist("origin")
    if client is Client.WEB:
        tokens = request.headers.getlist("x-dialo-csrf")
        if (
            len(origins) != 1
            or origins[0] not in auth.tokens.settings.browser_origins
            or tokens != ["1"]
        ):
            raise HTTPException(403)
    elif origins:
        raise HTTPException(403)


async def current_principal(request: Request, auth: Auth, db: Db) -> Principal:
    credentials = request.headers.getlist("authorization")
    if len(credentials) == 1:
        scheme, _, value = credentials[0].partition(" ")
        if scheme.lower() == "bearer" and value:
            return await auth.authenticate(db, value)
    raise HTTPException(401, headers={"WWW-Authenticate": "Bearer"})


Current = Annotated[Principal, Depends(current_principal)]


def require_role(*roles: Role) -> Callable[[Principal], Principal]:
    def verify(principal: Current) -> Principal:
        if principal.user.role not in roles:
            raise HTTPException(403)
        return principal

    return verify


_logger = logging.getLogger(__name__)
_METHODS = {"GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "CONNECT", "TRACE"}


def _auth_error_metadata(request: Request, status: int, code: str) -> dict[str, object]:
    return {
        "method": request.method if request.method in _METHODS else "OTHER",
        "route": getattr(request.scope.get("route"), "path", None),
        "status": status,
        "code": code,
    }


def no_store(response: Response) -> None:
    response.headers["Cache-Control"] = "no-store"


async def invalid_credential(request: Request, _error: Exception) -> Response:
    _logger.warning("unauthorized", extra=_auth_error_metadata(request, 401, "unauthorized"))
    return error_response(
        401,
        "unauthorized",
        "Unauthorized",
        {"WWW-Authenticate": "Bearer", "Cache-Control": "no-store"},
    )


async def identity_unavailable(request: Request, _error: Exception) -> Response:
    _logger.error(
        "identity_unavailable",
        extra=_auth_error_metadata(request, 503, "identity_unavailable"),
    )
    return error_response(503, "identity_unavailable", "Identity verification is unavailable.")
