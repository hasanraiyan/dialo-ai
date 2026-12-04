import asyncio
from contextlib import suppress
from datetime import UTC, datetime
from typing import cast

from anyio import CancelScope
from fastapi import APIRouter, WebSocket
from sqlalchemy.exc import SQLAlchemyError
from starlette.responses import JSONResponse
from starlette.websockets import WebSocketDisconnect, WebSocketState

from app.auth.service import AuthService
from app.auth.types import Client, InvalidCredential
from app.catalogue.schemas import Capability
from app.catalogue.secrets import CredentialUnavailable
from app.catalogue.service import ModelUnavailable
from app.core.identifiers import new_uuid7
from app.core.logging import request_id_context
from app.core.middleware import request_id_from_scope
from app.credits.service import Credits
from app.credits.wallet import CreditError
from app.live.protocol import LiveError, parse_setup
from app.live.service import LiveSession, live_error, receive_client, target_for
from app.live.upstream import Connector
from app.observability.service import parse_trace_context, schedule_backend_span

router = APIRouter()


async def deny(websocket: WebSocket, status: int, reason: str) -> None:
    if "websocket.http.response" in websocket.scope.get("extensions", {}):
        headers = {"WWW-Authenticate": "Bearer"} if status == 401 else {}
        await websocket.send_denial_response(
            JSONResponse({"error": {"code": reason}}, status_code=status, headers=headers)
        )
    else:
        await websocket.close(code=1008, reason=reason)


@router.websocket("/v1/live")
async def live(websocket: WebSocket) -> None:
    credentials = websocket.headers.getlist("authorization")
    if websocket.scope["query_string"]:
        await deny(websocket, 400, "invalid_handshake")
        return
    if len(credentials) != 1:
        await deny(websocket, 401, "session_ended")
        return
    scheme, _, token = credentials[0].partition(" ")
    if scheme.lower() != "bearer" or not token:
        await deny(websocket, 401, "session_ended")
        return
    auth = cast(AuthService | None, websocket.app.state.auth)
    if auth is None:
        await deny(websocket, 503, "live_unavailable")
        return
    credits = cast(Credits, websocket.app.state.credits)
    try:
        async with credits.sessions() as db:
            principal = await auth.authenticate(db, token)
    except InvalidCredential:
        await deny(websocket, 401, "session_ended")
        return
    except (SQLAlchemyError, TimeoutError, OSError):
        await deny(websocket, 503, "live_unavailable")
        return
    if principal.session.client != Client.ANDROID:
        await deny(websocket, 403, "android_required")
        return

    async def check() -> None:
        async with credits.sessions() as db:
            await auth.authenticate_identity(db, principal.identity)

    request_id = request_id_from_scope(websocket.scope)
    inference_id = new_uuid7()
    backend_span_id = new_uuid7()
    trace_id, parent_span_id = parse_trace_context(
        websocket.headers.getlist("x-dialo-trace-id"),
        websocket.headers.getlist("x-dialo-parent-span-id"),
    )
    trace_started_at = datetime.now(UTC)
    public_model: str | None = None
    provider_id: str | None = None
    succeeded = False
    session: LiveSession | None = None
    context = request_id_context.set(request_id)
    closure = LiveError("provider_disconnected")
    try:
        await websocket.accept(
            headers=[
                (b"x-request-id", request_id.encode("ascii")),
                (b"x-dialo-inference-id", str(inference_id).encode("ascii")),
                (b"x-dialo-trace-id", str(trace_id).encode("ascii")),
                (b"x-dialo-backend-span-id", str(backend_span_id).encode("ascii")),
            ]
        )
        try:
            async with asyncio.timeout(8):
                setup = parse_setup(await receive_client(websocket))
        except TimeoutError:
            raise LiveError("setup_timeout") from None
        public_model = setup.public_model
        target = await target_for(credits, setup, websocket.app.state.live_timeout)
        provider_id = target.route.provider_id
        await credits.reserve(
            user_id=principal.user.id,
            request_id=inference_id,
            model_id=setup.public_model,
            capability=Capability.LIVE,
            maximum=target.remaining_headroom({}),
            duration_seconds=target.duration,
            route=target.route,
            credential=target.credential,
        )
        connector = cast(Connector, websocket.app.state.live_connector)
        session = LiveSession(
            websocket,
            credits,
            connector,
            principal.user.id,
            inference_id,
            setup,
            target,
            check,
            websocket.app.state.live_idle_timeout,
        )
        await session.run()
        succeeded = True
    except WebSocketDisconnect:
        return
    except ModelUnavailable:
        closure = LiveError("model_unavailable")
    except CredentialUnavailable:
        closure = LiveError("provider_unavailable")
    except (LiveError, CreditError, InvalidCredential, SQLAlchemyError, TimeoutError, OSError) as e:
        closure = live_error(e)
    finally:
        try:
            schedule_backend_span(
                websocket.app.state.trace_sessions,
                principal.user.id,
                trace_id,
                backend_span_id,
                parent_span_id,
                "live.inference",
                trace_started_at,
                datetime.now(UTC),
                "ok"
                if succeeded
                else "unknown"
                if closure.code == "provider_disconnected"
                else "error",
                public_model,
                provider_id,
                {str(unit): amount for unit, amount in session.totals.items()}
                if session is not None
                else None,
                None if succeeded or closure.code == "provider_disconnected" else closure.code,
                websocket.app.state.trace_retention_days,
                correlation_id=inference_id,
                sample_rate=websocket.app.state.trace_sample_rate,
            )
            if (
                websocket.application_state == WebSocketState.CONNECTED
                and websocket.client_state != WebSocketState.DISCONNECTED
            ):
                with CancelScope(shield=True), suppress(WebSocketDisconnect, OSError, TimeoutError):
                    async with asyncio.timeout(2):
                        await websocket.close(code=closure.close_code, reason=closure.code)
        finally:
            request_id_context.reset(context)
