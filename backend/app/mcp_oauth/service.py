import base64
import hashlib
import json
from datetime import UTC, datetime, timedelta
from secrets import token_urlsafe
from urllib.parse import urlencode, urlparse
from uuid import UUID

from fastapi import HTTPException
from sqlalchemy import select, update
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.tokens import digest
from app.core.identifiers import new_uuid7
from app.mcp_oauth.models import (
    OAuthAuthorizationCode,
    OAuthClient,
    OAuthGrant,
    OAuthToken,
)
from app.mcp_oauth.schemas import (
    ALL_MCP_SCOPES,
    ConsentRequest,
    ConsentResponse,
    DynamicClientRegisterRequest,
    DynamicClientRegisterResponse,
    OAuthGrantOut,
    TokenResponse,
)

_ACCESS_TOKEN_SECONDS = 3600
_REFRESH_TOKEN_DAYS = 30
_AUTH_CODE_SECONDS = 300


def _utcnow() -> datetime:
    return datetime.now(UTC)


def _normalize_scopes(raw: list[str] | str) -> list[str]:
    parts = raw.split() if isinstance(raw, str) else raw
    allowed = set(ALL_MCP_SCOPES)
    out = [s.strip() for s in parts if s.strip() in allowed]
    if not out:
        raise HTTPException(400, detail="invalid_scope")
    return list(dict.fromkeys(out))


def verify_pkce_s256(code_verifier: str, code_challenge: str) -> bool:
    if not code_verifier or len(code_verifier) < 43 or len(code_verifier) > 128:
        return False
    digest_bytes = hashlib.sha256(code_verifier.encode("ascii")).digest()
    computed = base64.urlsafe_b64encode(digest_bytes).rstrip(b"=").decode("ascii")
    return computed == code_challenge


async def register_dcr_client(
    db: AsyncSession, payload: DynamicClientRegisterRequest
) -> DynamicClientRegisterResponse:
    for uri in payload.redirect_uris:
        parsed = urlparse(uri)
        if parsed.scheme not in {"https", "http"} or not parsed.netloc:
            raise HTTPException(400, detail="invalid_redirect_uri")

    scopes = _normalize_scopes(payload.scope)
    now = _utcnow()
    client_id = f"dialo_mcp_{token_urlsafe(18)}"
    row = OAuthClient(
        id=new_uuid7(),
        client_id=client_id,
        client_name=payload.client_name,
        registration_type="dcr",
        redirect_uris_json=json.dumps(payload.redirect_uris),
        scopes_json=json.dumps(scopes),
        created_at=now,
    )
    db.add(row)
    await db.commit()
    return DynamicClientRegisterResponse(
        client_id=client_id,
        client_name=payload.client_name,
        redirect_uris=payload.redirect_uris,
        scope=" ".join(scopes),
        token_endpoint_auth_method="none",  # noqa: S106
        client_id_issued_at=int(now.timestamp()),
    )


async def ensure_cimd_or_registered_client(
    db: AsyncSession, client_id: str, redirect_uri: str
) -> OAuthClient:
    existing = await db.scalar(select(OAuthClient).where(OAuthClient.client_id == client_id))
    if existing is not None:
        uris = json.loads(existing.redirect_uris_json)
        if redirect_uri not in uris:
            raise HTTPException(400, detail="redirect_uri_mismatch")
        return existing

    # CIMD compatibility: HTTPS URL client_id
    parsed = urlparse(client_id)
    if parsed.scheme == "https" and parsed.netloc:
        red_parsed = urlparse(redirect_uri)
        if red_parsed.scheme not in {"https", "http"} or not red_parsed.netloc:
            raise HTTPException(400, detail="invalid_redirect_uri")
        row = OAuthClient(
            id=new_uuid7(),
            client_id=client_id,
            client_name=parsed.netloc,
            registration_type="cimd",
            redirect_uris_json=json.dumps([redirect_uri]),
            scopes_json=json.dumps(list(ALL_MCP_SCOPES)),
            metadata_url=client_id,
            created_at=_utcnow(),
        )
        db.add(row)
        await db.flush()
        return row

    raise HTTPException(400, detail="unknown_client")


