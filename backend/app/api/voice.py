from datetime import datetime
from hashlib import sha256
from typing import Annotated, Literal
from uuid import UUID

from fastapi import APIRouter, Depends, Header, HTTPException, Query
from pydantic import BaseModel, ConfigDict, Field, StringConstraints
from sqlalchemy import Select, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.api.gateway import get_hub
from app.auth.http import Db, no_store
from app.core.errors import ErrorEnvelope
from app.core.identifiers import new_uuid7
from app.developer.models import ProjectDeviceGrant
from app.developer.security import VoiceIdentity, VoicePrincipal, granted_device
from app.gateway.models import CallEvent, CallJob, Device
from app.gateway.schemas import CallJobStatusOut, DeviceSimOut, DeviceStatusOut, DeviceSummaryOut
from app.gateway.service import (
    DeviceConnectionHub,
    get_device_status,
    list_user_devices,
    to_call_job_status,
)
from app.media.endpoint import resolve_destination, resolve_public_endpoint
from app.telephony.service import IdempotencyConflict, cancel_call, create_call

router = APIRouter(
    prefix="/api/v1",
    tags=["voice"],
    dependencies=[Depends(no_store)],
    responses={code: {"model": ErrorEnvelope} for code in (401, 403, 404, 409, 422)},
)
Hub = Annotated[DeviceConnectionHub, Depends(get_hub)]


def device_read_scope(principal: VoicePrincipal) -> None:
    key, _ = principal
    if "devices:read" not in key.scopes:
        raise HTTPException(403, "Missing devices:read scope")


Readable = Annotated[None, Depends(device_read_scope)]


def device_grants(principal: VoiceIdentity) -> Select[tuple[UUID]]:
    key, project = principal
    allowed = select(ProjectDeviceGrant.device_id).where(
        ProjectDeviceGrant.project_id == project.id
    )
    if key.device_id is not None:
        allowed = allowed.where(ProjectDeviceGrant.device_id == key.device_id)
    return allowed


@router.get("/devices")
async def list_devices(principal: VoicePrincipal, db: Db, _: Readable) -> list[DeviceSummaryOut]:
    project = principal[1]
    return await list_user_devices(db, project.owner_id, allowed_ids=device_grants(principal))


@router.get("/devices/{device_id}")
async def get_device(
    device_id: UUID, principal: VoicePrincipal, db: Db, _: Readable
) -> DeviceSummaryOut:
    project = principal[1]
    allowed = device_grants(principal).where(ProjectDeviceGrant.device_id == device_id)
    devices = await list_user_devices(db, project.owner_id, allowed_ids=allowed)
    if not devices:
        raise HTTPException(404, "Device not found")
    return devices[0]


@router.get("/devices/{device_id}/sims")
async def device_sims(
    device_id: UUID, principal: VoicePrincipal, db: Db, _: Readable
) -> list[DeviceSimOut]:
    return (await get_device(device_id, principal, db, None)).sims


@router.get("/devices/{device_id}/status")
async def device_status(
    device_id: UUID, principal: VoicePrincipal, db: Db, _: Readable
) -> DeviceStatusOut:
    key, project = principal
    if key.device_id is not None and key.device_id != device_id:
        raise HTTPException(404, "Device not found")
    await granted_device(db, project, device_id)
    status = await get_device_status(db, project.owner_id, device_id)
    if status is None:
        raise HTTPException(404, "Device not found")
    return status


class DeviceCapabilities(DeviceStatusOut):
    supports_native_calls: bool


@router.get("/devices/{device_id}/capabilities")
async def device_capabilities(
    device_id: UUID, principal: VoicePrincipal, db: Db, hub: Hub, _: Readable
) -> DeviceCapabilities:
    status = await device_status(device_id, principal, db, None)
    return DeviceCapabilities(
        **status.model_dump(), supports_native_calls=await hub.native_available(device_id, db)
    )


class AgentInput(BaseModel):
    model_config = ConfigDict(extra="forbid")

    instructions: str = Field(min_length=1, max_length=10_000)
    language: str = Field(default="", max_length=64)


class MediaInput(BaseModel):
    model_config = ConfigDict(extra="forbid")

    url: str = Field(min_length=1, max_length=2048)
    direction: Literal["bidirectional"] = "bidirectional"
    encoding: Literal["pcm_s16le"] = "pcm_s16le"
    sample_rate: Literal[16000] = 16000


