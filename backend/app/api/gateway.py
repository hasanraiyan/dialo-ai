from contextlib import suppress
from datetime import UTC, datetime
from typing import Annotated, cast
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Request, WebSocket, WebSocketDisconnect
from sqlalchemy import select
from starlette.websockets import WebSocketState

from app.auth.http import Current, Db
from app.db.session import Database
from app.gateway.models import CallJob, Device
from app.gateway.schemas import (
    TERMINAL_CALL_STATUSES,
    CallEventIn,
    CallJobStatusOut,
    CallResultIn,
    DeviceHeartbeatRequest,
    DeviceHeartbeatResponse,
    DeviceReconcileRequest,
    DeviceReconcileResponse,
    DeviceRegisterRequest,
    DeviceRegisterResponse,
    DeviceStatusOut,
    DeviceSummaryOut,
    PendingCallJobOut,
)
from app.gateway.service import (
    DeviceConnectionHub,
    authenticate_device,
    get_device_status,
    list_pending_jobs_for_device,
    list_user_devices,
    reconcile_device_calls,
    record_call_event,
    register_device,
    revoke_device,
    store_call_result,
    sync_device_readiness,
    to_call_job_status,
)
from app.media.endpoint import connect_destination, resolve_destination
from app.media.relay import relay

router = APIRouter(prefix="/api/v1/gateway", tags=["gateway"])


def _extract_device_token(request: Request) -> str | None:
    header = request.headers.get("x-device-token")
    if header:
        return header.strip()
    auth = request.headers.get("authorization")
    if auth:
        scheme, _, value = auth.partition(" ")
        if scheme.lower() == "bearer" and value.startswith("dloc_"):
            return value.strip()
    return None


async def current_device(request: Request, db: Db) -> Device:
    token = _extract_device_token(request)
    if not token:
        raise HTTPException(401, headers={"WWW-Authenticate": "Bearer"})
    device = await authenticate_device(db, token)
    if device is None:
        raise HTTPException(401, headers={"WWW-Authenticate": "Bearer"})
    return device


CurrentDevice = Annotated[Device, Depends(current_device)]


def get_hub(request: Request) -> DeviceConnectionHub:
    hub = getattr(request.app.state, "gateway_hub", None)
    if not isinstance(hub, DeviceConnectionHub):
        hub = DeviceConnectionHub()
        request.app.state.gateway_hub = hub
    return hub


@router.post("/devices/register", response_model=DeviceRegisterResponse, status_code=201)
async def register_device_endpoint(
    payload: DeviceRegisterRequest,
    principal: Current,
    db: Db,
) -> DeviceRegisterResponse:
    return await register_device(db, principal.user.id, payload)


@router.get("/devices", response_model=list[DeviceSummaryOut])
async def list_devices_endpoint(principal: Current, db: Db) -> list[DeviceSummaryOut]:
    return await list_user_devices(db, principal.user.id)


@router.get("/devices/{device_id}/status", response_model=DeviceStatusOut)
async def device_status_endpoint(
    device_id: UUID,
    principal: Current,
    db: Db,
) -> DeviceStatusOut:
    status = await get_device_status(db, principal.user.id, device_id)
    if status is None:
        raise HTTPException(404, detail="Device not found")
    return status


@router.post("/devices/{device_id}/revoke", status_code=204)
async def revoke_device_endpoint(
    device_id: UUID,
    principal: Current,
    db: Db,
) -> None:
    revoked = await revoke_device(db, principal.user.id, device_id)
    if not revoked:
        raise HTTPException(404, detail="Device not found")


@router.post("/device/heartbeat", response_model=DeviceHeartbeatResponse)
async def device_heartbeat_endpoint(
    payload: DeviceHeartbeatRequest,
    device: CurrentDevice,
    db: Db,
) -> DeviceHeartbeatResponse:
    updated, pending = await sync_device_readiness(db, device, payload, online=True)
    return DeviceHeartbeatResponse(
        device_id=updated.id,
        server_time=datetime.now(UTC),
        pending_jobs=pending,
    )


@router.get("/device/jobs/pending", response_model=list[PendingCallJobOut])
async def pending_jobs_endpoint(
    device: CurrentDevice,
    db: Db,
) -> list[PendingCallJobOut]:
    jobs = await list_pending_jobs_for_device(db, device.id)
    await db.commit()
    return jobs


@router.post("/device/jobs/{call_id}/events", response_model=CallJobStatusOut)
async def post_call_event_endpoint(
    call_id: UUID,
    payload: CallEventIn,
    device: CurrentDevice,
    db: Db,
) -> CallJobStatusOut:
    job = await record_call_event(db, device, call_id, payload)
    if job is None:
        raise HTTPException(404, detail="Call job not found")
    return to_call_job_status(job)


@router.post("/device/jobs/{call_id}/result", status_code=204)
async def post_call_result_endpoint(
    call_id: UUID,
    payload: CallResultIn,
    device: CurrentDevice,
    db: Db,
) -> None:
    res = await store_call_result(db, device, call_id, payload)
    if res is None:
        raise HTTPException(404, detail="Call job not found")


