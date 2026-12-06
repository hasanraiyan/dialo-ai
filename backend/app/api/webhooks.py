from datetime import UTC, datetime
from uuid import UUID

from fastapi import APIRouter, HTTPException, Request, Response
from pydantic import BaseModel, ConfigDict, Field, SecretStr
from sqlalchemy import select, update

from app.api.developer import Project
from app.auth.http import Db, no_store
from app.core.identifiers import new_uuid7
from app.media.endpoint import resolve_public_endpoint
from app.webhooks.delivery import endpoint_secret
from app.webhooks.models import WebhookDelivery, WebhookEndpoint

router = APIRouter(prefix="/api/v1/projects/{project_id}/webhooks", tags=["developer webhooks"])


class EndpointInput(BaseModel):
    model_config = ConfigDict(extra="forbid")

    url: str = Field(min_length=1, max_length=2048)


class EndpointOut(EndpointInput):
    model_config = ConfigDict(from_attributes=True)

    id: UUID
    created_at: datetime
    disabled_at: datetime | None


class IssuedEndpoint(EndpointOut):
    secret: str


class DeliveryOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: UUID
    event: dict[str, object]
    attempts: int
    next_attempt_at: datetime | None
    delivered_at: datetime | None
    failed_at: datetime | None


def _master(request: Request) -> SecretStr:
    key = request.app.state.settings.webhook_signing_key
    if not isinstance(key, SecretStr):
        raise HTTPException(503, "Webhook signing is not configured")
    return key


async def _endpoint(db: Db, project_id: UUID, endpoint_id: UUID) -> WebhookEndpoint:
    endpoint = await db.scalar(
        select(WebhookEndpoint).where(
            WebhookEndpoint.id == endpoint_id, WebhookEndpoint.project_id == project_id
        )
    )
    if endpoint is None:
        raise HTTPException(404, "Webhook endpoint not found")
    return endpoint


@router.get("")
async def list_endpoints(project: Project, db: Db) -> list[EndpointOut]:
    endpoints = await db.scalars(
        select(WebhookEndpoint)
        .where(WebhookEndpoint.project_id == project.id)
        .order_by(WebhookEndpoint.created_at.desc())
        .limit(100)
    )
    return [EndpointOut.model_validate(endpoint) for endpoint in endpoints]


@router.post("", status_code=201)
async def create_endpoint(
    project: Project, db: Db, payload: EndpointInput, request: Request, response: Response
) -> IssuedEndpoint:
    master = _master(request)
    try:
        await resolve_public_endpoint(payload.url, scheme="https")
    except (ValueError, OSError, TimeoutError):
        raise HTTPException(422, "Use a public HTTPS webhook endpoint") from None
    await db.refresh(project, with_for_update=True)
    active = (
        await db.scalars(
            select(WebhookEndpoint.id)
            .where(WebhookEndpoint.project_id == project.id, WebhookEndpoint.disabled_at.is_(None))
            .limit(5)
        )
    ).all()
    if len(active) >= 5:
        raise HTTPException(409, "A project can have up to five active webhook endpoints")
    endpoint = WebhookEndpoint(
        id=new_uuid7(), project_id=project.id, url=payload.url, created_at=datetime.now(UTC)
    )
    db.add(endpoint)
    await db.commit()
    no_store(response)
    return IssuedEndpoint(
        **EndpointOut.model_validate(endpoint).model_dump(),
        secret=endpoint_secret(master, project.id, endpoint.id),
    )


@router.delete("/{endpoint_id}", status_code=204)
async def disable_endpoint(endpoint_id: UUID, project: Project, db: Db) -> None:
    endpoint = await _endpoint(db, project.id, endpoint_id)
    if endpoint.disabled_at is None:
        endpoint.disabled_at = datetime.now(UTC)
        await db.execute(
            update(WebhookDelivery)
            .where(
                WebhookDelivery.endpoint_id == endpoint.id,
                WebhookDelivery.next_attempt_at.is_not(None),
            )
            .values(next_attempt_at=None, failed_at=endpoint.disabled_at)
        )
    await db.commit()


@router.get("/{endpoint_id}/deliveries")
async def list_deliveries(endpoint_id: UUID, project: Project, db: Db) -> list[DeliveryOut]:
    endpoint = await _endpoint(db, project.id, endpoint_id)
    records = await db.scalars(
        select(WebhookDelivery)
        .where(WebhookDelivery.endpoint_id == endpoint.id)
        .order_by(WebhookDelivery.id.desc())
        .limit(50)
    )
    return [DeliveryOut.model_validate(record) for record in records]


@router.post("/{endpoint_id}/deliveries/{delivery_id}/replay", status_code=202)
async def replay_delivery(
    endpoint_id: UUID, delivery_id: UUID, project: Project, db: Db, request: Request
) -> DeliveryOut:
    _master(request)
    endpoint = await _endpoint(db, project.id, endpoint_id)
    if endpoint.disabled_at is not None:
        raise HTTPException(409, "Webhook is disabled")
    record = await db.scalar(
        select(WebhookDelivery).where(
            WebhookDelivery.id == delivery_id, WebhookDelivery.endpoint_id == endpoint.id
        )
    )
    if record is None:
        raise HTTPException(404, "Webhook delivery not found")
    if record.failed_at is None:
        raise HTTPException(409, "Only failed deliveries can be replayed")
    replay = WebhookDelivery(
        id=new_uuid7(),
        endpoint_id=endpoint.id,
        event=record.event,
        next_attempt_at=datetime.now(UTC),
    )
    db.add(replay)
    await db.commit()
    return DeliveryOut.model_validate(replay)
