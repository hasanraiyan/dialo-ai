import logging
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager

from fastapi import FastAPI
from fastapi.exceptions import RequestValidationError
from starlette.exceptions import HTTPException

from app.api.health import router
from app.core.config import ConfigurationError, Settings, load_settings
from app.core.errors import handle_http_error, handle_validation_error
from app.core.middleware import RequestMiddleware
from app.db.session import Database

_logger = logging.getLogger(__name__)


def create_app(settings: Settings | None = None) -> FastAPI:
    config = settings if settings is not None else load_settings()

    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        try:
            database = Database(config)
        except ConfigurationError:
            _logger.error("database_tls_configuration_error")
            raise
        app.state.database = database
        try:
            yield
        finally:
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
    app.state.readiness_timeout = config.readiness_timeout
    app.add_middleware(RequestMiddleware)
    app.add_exception_handler(HTTPException, handle_http_error)
    app.add_exception_handler(RequestValidationError, handle_validation_error)
    app.include_router(router)
    return app
