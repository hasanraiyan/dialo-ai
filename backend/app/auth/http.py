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


class AuthBodyLimit:
    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] == "http" and (
            (scope["method"] == "POST" and scope["path"].startswith("/api/v1/auth/"))
            or (scope["method"] == "DELETE" and scope["path"] == "/api/v1/me")
        ):
            size = 0

            async def read() -> Message:
                nonlocal size
                message = await receive()
                if message["type"] == "http.request":
                    size += len(message.get("body", b""))
                    if size > _BODY_LIMIT:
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


def no_store(response: Response) -> None:
    response.headers["Cache-Control"] = "no-store"


async def invalid_credential(_request: Request, _error: Exception) -> Response:
    return error_response(
        401,
        "unauthorized",
        "Unauthorized",
        {"WWW-Authenticate": "Bearer", "Cache-Control": "no-store"},
    )


async def identity_unavailable(_request: Request, _error: Exception) -> Response:
    return error_response(503, "identity_unavailable", "Identity verification is unavailable.")
