import asyncio
import logging

from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.observability.service import purge_expired

_LOG = logging.getLogger(__name__)


async def retention_worker(
    sessions: async_sessionmaker[AsyncSession], interval_seconds: int
) -> None:
    while True:
        await asyncio.sleep(interval_seconds)
        try:
            async with sessions() as db:
                await purge_expired(db)
        except (SQLAlchemyError, OSError, TimeoutError):
            _LOG.warning("observability_retention_cleanup_failed")
