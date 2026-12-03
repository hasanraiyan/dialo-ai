import asyncio
from contextlib import suppress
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
    context = request_id_context.set(request_id)
    closure = LiveError("provider_disconnected")
    try:
        await websocket.accept(
            headers=[
                (b"x-request-id", request_id.encode("ascii")),
                (b"x-dialo-inference-id", str(inference_id).encode("ascii")),
            ]
        )
        try:
            async with asyncio.timeout(8):
                setup = parse_setup(await receive_client(websocket))
        except TimeoutError:
            raise LiveError("setup_timeout") from None
        target = await target_for(credits, setup, websocket.app.state.live_timeout)
        await credits.reserve(
            user_id=principal.user.id,
            request_id=inference_id,
            model_id=setup.public_model,
            capability=Capability.LIVE,
            maximum=target.remaining_headroom({}),
            duration_seconds=target.duration,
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
            if (
                websocket.application_state == WebSocketState.CONNECTED
                and websocket.client_state != WebSocketState.DISCONNECTED
            ):
                with CancelScope(shield=True), suppress(WebSocketDisconnect, OSError, TimeoutError):
                    async with asyncio.timeout(2):
                        await websocket.close(code=closure.close_code, reason=closure.code)
        finally:
            request_id_context.reset(context)
