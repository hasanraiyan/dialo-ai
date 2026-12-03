from asyncio import timeout
from typing import Literal

from asyncpg import PostgresError
from fastapi import APIRouter, Request
from pydantic import BaseModel
from sqlalchemy import text
from sqlalchemy.exc import SQLAlchemyError
from starlette.responses import JSONResponse

from app.core.errors import ErrorEnvelope, error_response
from app.db.session import get_database

router = APIRouter(tags=["operations"])


class ProbeStatus(BaseModel):
    status: Literal["ok", "ready"]


@router.get("/healthz")
async def health() -> ProbeStatus:
    return ProbeStatus(status="ok")


@router.get("/readyz", responses={503: {"model": ErrorEnvelope}}, response_model=ProbeStatus)
async def readiness(request: Request) -> ProbeStatus | JSONResponse:
    try:
        async with timeout(request.app.state.readiness_timeout):
            async with get_database(request).engine.connect() as connection:
                await connection.execute(text("SELECT 1"))
    except (SQLAlchemyError, PostgresError, OSError, TimeoutError):
        return error_response(503, "database_unavailable", "The service is not ready.")
    return ProbeStatus(status="ready")