class PlayInput(BaseModel):
    model_config = ConfigDict(extra="forbid")

    url: str = Field(min_length=1, max_length=2048)


class CallInput(BaseModel):
    model_config = ConfigDict(extra="forbid")

    # Accept E.164 international numbers (+...) and 3-15 digit local/carrier shortcodes (e.g. 1991).
    to: Annotated[str, StringConstraints(pattern=r"^(\+[1-9][0-9]{3,14}|[1-9][0-9]{2,14})$")]
    device_id: UUID
    sim_id: str | None = Field(default=None, min_length=1, max_length=120)
    mode: Literal["native", "managed_ai", "external_media"] = "native"
    agent: AgentInput | None = None
    media: MediaInput | None = None
    if_busy: Literal["reject", "queue"] = "reject"
    max_duration_seconds: int = Field(default=180, ge=30, le=300)


class PublicCall(CallJobStatusOut):
    id: UUID
    mode: str
    created_at: datetime


class CallPage(BaseModel):
    calls: list[PublicCall]
    next_cursor: UUID | None = None


class PublicEvent(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: UUID
    seq: int
    event_type: str
    status: str
    phone_state: str
    agent_state: str
    created_at: datetime


def show_call(job: CallJob) -> PublicCall:
    return PublicCall(
        **to_call_job_status(job).model_dump(),
        id=job.call_id,
        mode=job.mode,
        created_at=job.created_at,
    )


def require_scope(principal: VoiceIdentity, scope: str) -> None:
    if scope not in principal[0].scopes:
        raise HTTPException(403, f"Missing {scope} scope")


def scoped_calls(principal: VoiceIdentity) -> Select[tuple[CallJob]]:
    key, project = principal
    query = (
        select(CallJob)
        .join(Device, Device.id == CallJob.device_id)
        .join(
            ProjectDeviceGrant,
            (ProjectDeviceGrant.device_id == CallJob.device_id)
            & (ProjectDeviceGrant.project_id == project.id),
        )
        .where(
            CallJob.project_id == project.id,
            CallJob.user_id == project.owner_id,
            Device.user_id == project.owner_id,
            Device.revoked_at.is_(None),
        )
    )
    if key.device_id is not None:
        query = query.where(CallJob.device_id == key.device_id)
    return query


async def voice_job(db: AsyncSession, principal: VoiceIdentity, call_id: UUID) -> CallJob:
    job = await db.scalar(scoped_calls(principal).where(CallJob.call_id == call_id))
    if job is None:
        raise HTTPException(404, "Call not found")
    return job


@router.post("/calls", status_code=202)
async def make_call(
    payload: CallInput,
    principal: VoicePrincipal,
    db: Db,
    hub: Hub,
    idempotency_key: Annotated[str | None, Header(min_length=1, max_length=128)] = None,
) -> PublicCall:
    require_scope(principal, "calls:create")
    key, project = principal
    if key.device_id is not None and key.device_id != payload.device_id:
        raise HTTPException(404, "Device not found")
    device = await granted_device(db, project, payload.device_id)
    if not device.default_dialer or not device.remote_calling_enabled:
        raise HTTPException(409, "The device is not enabled for remote calling")
    if (payload.mode == "managed_ai") != (payload.agent is not None):
        raise HTTPException(422, "An agent is required only for managed AI calls")
    if (payload.mode == "external_media") != (payload.media is not None):
        raise HTTPException(422, "Media configuration is required only for external media calls")

    media_url: str | None = None
    stream_id: UUID | None = None
    if payload.media is not None:
        if not device.audio_helper_ready:
            raise HTTPException(409, "The device audio helper is not ready")
        try:
            await resolve_destination(payload.media.url)
        except ValueError as error:
            raise HTTPException(422, str(error)) from None
        media_url = payload.media.url
        stream_id = new_uuid7()

    objective = payload.agent.instructions.strip() if payload.agent else ""
    language = payload.agent.language if payload.agent else ""
    fingerprint = sha256(payload.model_dump_json().encode()).digest()
    try:
        created = await create_call(
            db,
            hub,
            user_id=project.owner_id,
            client_id=str(key.id),
            grant_id=None,
            scopes={"calls:write"},
            require_call_approval=False,
            phone_number=payload.to,
            objective=objective,
            language=language,
            max_duration_seconds=payload.max_duration_seconds,
            if_busy=payload.if_busy,
            device_id=str(payload.device_id),
            sim_id=payload.sim_id,
            idempotency_key=idempotency_key,
            project_id=project.id,
            request_fingerprint=fingerprint,
            mode=payload.mode,
            media_url=media_url,
            stream_id=stream_id,
        )
    except IdempotencyConflict as error:
        raise HTTPException(409, str(error)) from None
    except ValueError as error:
        raise HTTPException(422, str(error)) from None
    return show_call(await voice_job(db, principal, UUID(str(created["call_id"]))))


@router.get("/calls")
async def list_calls(
    principal: VoicePrincipal,
    db: Db,
    limit: Annotated[int, Query(ge=1, le=100)] = 20,
    before: UUID | None = None,
) -> CallPage:
    require_scope(principal, "calls:read")
    query = scoped_calls(principal).order_by(CallJob.call_id.desc()).limit(limit + 1)
    if before is not None:
        query = query.where(CallJob.call_id < before)
    jobs = (await db.scalars(query)).all()
    return CallPage(
        calls=[show_call(job) for job in jobs[:limit]],
        next_cursor=jobs[limit - 1].call_id if len(jobs) > limit else None,
    )


@router.get("/calls/{call_id}")
async def get_call(call_id: UUID, principal: VoicePrincipal, db: Db) -> PublicCall:
    require_scope(principal, "calls:read")
    return show_call(await voice_job(db, principal, call_id))


@router.get("/calls/{call_id}/events")
async def call_events(
    call_id: UUID,
    principal: VoicePrincipal,
    db: Db,
    limit: Annotated[int, Query(ge=1, le=100)] = 20,
    after: UUID | None = None,
) -> list[PublicEvent]:
    require_scope(principal, "calls:read")
    job = await voice_job(db, principal, call_id)
    query = (
        select(CallEvent)
        .where(CallEvent.call_id == job.call_id)
        .order_by(CallEvent.id)
        .limit(limit)
    )
    if after is not None:
        query = query.where(CallEvent.id > after)
    return [PublicEvent.model_validate(event) for event in await db.scalars(query)]


async def control_call(
    db: AsyncSession,
    hub: DeviceConnectionHub,
    principal: VoiceIdentity,
    call_id: UUID,
    allowed_statuses: frozenset[str],
) -> PublicCall:
    require_scope(principal, "calls:control")
    project = principal[1]
    await voice_job(db, principal, call_id)
    try:
        await cancel_call(
            db,
            hub,
            user_id=project.owner_id,
            scopes={"calls:write"},
            call_id=str(call_id),
            project_id=project.id,
            allowed_statuses=allowed_statuses,
        )
    except ValueError as error:
        raise HTTPException(409, str(error)) from None
    return show_call(await voice_job(db, principal, call_id))


@router.post("/calls/{call_id}/cancel")
async def cancel(call_id: UUID, principal: VoicePrincipal, db: Db, hub: Hub) -> PublicCall:
    return await control_call(
        db, hub, principal, call_id, frozenset({"accepted", "awaiting_approval", "queued"})
    )


@router.post("/calls/{call_id}/hangup")
async def hangup(call_id: UUID, principal: VoicePrincipal, db: Db, hub: Hub) -> PublicCall:
    return await control_call(
        db, hub, principal, call_id, frozenset({"dialing", "ringing", "in_progress"})
    )


@router.post("/calls/{call_id}/play", status_code=202)
async def play_call_audio(
    call_id: UUID, payload: PlayInput, principal: VoicePrincipal, db: Db, hub: Hub
) -> PublicCall:
    require_scope(principal, "calls:control")
    job = await voice_job(db, principal, call_id)
    if job.status not in {"dialing", "ringing", "in_progress"}:
        raise HTTPException(409, "Audio can only be played into an active call")
    device = await db.get(Device, job.device_id)
    if device is None or not device.audio_helper_ready:
        raise HTTPException(409, "The device audio helper is not ready")
    try:
        await resolve_public_endpoint(payload.url, scheme="https")
    except ValueError as error:
        raise HTTPException(422, str(error)) from None
    sent = await hub.send_command(
        job.device_id,
        {"type": "play_audio", "call_id": str(job.call_id), "url": payload.url},
        require_native=True,
    )
    if not sent:
        raise HTTPException(409, "The device is not connected")
    return show_call(job)
