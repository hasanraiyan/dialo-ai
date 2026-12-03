from datetime import UTC, datetime
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Query, Request, Response

from app.auth.http import REFRESH_COOKIE, Auth, Current, Db, check_transport, no_store
from app.auth.schemas import (
    ChallengeRequest,
    ChallengeResponse,
    DeleteAccountRequest,
    GoogleLogin,
    Profile,
    RefreshRequest,
    SessionDetails,
    SessionTokens,
)
from app.auth.service import TokenPair
from app.auth.types import Client, InvalidCredential, Purpose

router = APIRouter(prefix="/api/v1", tags=["identity"], dependencies=[Depends(no_store)])


def _token_response(tokens: TokenPair, client: Client, response: Response) -> SessionTokens:
    refresh = tokens.refresh_token.get_secret_value()
    if client is Client.WEB:
        response.set_cookie(
            REFRESH_COOKIE,
            refresh,
            max_age=max(0, int((tokens.refresh_expires_at - datetime.now(UTC)).total_seconds())),
            expires=tokens.refresh_expires_at,
            secure=True,
            httponly=True,
            samesite="strict",
        )
    return SessionTokens(
        session_id=tokens.session_id,
        access_token=tokens.access_token.get_secret_value(),
        expires_in=tokens.expires_in,
        refresh_token=refresh if client is Client.ANDROID else None,
    )


def _clear_cookie(response: Response, client: Client) -> None:
    if client is Client.WEB:
        response.delete_cookie(REFRESH_COOKIE, secure=True, httponly=True, samesite="strict")


@router.post("/auth/challenge")
async def challenge(body: ChallengeRequest, request: Request, auth: Auth) -> ChallengeResponse:
    check_transport(request, auth, body.client)
    return ChallengeResponse(
        nonce=auth.tokens.challenge(body.client, Purpose.SIGN_IN),
        expires_in=auth.tokens.settings.challenge_seconds,
    )


@router.post("/auth/google", response_model_exclude_none=True)
async def google_login(
    body: GoogleLogin, request: Request, response: Response, auth: Auth, db: Db
) -> SessionTokens:
    check_transport(request, auth, body.client)
    tokens = await auth.sign_in(
        db, body.id_token.get_secret_value(), body.client, body.device_label
    )
    return _token_response(tokens, body.client, response)


@router.post("/auth/refresh", response_model_exclude_none=True)
async def refresh(
    body: RefreshRequest, request: Request, response: Response, auth: Auth, db: Db
) -> SessionTokens:
    check_transport(request, auth, body.client)
    credential = (
        body.refresh_token.get_secret_value()
        if body.refresh_token is not None
        else request.cookies.get(REFRESH_COOKIE)
    )
    if not credential:
        raise InvalidCredential
    tokens = await auth.refresh(db, credential, body.client)
    return _token_response(tokens, body.client, response)


@router.post("/auth/logout", status_code=204)
async def logout(
    request: Request, response: Response, principal: Current, auth: Auth, db: Db
) -> None:
    client = Client(principal.session.client)
    check_transport(request, auth, client)
    await auth.revoke(db, principal.identity, target=None)
    _clear_cookie(response, client)


@router.get("/me")
async def me(principal: Current) -> Profile:
    return Profile.model_validate(principal.user)


@router.post("/auth/deletion-challenge")
async def deletion_challenge(request: Request, principal: Current, auth: Auth) -> ChallengeResponse:
    client = Client(principal.session.client)
    check_transport(request, auth, client)
    return ChallengeResponse(
        nonce=auth.tokens.challenge(client, Purpose.DELETE_ACCOUNT, principal.session.id),
        expires_in=auth.tokens.settings.challenge_seconds,
    )


@router.delete("/me", status_code=204)
async def delete_account(
    body: DeleteAccountRequest,
    request: Request,
    response: Response,
    principal: Current,
    auth: Auth,
    db: Db,
) -> None:
    client = Client(principal.session.client)
    check_transport(request, auth, client)
    await auth.delete_account(db, principal.identity, client, body.id_token.get_secret_value())
    _clear_cookie(response, client)


@router.get("/sessions")
async def sessions(
    principal: Current,
    auth: Auth,
    db: Db,
    limit: Annotated[int, Query(ge=1, le=100)] = 50,
    offset: Annotated[int, Query(ge=0, le=100_000)] = 0,
) -> list[SessionDetails]:
    records = await auth.list_sessions(db, principal.user.id, limit, offset)
    return [SessionDetails.model_validate(record) for record in records]


@router.delete("/sessions/{session_id}", status_code=204)
async def revoke_session(
    session_id: UUID, request: Request, response: Response, principal: Current, auth: Auth, db: Db
) -> None:
    client = Client(principal.session.client)
    check_transport(request, auth, client)
    if not await auth.revoke(db, principal.identity, target=session_id):
        raise HTTPException(404)
    if session_id == principal.session.id:
        _clear_cookie(response, client)