async def issue_consent_and_code(
    db: AsyncSession, user_id: UUID, payload: ConsentRequest
) -> ConsentResponse:
    await ensure_cimd_or_registered_client(db, payload.client_id, payload.redirect_uri)
    if not payload.approved:
        params: dict[str, str] = {"error": "access_denied"}
        if payload.state:
            params["state"] = payload.state
        sep = "&" if "?" in payload.redirect_uri else "?"
        return ConsentResponse(redirect_to=f"{payload.redirect_uri}{sep}{urlencode(params)}")

    scopes = _normalize_scopes(payload.scopes)
    now = _utcnow()

    # Revoke any previous active grant for the same user+client so permissions stay clean
    await db.execute(
        update(OAuthGrant)
        .where(
            OAuthGrant.user_id == user_id,
            OAuthGrant.client_id == payload.client_id,
            OAuthGrant.revoked_at.is_(None),
        )
        .values(revoked_at=now)
    )

    grant = OAuthGrant(
        id=new_uuid7(),
        user_id=user_id,
        client_id=payload.client_id,
        scopes_json=json.dumps(scopes),
        require_call_approval=payload.require_call_approval,
        created_at=now,
    )
    db.add(grant)
    await db.flush()

    raw_code = f"dc_{token_urlsafe(32)}"
    auth_code = OAuthAuthorizationCode(
        code_digest=digest(raw_code),
        grant_id=grant.id,
        user_id=user_id,
        client_id=payload.client_id,
        redirect_uri=payload.redirect_uri,
        code_challenge=payload.code_challenge,
        code_challenge_method=payload.code_challenge_method,
        scopes_json=json.dumps(scopes),
        resource=payload.resource,
        expires_at=now + timedelta(seconds=_AUTH_CODE_SECONDS),
    )
    db.add(auth_code)
    await db.commit()

    params = {"code": raw_code}
    if payload.state:
        params["state"] = payload.state
    sep = "&" if "?" in payload.redirect_uri else "?"
    return ConsentResponse(
        redirect_to=f"{payload.redirect_uri}{sep}{urlencode(params)}",
        code=raw_code,
        state=payload.state,
    )


async def exchange_authorization_code(
    db: AsyncSession,
    *,
    code: str,
    client_id: str,
    redirect_uri: str,
    code_verifier: str,
) -> TokenResponse:
    now = _utcnow()
    row = await db.scalar(
        select(OAuthAuthorizationCode).where(OAuthAuthorizationCode.code_digest == digest(code))
    )
    if (
        row is None
        or row.used_at is not None
        or row.expires_at <= now
        or row.client_id != client_id
        or row.redirect_uri != redirect_uri
    ):
        raise HTTPException(400, detail="invalid_grant")

    if not verify_pkce_s256(code_verifier, row.code_challenge):
        raise HTTPException(400, detail="invalid_grant")

    grant = await db.scalar(
        select(OAuthGrant).where(OAuthGrant.id == row.grant_id, OAuthGrant.revoked_at.is_(None))
    )
    if grant is None:
        raise HTTPException(400, detail="invalid_grant")

    row.used_at = now
    scopes: list[str] = json.loads(row.scopes_json)
    return await _issue_token_pair(db, grant=grant, scopes=scopes, now=now)


