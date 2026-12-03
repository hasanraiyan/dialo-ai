import asyncio
import hashlib
import re
from collections.abc import Awaitable, Callable
from datetime import UTC, datetime
from typing import cast

from anyio import CancelScope
from fastapi import APIRouter, Request
from sqlalchemy.exc import SQLAlchemyError
from starlette.exceptions import HTTPException
from starlette.requests import ClientDisconnect
from starlette.responses import JSONResponse, Response

from app.api.chat import error_reply
from app.auth.http import Db, current_principal, get_auth
from app.auth.types import InvalidCredential
from app.catalogue.adapters import ProviderError
from app.catalogue.secrets import CredentialUnavailable
from app.catalogue.service import ModelUnavailable
from app.credits.service import Credits
from app.credits.wallet import CreditError
from app.images.adapter import ImageAdapter
from app.images.protocol import parse_request
from app.images.service import ImageFlight, prepare

router = APIRouter(prefix="/v1/images", tags=["inference"])


def idempotency(request: Request) -> str | None:
    header = request.headers.getlist("idempotency-key")
    if not header:
        return None
    if len(header) != 1 or not re.fullmatch(r"[A-Za-z0-9._:-]{1,128}", header[0]):
        raise CreditError("invalid_image_payload")
    return hashlib.sha256(header[0].encode("ascii")).hexdigest()


async def disconnect(request: Request) -> None:
    while (await request.receive())["type"] != "http.disconnect":
        pass


async def run(request: Request, db: Db, *, edit: bool) -> Response:
    try:
        auth = get_auth(request)
        principal = await current_principal(request, auth, db)
        payload = await parse_request(request, edit=edit)
        credits = cast(Credits, request.app.state.credits)
        adapters = cast(dict[str, ImageAdapter], request.app.state.image_adapters)
        flight = await prepare(
            credits,
            adapters,
            principal,
            payload,
            request.app.state.image_timeout,
            idempotency(request),
        )
    except (
        HTTPException,
        InvalidCredential,
        CreditError,
        CredentialUnavailable,
        ModelUnavailable,
        ClientDisconnect,
    ) as error:
        return error_reply(error)

    async def check() -> None:
        async with credits.sessions() as session:
            await auth.authenticate_identity(session, principal.identity)

    return await execute(request, flight, check)


async def execute(
    request: Request, flight: ImageFlight, check: Callable[[], Awaitable[None]]
) -> Response:
    async def recheck() -> None:
        while True:
            await asyncio.sleep(5)
            await check()

    job = asyncio.create_task(flight.run(check))
    client = asyncio.create_task(disconnect(request))
    authorization = asyncio.create_task(recheck())
    tasks = (job, client, authorization)
    payload = None
    failure: Exception | None = None
    try:
        await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
        if job.done():
            payload = job.result()
        elif authorization.done():
            authorization.result()
        else:
            failure = ProviderError("client_disconnected")
    except (CreditError, ProviderError, InvalidCredential, SQLAlchemyError, OSError) as error:
        failure = error
    finally:
        with CancelScope(shield=True):
            for task in tasks:
                if not task.done():
                    task.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)
            accounted = await flight.finalize()
    headers = {"Cache-Control": "no-store", "X-Dialo-Inference-ID": str(flight.id)}
    if failure is not None or not accounted or payload is None:
        problem = failure or ProviderError("accounting_unavailable")
        if isinstance(problem, (SQLAlchemyError, OSError)):
            problem = ProviderError("authorization_unavailable")
        response = error_reply(problem)
        response.headers.update(headers)
        return response
    return JSONResponse(
        {"created": int(datetime.now(UTC).timestamp()), "data": [{"b64_json": payload}]},
        headers=headers,
    )


@router.post("/generations")
async def generate(request: Request, db: Db) -> Response:
    return await run(request, db, edit=False)


@router.post("/edits")
async def edit(request: Request, db: Db) -> Response:
    return await run(request, db, edit=True)
