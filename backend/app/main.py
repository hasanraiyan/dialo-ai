import asyncio
import logging
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager, suppress

import httpx
from fastapi import FastAPI
from fastapi.exceptions import RequestValidationError
from starlette.exceptions import HTTPException
from starlette.middleware.cors import CORSMiddleware

from app.api.admin import config_router
from app.api.admin import router as admin_router
from app.api.auth import router as auth_router
from app.api.catalogue import router as catalogue_router
from app.api.chat import router as chat_router
from app.api.credits import router as credits_router
from app.api.health import router
from app.api.images import router as images_router
from app.api.live import router as live_router
from app.api.observability import router as observability_router
from app.auth.accounts import AccountHooks
from app.auth.google import GoogleVerifier
from app.auth.http import AuthBodyLimit, identity_unavailable, invalid_credential
from app.auth.service import AuthService, IdentityVerifier
from app.auth.tokens import Tokens
from app.auth.types import IdentityUnavailable, InvalidCredential
from app.catalogue.endpoints import ProviderTransport
from app.catalogue.secrets import GoogleSecrets, MemorySecrets, SecretStore
from app.catalogue.service import Catalogue, CatalogueAdmin
from app.control.policy import Settings as ControlSettings
from app.core.config import ConfigurationError, Settings, load_settings
from app.core.errors import handle_http_error, handle_validation_error
from app.core.middleware import RequestMiddleware
from app.credits.recovery import recovery
from app.credits.service import Credits
from app.credits.wallet import CreditAccountHooks
from app.db.session import Database
from app.images.adapter import ImageAdapter
from app.live.upstream import Connector, gemini_connection
from app.observability.retention import retention_worker

_logger = logging.getLogger(__name__)


def create_app(
    settings: Settings | None = None,
    *,
    identity_verifier: IdentityVerifier | None = None,
    account_hooks: AccountHooks | None = None,
    live_connector: Connector = gemini_connection,
    image_adapter: ImageAdapter | None = None,
    provider_transport: httpx.AsyncBaseTransport | None = None,
    secret_store: SecretStore | None = None,
) -> FastAPI:
    config = settings if settings is not None else load_settings()
    if config.environment == "production" and config.auth is None:
        raise ConfigurationError("DIALO_AUTH configuration is required for the production API.")

    if config.environment == "production" and (
        provider_transport is not None
        or secret_store is not None
        or image_adapter is not None
        or live_connector is not gemini_connection
    ):
        raise ConfigurationError("Production requires managed provider transports.")

    defaults = ControlSettings(
        **config.credits.model_dump(include=set(ControlSettings.model_fields)),
        history_retention_days=config.history_retention_days,
        trace_retention_days=config.trace_retention_days,
        live_session_seconds=config.live_timeout_seconds,
    )

    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        retention_task: asyncio.Task[None] | None = None
        try:
            database = Database(config)
            trace_database = Database(
                config.model_copy(
                    update={"db_pool_size": 1, "db_pool_overflow": 0, "db_pool_timeout": 0.2}
                )
            )
        except ConfigurationError:
            _logger.error("database_tls_configuration_error")
            raise
        app.state.database = database
        app.state.trace_sessions = trace_database.sessions
        app.state.history_retention_days = config.history_retention_days
        app.state.trace_retention_days = config.trace_retention_days
        app.state.trace_sample_rate = config.trace_sample_rate
        if config.environment != "test":
            retention_task = asyncio.create_task(
                retention_worker(trace_database.sessions, config.retention_cleanup_interval_seconds)
            )
        app.state.auth = None
        try:
            async with (
                httpx.AsyncClient(
                    timeout=httpx.Timeout(30, connect=5),
                    trust_env=False,
                    follow_redirects=False,
                    transport=provider_transport or ProviderTransport(),
                ) as provider_http,
                httpx.AsyncClient(
                    timeout=httpx.Timeout(4, connect=2), trust_env=False, follow_redirects=False
                ) as secrets_http,
            ):
                secrets = secret_store or (
                    GoogleSecrets(secrets_http, config.gcp_project)
                    if config.environment == "production"
                    else MemorySecrets()
                )
                app.state.image_adapter = image_adapter
                app.state.catalogue = Catalogue(provider_http, secrets)
                app.state.catalogue_admin = CatalogueAdmin(app.state.catalogue)
                app.state.credits = Credits(
                    database.sessions, app.state.catalogue, config.credits, defaults
                )
                interval = 0 if config.environment == "test" else config.credits.recovery_interval
                async with recovery(app.state.credits, interval):
                    if config.auth is None:
                        yield
                        return
                    async with httpx.AsyncClient(
                        timeout=httpx.Timeout(3, connect=2), trust_env=False, follow_redirects=False
                    ) as http:
                        app.state.auth = AuthService(
                            Tokens(config.auth),
                            identity_verifier or GoogleVerifier(config.auth, http),
                            CreditAccountHooks(config.credits, account_hooks),
                        )
                        yield
        finally:
            if retention_task is not None:
                retention_task.cancel()
                with suppress(asyncio.CancelledError):
                    await retention_task
            await trace_database.close()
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
    app.state.control_defaults = defaults
    app.state.live_connector = live_connector
    app.state.live_timeout = config.live_timeout_seconds
    app.state.live_idle_timeout = config.live_idle_timeout_seconds
    app.state.image_timeout = config.image_timeout_seconds
    app.state.chat_timeout = config.chat_timeout_seconds
    app.state.readiness_timeout = config.readiness_timeout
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
                "X-Dialo-Trace-ID",
                "X-Dialo-Parent-Span-ID",
            ],
            expose_headers=[
                "X-Request-ID",
                "X-Dialo-Inference-ID",
                "X-Dialo-Trace-ID",
                "X-Dialo-Backend-Span-ID",
            ],
        )
    app.add_middleware(AuthBodyLimit)
    app.add_middleware(RequestMiddleware)
    app.add_exception_handler(HTTPException, handle_http_error)
    app.add_exception_handler(RequestValidationError, handle_validation_error)
    app.add_exception_handler(InvalidCredential, invalid_credential)
    app.add_exception_handler(IdentityUnavailable, identity_unavailable)
    app.include_router(router)
    app.include_router(auth_router)
    app.include_router(admin_router)
    app.include_router(config_router)
    app.include_router(catalogue_router)
    app.include_router(chat_router)
    app.include_router(images_router)
    app.include_router(live_router)
    app.include_router(credits_router)
    app.include_router(observability_router)
    return app
