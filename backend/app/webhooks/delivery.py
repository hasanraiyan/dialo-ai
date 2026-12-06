import asyncio
import hashlib
import hmac
import json
import logging
from datetime import UTC, datetime, timedelta
from urllib.parse import urlsplit
from uuid import UUID

import httpx
from pydantic import SecretStr
from sqlalchemy import delete, select, update
from sqlalchemy.exc import SQLAlchemyError

from app.auth.models import User
from app.db.session import Database
from app.developer.models import DeveloperProject
from app.media.endpoint import resolve_public_endpoint
from app.webhooks.models import WebhookDelivery, WebhookEndpoint

_logger = logging.getLogger(__name__)
_MAX_ATTEMPTS = 6


def endpoint_secret(master: SecretStr, project_id: UUID, endpoint_id: UUID) -> str:
    message = f"dialo-webhook-v1:{project_id}:{endpoint_id}".encode()
    digest = hmac.new(master.get_secret_value().encode(), message, hashlib.sha256).hexdigest()
    return f"whsec_{digest}"


def signature(secret: str, timestamp: int, body: bytes) -> str:
    digest = hmac.new(secret.encode(), str(timestamp).encode() + b"." + body, hashlib.sha256)
    return f"t={timestamp},v1={digest.hexdigest()}"


async def post_endpoint(url: str, body: bytes, headers: dict[str, str]) -> bool:
    destination = await resolve_public_endpoint(url, scheme="https")
    original = httpx.URL(destination.url)
    host = urlsplit(url).hostname
    if host is None:
        return False
    # Connect only to the validated address, but authenticate TLS for the original hostname.
    target = original.copy_with(host=destination.address)
    async with httpx.AsyncClient(trust_env=False, follow_redirects=False, timeout=4) as client:
        async with client.stream(
            "POST",
            target,
            content=body,
            headers={**headers, "Host": original.netloc.decode("ascii")},
            extensions={"sni_hostname": host},
        ) as response:
            return response.is_success


async def deliver_batch(database: Database, master: SecretStr) -> int:
    now = datetime.now(UTC)
    async with database.sessions.begin() as db:
        rows = (
            await db.execute(
                select(WebhookDelivery, WebhookEndpoint)
                .join(WebhookEndpoint, WebhookEndpoint.id == WebhookDelivery.endpoint_id)
                .join(DeveloperProject, DeveloperProject.id == WebhookEndpoint.project_id)
                .join(User, User.id == DeveloperProject.owner_id)
                .where(
                    WebhookEndpoint.disabled_at.is_(None),
                    User.status == "active",
                    WebhookDelivery.next_attempt_at <= now,
                    WebhookDelivery.attempts < _MAX_ATTEMPTS,
                )
                .order_by(WebhookDelivery.next_attempt_at, WebhookDelivery.id)
                .limit(16)
                .with_for_update(of=WebhookDelivery, skip_locked=True)
            )
        ).all()
        for delivery, _ in rows:
            delivery.attempts += 1
            delivery.next_attempt_at = now + timedelta(seconds=30)
        # Recover a final attempt whose worker stopped before recording its outcome.
        await db.execute(
            update(WebhookDelivery)
            .where(
                WebhookDelivery.next_attempt_at <= now,
                WebhookDelivery.attempts >= _MAX_ATTEMPTS,
            )
            .values(next_attempt_at=None, failed_at=now)
        )
        await db.execute(
            delete(WebhookDelivery).where(
                (WebhookDelivery.delivered_at < now - timedelta(days=7))
                | (WebhookDelivery.failed_at < now - timedelta(days=7))
            )
        )

    async def deliver(delivery: WebhookDelivery, endpoint: WebhookEndpoint) -> None:
        body = json.dumps(delivery.event, separators=(",", ":"), sort_keys=True).encode()
        timestamp = int(datetime.now(UTC).timestamp())
        signed = signature(
            endpoint_secret(master, endpoint.project_id, endpoint.id), timestamp, body
        )
        try:
            async with asyncio.timeout(8):
                delivered = await post_endpoint(
                    endpoint.url,
                    body,
                    {
                        "Content-Type": "application/json",
                        "X-Dialo-Signature": signed,
                        "X-Dialo-Delivery": str(delivery.id),
                    },
                )
        except (httpx.HTTPError, TimeoutError, ValueError, OSError):
            delivered = False
        finished = datetime.now(UTC)
        failed = delivery.attempts >= _MAX_ATTEMPTS and not delivered
        next_attempt = (
            None if delivered or failed else finished + timedelta(seconds=2**delivery.attempts)
        )
        async with database.sessions.begin() as db:
            await db.execute(
                update(WebhookDelivery)
                .where(
                    WebhookDelivery.id == delivery.id,
                    WebhookDelivery.attempts == delivery.attempts,
                    WebhookDelivery.next_attempt_at.is_not(None),
                )
                .values(
                    next_attempt_at=next_attempt,
                    delivered_at=finished if delivered else None,
                    failed_at=finished if failed else None,
                )
            )

    await asyncio.gather(*(deliver(delivery, endpoint) for delivery, endpoint in rows))
    return len(rows)


async def run_delivery(database: Database, master: SecretStr) -> None:
    while True:
        try:
            await deliver_batch(database, master)
        except SQLAlchemyError:
            _logger.warning("webhook_delivery_database_unavailable")
        await asyncio.sleep(1)