@router.post("/device/reconcile", response_model=DeviceReconcileResponse)
async def reconcile_device_endpoint(
    payload: DeviceReconcileRequest,
    device: CurrentDevice,
    db: Db,
) -> DeviceReconcileResponse:
    reconciled = await reconcile_device_calls(db, device, payload)
    return DeviceReconcileResponse(reconciled_call_ids=reconciled)


async def _authenticate_ws(ws: WebSocket, *, allow_query: bool) -> Device | None:
    token = ws.headers.get("x-device-token") or (
        ws.query_params.get("token") if allow_query else None
    )
    if not token:
        auth = ws.headers.get("authorization", "")
        scheme, _, value = auth.partition(" ")
        if scheme.lower() == "bearer":
            token = value
    if not token:
        return None
    database = cast(Database, ws.app.state.database)
    async with database.sessions() as db:
        return await authenticate_device(db, token.strip())


@router.websocket("/device/ws")
async def device_websocket_endpoint(ws: WebSocket) -> None:
    device = await _authenticate_ws(ws, allow_query=True)
    if device is None:
        await ws.close(code=4401)
        return
    database = cast(Database, ws.app.state.database)

    hub: DeviceConnectionHub | None = getattr(ws.app.state, "gateway_hub", None)
    if hub is None:
        hub = DeviceConnectionHub()
        ws.app.state.gateway_hub = hub

    await ws.accept()
    native_calls = ws.headers.get("x-dialo-call-modes") == "native"
    try:
        await hub.register(device.id, ws, native_calls=native_calls)
        while True:
            msg = await ws.receive_json()
            if not isinstance(msg, dict):
                continue
            msg_type = msg.get("type")
            if msg_type == "ping":
                await ws.send_json({"type": "pong", "server_time": datetime.now(UTC).isoformat()})
            elif msg_type == "readiness":
                raw_data = msg.get("data")
                if isinstance(raw_data, dict):
                    hb = DeviceHeartbeatRequest.model_validate(raw_data)
                    async with database.sessions() as db:
                        if not await hub.owns_socket(device.id, ws, db, renew=True):
                            break
                        current = await db.get(Device, device.id)
                        if current is None:
                            break
                        _, pending = await sync_device_readiness(
                            db, current, hb, online=True, native_calls=native_calls
                        )
                    if pending:
                        await ws.send_json(
                            {
                                "type": "pending_jobs",
                                "jobs": [j.model_dump(mode="json") for j in pending],
                            }
                        )
            elif msg_type == "call_event":
                raw_call_id = msg.get("call_id")
                raw_data = msg.get("data")
                if isinstance(raw_call_id, str) and isinstance(raw_data, dict):
                    ev = CallEventIn.model_validate(raw_data)
                    async with database.sessions() as db:
                        if not await hub.owns_socket(device.id, ws, db):
                            break
                        await record_call_event(db, device, UUID(raw_call_id), ev)
            elif msg_type == "call_result":
                raw_call_id = msg.get("call_id")
                raw_data = msg.get("data")
                if isinstance(raw_call_id, str) and isinstance(raw_data, dict):
                    res = CallResultIn.model_validate(raw_data)
                    async with database.sessions() as db:
                        if not await hub.owns_socket(device.id, ws, db):
                            break
                        await store_call_result(db, device, UUID(raw_call_id), res)
            elif msg_type == "rpc_response":
                raw_req_id = msg.get("request_id")
                if isinstance(raw_req_id, str):
                    async with database.sessions() as db:
                        if not await hub.owns_socket(device.id, ws, db):
                            break
                        hub.resolve_request(device.id, raw_req_id, msg)
    except WebSocketDisconnect:
        pass
    finally:
        async with database.sessions() as db:
            await hub.disconnect_socket(device.id, ws, db)
        if ws.client_state != WebSocketState.DISCONNECTED:
            with suppress(Exception):
                await ws.close()


@router.websocket("/device/media/{call_id}")
async def device_media_websocket_endpoint(ws: WebSocket, call_id: UUID) -> None:
    device = await _authenticate_ws(ws, allow_query=False)
    if device is None:
        await ws.close(code=4401)
        return
    database = cast(Database, ws.app.state.database)
    async with database.sessions() as db:
        job = await db.scalar(
            select(CallJob).where(
                CallJob.call_id == call_id,
                CallJob.device_id == device.id,
                CallJob.mode == "external_media",
            )
        )
    if (
        job is None
        or not job.media_url
        or job.stream_id is None
        or job.status in TERMINAL_CALL_STATUSES
    ):
        await ws.close(code=1008)
        return
    try:
        destination = await resolve_destination(job.media_url)
        await ws.accept()
        async with await connect_destination(destination) as external:
            await relay(ws, external, call_id=str(job.call_id), stream_id=str(job.stream_id))
    except (WebSocketDisconnect, ValueError, OSError):
        pass
    finally:
        if ws.client_state != WebSocketState.DISCONNECTED:
            with suppress(Exception):
                await ws.close()
