import json
from collections.abc import Callable
from datetime import UTC, datetime

from mcp.server.auth.provider import AccessToken, TokenVerifier
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.tokens import digest
from app.db.session import Database
from app.mcp_oauth.models import OAuthGrant, OAuthToken


async def verify_mcp_access_token(db: AsyncSession, token: str) -> AccessToken | None:
    if not token or len(token) > 256:
        return None
    now = datetime.now(UTC)
    row = await db.scalar(
        select(OAuthToken).where(
            OAuthToken.token_digest == digest(token),
            OAuthToken.token_type == "access",  # noqa: S105
            OAuthToken.revoked_at.is_(None),
        )
    )
    if row is None or row.expires_at <= now:
        return None
    grant = await db.scalar(
        select(OAuthGrant).where(OAuthGrant.id == row.grant_id, OAuthGrant.revoked_at.is_(None))
    )
    if grant is None:
        return None

    scopes: list[str] = json.loads(row.scopes_json)
    return AccessToken(
        token=token,
        client_id=row.client_id,
        scopes=scopes,
        expires_at=int(row.expires_at.timestamp()),
        subject=str(row.user_id),
        claims={
            "user_id": str(row.user_id),
            "grant_id": str(grant.id),
            "require_call_approval": grant.require_call_approval,
        },
    )


class DialoTokenVerifier(TokenVerifier):
    """MCP SDK TokenVerifier backed by PostgreSQL OAuth tokens and grants."""

    def __init__(self, get_database: Callable[[], Database]) -> None:
        self._get_database = get_database

    async def verify_token(self, token: str) -> AccessToken | None:
        async with self._get_database().sessions() as session:
            return await verify_mcp_access_token(session, token)