async def refresh_access_token(
    db: AsyncSession, *, refresh_token: str, client_id: str
) -> TokenResponse:
    now = _utcnow()
    row = await db.scalar(
        select(OAuthToken).where(
            OAuthToken.token_digest == digest(refresh_token),
            OAuthToken.token_type == "refresh",  # noqa: S105
            OAuthToken.revoked_at.is_(None),
        )
    )
    if row is None or row.expires_at <= now or row.client_id != client_id:
        raise HTTPException(400, detail="invalid_grant")

    grant = await db.scalar(
        select(OAuthGrant).where(OAuthGrant.id == row.grant_id, OAuthGrant.revoked_at.is_(None))
    )
    if grant is None:
        raise HTTPException(400, detail="invalid_grant")

    row.revoked_at = now
    scopes: list[str] = json.loads(row.scopes_json)
    return await _issue_token_pair(db, grant=grant, scopes=scopes, now=now)


async def _issue_token_pair(
    db: AsyncSession, *, grant: OAuthGrant, scopes: list[str], now: datetime
) -> TokenResponse:
    raw_access = f"dmcp_at_{token_urlsafe(32)}"
    raw_refresh = f"dmcp_rt_{token_urlsafe(32)}"
    scopes_json = json.dumps(scopes)

    db.add(
        OAuthToken(
            token_digest=digest(raw_access),
            token_type="access",  # noqa: S106
            grant_id=grant.id,
            user_id=grant.user_id,
            client_id=grant.client_id,
            scopes_json=scopes_json,
            issued_at=now,
            expires_at=now + timedelta(seconds=_ACCESS_TOKEN_SECONDS),
        )
    )
    db.add(
        OAuthToken(
            token_digest=digest(raw_refresh),
            token_type="refresh",  # noqa: S106
            grant_id=grant.id,
            user_id=grant.user_id,
            client_id=grant.client_id,
            scopes_json=scopes_json,
            issued_at=now,
            expires_at=now + timedelta(days=_REFRESH_TOKEN_DAYS),
        )
    )
    await db.commit()
    return TokenResponse(
        access_token=raw_access,
        expires_in=_ACCESS_TOKEN_SECONDS,
        refresh_token=raw_refresh,
        scope=" ".join(scopes),
    )


async def revoke_token_or_grant(
    db: AsyncSession,
    *,
    token: str | None = None,
    grant_id: UUID | None = None,
    user_id: UUID | None = None,
) -> None:
    now = _utcnow()
    if token:
        row = await db.scalar(
            select(OAuthToken).where(OAuthToken.token_digest == digest(token))
        )
        if row is not None:
            await db.execute(
                update(OAuthToken)
                .where(OAuthToken.grant_id == row.grant_id, OAuthToken.revoked_at.is_(None))
                .values(revoked_at=now)
            )
            await db.execute(
                update(OAuthGrant)
                .where(OAuthGrant.id == row.grant_id, OAuthGrant.revoked_at.is_(None))
                .values(revoked_at=now)
            )
            await db.commit()
        return

    if grant_id is not None and user_id is not None:
        await db.execute(
            update(OAuthToken)
            .where(
                OAuthToken.grant_id == grant_id,
                OAuthToken.user_id == user_id,
                OAuthToken.revoked_at.is_(None),
            )
            .values(revoked_at=now)
        )
        await db.execute(
            update(OAuthGrant)
            .where(
                OAuthGrant.id == grant_id,
                OAuthGrant.user_id == user_id,
                OAuthGrant.revoked_at.is_(None),
            )
            .values(revoked_at=now)
        )
        await db.commit()


async def list_user_grants(db: AsyncSession, user_id: UUID) -> list[OAuthGrantOut]:
    rows = (
        await db.scalars(
            select(OAuthGrant)
            .where(OAuthGrant.user_id == user_id, OAuthGrant.revoked_at.is_(None))
            .order_by(OAuthGrant.created_at.desc())
        )
    ).all()
    return [
        OAuthGrantOut(
            grant_id=r.id,
            client_id=r.client_id,
            scopes=json.loads(r.scopes_json),
            require_call_approval=r.require_call_approval,
            created_at=r.created_at,
        )
        for r in rows
    ]
