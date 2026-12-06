from collections.abc import Callable
from typing import Literal
from uuid import UUID

from mcp.server.auth.middleware.auth_context import get_access_token
from mcp.server.auth.settings import AuthSettings
from mcp.server.fastmcp import FastMCP
from mcp.server.transport_security import TransportSecuritySettings
from pydantic import AnyHttpUrl

from app.db.session import Database
from app.gateway.service import DeviceConnectionHub
from app.mcp_oauth.schemas import ALL_MCP_SCOPES
from app.mcp_oauth.verifier import DialoTokenVerifier
from app.mcp_server.tasks import DialoTaskStore
from app.mcp_server.tools import (
    tool_cancel_call,
    tool_get_call_result,
    tool_get_call_status,
    tool_get_call_transcript,
    tool_get_device_status,
    tool_list_calls,
    tool_list_devices,
    tool_make_call,
    tool_schedule_call,
    tool_search_call_history,
)


def _auth_context() -> tuple[UUID, str, UUID | None, set[str], bool]:
    token = get_access_token()
    if token is None or not token.claims:
        raise PermissionError("Unauthorized")
    user_id = UUID(str(token.claims["user_id"]))
    raw_grant = token.claims.get("grant_id")
    grant_id = UUID(str(raw_grant)) if raw_grant else None
    require_approval = bool(token.claims.get("require_call_approval", True))
    return user_id, token.client_id, grant_id, set(token.scopes), require_approval


def create_mcp_server(
    *,
    get_database: Callable[[], Database],
    hub: DeviceConnectionHub,
    issuer_url: str = "https://api.dialo.local",
) -> FastMCP:
    mcp = FastMCP(
        name="Dialo Telephony",
        stateless_http=True,
        streamable_http_path="/",
        token_verifier=DialoTokenVerifier(get_database),
        transport_security=TransportSecuritySettings(enable_dns_rebinding_protection=False),
        auth=AuthSettings(
            issuer_url=AnyHttpUrl(issuer_url),
            resource_server_url=AnyHttpUrl(f"{issuer_url.rstrip('/')}/mcp"),
            required_scopes=list(ALL_MCP_SCOPES[:1]),
            validate_token_resource=False,
        ),
    )
    mcp._mcp_server.experimental.enable_tasks(store=DialoTaskStore(get_database))

    @mcp.tool(description="Discover authorized phones and SIMs for remote AI calling.")
    async def list_devices() -> dict[str, object]:
        user_id, _, _, scopes, _ = _auth_context()
        async with get_database().sessions() as db:
            return await tool_list_devices(db, user_id=user_id, scopes=scopes)

    @mcp.tool(description="Check phone readiness and native call support.")
    async def get_device_status(device_id: str | None = None) -> dict[str, object]:
        user_id, _, _, scopes, _ = _auth_context()
        async with get_database().sessions() as db:
            return await tool_get_device_status(
                db, user_id=user_id, scopes=scopes, device_id=device_id, hub=hub
            )

    @mcp.tool(description="Initiate a managed AI or native cellular call via the user's phone.")
    async def make_call(
        phone_number: str,
        objective: str = "",
        instructions: str = "",
        language: str = "",
        max_duration_seconds: int = 180,
        if_busy: str = "reject",
        device_id: str | None = None,
        sim_id: str | None = None,
        idempotency_key: str | None = None,
        mode: Literal["managed_ai", "native"] = "managed_ai",
    ) -> dict[str, object]:
        user_id, client_id, grant_id, scopes, require_approval = _auth_context()
        async with get_database().sessions() as db:
            return await tool_make_call(
                db,
                hub,
                user_id=user_id,
                client_id=client_id,
                grant_id=grant_id,
                scopes=scopes,
                require_call_approval=require_approval,
                phone_number=phone_number,
                objective=objective,
                mode=mode,
                instructions=instructions,
                language=language,
                max_duration_seconds=max_duration_seconds,
                if_busy=if_busy,
                device_id=device_id,
                sim_id=sim_id,
                idempotency_key=idempotency_key,
            )

    @mcp.tool(description="Schedule an AI-powered phone call for a future ISO-8601 timestamp.")
    async def schedule_call(
        phone_number: str,
        objective: str,
        scheduled_at: str,
        instructions: str = "",
        language: str = "",
        max_duration_seconds: int = 180,
        if_busy: str = "queue",
        queue_timeout_seconds: int = 600,
        device_id: str | None = None,
        sim_id: str | None = None,
        idempotency_key: str | None = None,
    ) -> dict[str, object]:
        user_id, client_id, grant_id, scopes, _ = _auth_context()
        async with get_database().sessions() as db:
            return await tool_schedule_call(
                db,
                user_id=user_id,
                client_id=client_id,
                grant_id=grant_id,
                scopes=scopes,
                phone_number=phone_number,
                objective=objective,
                scheduled_at=scheduled_at,
                instructions=instructions,
                language=language,
                max_duration_seconds=max_duration_seconds,
                if_busy=if_busy,
                queue_timeout_seconds=queue_timeout_seconds,
                device_id=device_id,
                sim_id=sim_id,
                idempotency_key=idempotency_key,
            )

    @mcp.tool(description="Check progress of a specific call by call_id.")
    async def get_call_status(call_id: str) -> dict[str, object]:
        user_id, _, _, scopes, _ = _auth_context()
        async with get_database().sessions() as db:
            return await tool_get_call_status(db, user_id=user_id, scopes=scopes, call_id=call_id)

    @mcp.tool(description="Retrieve the structured outcome and summary of a completed call.")
    async def get_call_result(call_id: str) -> dict[str, object]:
        user_id, _, _, scopes, _ = _auth_context()
        async with get_database().sessions() as db:
            return await tool_get_call_result(
                db, hub, user_id=user_id, scopes=scopes, call_id=call_id
            )

    @mcp.tool(description="Retrieve speaker-labelled transcript entries for a call.")
    async def get_call_transcript(
        call_id: str, cursor: str | None = None, limit: int = 50
    ) -> dict[str, object]:
        user_id, _, _, scopes, _ = _auth_context()
        async with get_database().sessions() as db:
            return await tool_get_call_transcript(
                db, hub, user_id=user_id, scopes=scopes, call_id=call_id, cursor=cursor, limit=limit
            )

    @mcp.tool(description="Cancel a scheduled, queued, or active remote AI call.")
    async def cancel_call(
        call_id: str, reason: str = "User requested cancellation"
    ) -> dict[str, object]:
        user_id, _, _, scopes, _ = _auth_context()
        async with get_database().sessions() as db:
            return await tool_cancel_call(
                db, hub, user_id=user_id, scopes=scopes, call_id=call_id, reason=reason
            )

    @mcp.tool(description="List calls previously requested through this authorized connection.")
    async def list_calls(status: str | None = None, limit: int = 20) -> dict[str, object]:
        user_id, client_id, _, scopes, _ = _auth_context()
        async with get_database().sessions() as db:
            return await tool_list_calls(
                db,
                hub,
                user_id=user_id,
                client_id=client_id,
                scopes=scopes,
                status=status,
                limit=limit,
            )

    @mcp.tool(
        description="Search saved AI call notes, summaries, and transcripts by meaning or keyword."
    )
    async def search_call_history(query: str, limit: int = 8) -> dict[str, object]:
        user_id, _, _, scopes, _ = _auth_context()
        async with get_database().sessions() as db:
            return await tool_search_call_history(
                db, hub, user_id=user_id, scopes=scopes, query=query, limit=limit
            )

    return mcp
