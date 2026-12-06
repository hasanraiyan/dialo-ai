import asyncio
import logging
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager, suppress
from typing import cast

import httpx
from fastapi import FastAPI
from fastapi.exceptions import RequestValidationError
from starlette.exceptions import HTTPException
from starlette.middleware.cors import CORSMiddleware
from starlette.types import ASGIApp, Receive, Scope, Send

from app.api.admin import config_router
from app.api.admin import router as admin_router
from app.api.auth import router as auth_router
from app.api.developer import router as developer_router
from app.api.gateway import router as gateway_router
from app.api.health import router
from app.api.oauth import router as oauth_router
from app.api.voice import router as voice_router
from app.api.webhooks import router as webhook_router
from app.auth.accounts import AccountHooks
from app.auth.google import GoogleVerifier
from app.auth.http import AuthBodyLimit, identity_unavailable, invalid_credential
from app.auth.service import AuthService, IdentityVerifier
from app.auth.tokens import Tokens
from app.auth.types import IdentityUnavailable, InvalidCredential
from app.control.policy import PolicyUnavailable
from app.core.config import ConfigurationError, Settings, load_settings
from app.core.errors import handle_http_error, handle_policy_unavailable, handle_validation_error
from app.core.middleware import RequestMiddleware
from app.db.session import Database
from app.gateway.routing import PostgresDeviceConnectionHub
from app.gateway.scheduler import scheduler_loop
from app.mcp_server.server import create_mcp_server
from app.webhooks.delivery import run_delivery

_logger = logging.getLogger(__name__)


class _McpPathMiddleware:
    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope.get("type") == "http" and scope.get("path") == "/mcp":
            scope["path"] = "/mcp/"
        await self.app(scope, receive, send)


def create_app(
    settings: Settings | None = None,
    *,
    identity_verifier: IdentityVerifier | None = None,
    account_hooks: AccountHooks | None = None,
) -> FastAPI:
    config = settings if settings is not None else load_settings()
    if config.environment == "production" and config.auth is None:
        raise ConfigurationError("DIALO_AUTH configuration is required for the production API.")

    hub = PostgresDeviceConnectionHub(lambda: cast(Database, app.state.database))
    issuer_url = config.auth.jwt_issuer if config.auth is not None else "https://api.dialo.local"
    mcp_server = create_mcp_server(
        get_database=lambda: cast(Database, app.state.database),
        hub=hub,
        issuer_url=issuer_url,
    )
    mcp_app = mcp_server.streamable_http_app()

    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        try:
            database = Database(config)
        except ConfigurationError:
            _logger.error("database_tls_configuration_error")
            raise
        app.state.database = database
        app.state.auth = None
        delivery_task = asyncio.create_task(hub.run())
        webhook_task = (
            asyncio.create_task(run_delivery(database, config.webhook_signing_key))
            if config.webhook_signing_key is not None and config.environment != "test"
            else None
        )
        scheduler_task: asyncio.Task[None] | None = None
        if config.environment != "test":
            scheduler_task = asyncio.create_task(
                scheduler_loop(database, app.state.gateway_hub)
            )

        mcp_ready = asyncio.Event()

        async def _run_mcp_session_manager() -> None:
            async with mcp_server.session_manager.run():
                mcp_ready.set()
                await asyncio.Event().wait()

        mcp_task = asyncio.create_task(_run_mcp_session_manager())
        await mcp_ready.wait()
        try:
            if config.auth is None:
                yield
                return
            async with httpx.AsyncClient(
                timeout=httpx.Timeout(3, connect=2),
                trust_env=False,
                follow_redirects=False,
            ) as http:
                app.state.auth = AuthService(
                    Tokens(config.auth),
                    identity_verifier or GoogleVerifier(config.auth, http),
                    account_hooks or AccountHooks(),
                )
                yield
        finally:
            mcp_task.cancel()
            with suppress(asyncio.CancelledError):
                await mcp_task
            if scheduler_task is not None:
                scheduler_task.cancel()
                with suppress(asyncio.CancelledError):
                    await scheduler_task
            if webhook_task is not None:
                webhook_task.cancel()
                with suppress(asyncio.CancelledError):
                    await webhook_task
            delivery_task.cancel()
            with suppress(asyncio.CancelledError):
                await delivery_task
            await database.close()

    app = FastAPI(
        title=config.app_name,
        version=config.app_version,
        lifespan=lifespan,
        docs_url="/docs" if config.environment == "local" else None,
        redoc_url=None,
        openapi_url="/openapi.json" if config.environment == "local" else None,
        redirect_slashes=False,
    )
    app.state.settings = config
    app.state.readiness_timeout = config.readiness_timeout
    app.state.gateway_hub = hub
    app.add_middleware(_McpPathMiddleware)
    app.add_middleware(AuthBodyLimit)
    app.add_middleware(RequestMiddleware)
    if config.auth is not None:
        app.add_middleware(
            CORSMiddleware,
            allow_origins=list(config.auth.browser_origins),
            allow_credentials=True,
            allow_methods=["GET", "POST", "PUT", "PATCH", "DELETE"],
            allow_headers=[
                "Authorization",
                "Content-Type",
                "X-Dialo-CSRF",
                "X-Request-ID",
            ],
            expose_headers=[
                "X-Request-ID",
            ],
        )
    app.add_exception_handler(HTTPException, handle_http_error)
    app.add_exception_handler(RequestValidationError, handle_validation_error)
    app.add_exception_handler(InvalidCredential, invalid_credential)
    app.add_exception_handler(IdentityUnavailable, identity_unavailable)
    app.add_exception_handler(PolicyUnavailable, handle_policy_unavailable)
    app.include_router(router)
    app.include_router(auth_router)
    app.include_router(admin_router)
    app.include_router(config_router)
    app.include_router(developer_router)
    app.include_router(gateway_router)
    app.include_router(oauth_router)
    app.include_router(voice_router)
    app.include_router(webhook_router)
    app.mount("/mcp", mcp_app)
    return app
