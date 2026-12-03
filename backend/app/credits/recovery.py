import asyncio
import logging
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager, suppress

from sqlalchemy.exc import SQLAlchemyError

from app.credits.service import Credits

_logger = logging.getLogger(__name__)


async def _recover(credits: Credits, interval: int) -> None:
    while True:
        try:
            await credits.recover()
        except (SQLAlchemyError, TimeoutError, OSError):
            _logger.warning("credit_recovery_unavailable")
        await asyncio.sleep(interval)


@asynccontextmanager
async def recovery(credits: Credits, interval: int) -> AsyncIterator[None]:
    task = asyncio.create_task(_recover(credits, interval)) if interval else None
    try:
        yield
    finally:
        if task is not None:
            task.cancel()
            with suppress(asyncio.CancelledError):
                await task
