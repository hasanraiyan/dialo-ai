from datetime import UTC, datetime
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Query, Request, Response

from app.auth.http import Current, Db, no_store
from app.auth.service import lock_active_principal
from app.auth.types import Client, Role
from app.control.policy import current_policy
from app.observability.schemas import (
    ConversationCreate,
    ConversationSummary,
    ConversationView,
    PreferencesPatch,
    PreferencesView,
    TraceBatch,
    TraceContentAccess,
    TraceContentView,
    TraceFilters,
    TraceIngestResult,
    TraceSummary,
    TraceView,
)
from app.observability.service import (
    access_trace_content,
    create_conversation,
    delete_conversation,
    delete_trace,
    delete_trace_content,
    get_conversation,
    get_preferences,
    get_trace,
    ingest_spans,
    list_conversations,
    list_traces,
    update_preferences,
)

router = APIRouter(prefix="/api/v1", tags=["history and tracing"], dependencies=[Depends(no_store)])
PageSize = Annotated[int, Query(ge=1, le=100)]
PageOffset = Annotated[int, Query(ge=0, le=100_000)]


@router.get("/preferences")
async def preferences(request: Request, principal: Current, db: Db) -> PreferencesView:
    policy = await current_policy(db, request.app.state.control_defaults, lock=True)
    return await get_preferences(
        db,
        principal.user.id,
        policy.settings.history_retention_days,
        policy.settings.trace_retention_days,
    )


@router.patch("/preferences")
async def update_user_preferences(
    patch: PreferencesPatch, request: Request, principal: Current, db: Db
) -> PreferencesView:
    policy = await current_policy(db, request.app.state.control_defaults, lock=True)
    return await update_preferences(
        db,
        principal.user.id,
        patch,
        policy.settings.history_retention_days,
        policy.settings.trace_retention_days,
    )


@router.get("/conversations")
async def conversations(
    principal: Current,
    db: Db,
    limit: PageSize = 50,
    offset: PageOffset = 0,
) -> list[ConversationSummary]:
    return await list_conversations(db, principal.user.id, datetime.now(UTC), limit, offset)


@router.post("/conversations", status_code=201)
async def save_conversation(
    payload: ConversationCreate, request: Request, principal: Current, db: Db
) -> ConversationView:
    policy = await current_policy(db, request.app.state.control_defaults, lock=True)
    if not policy.flags.history:
        raise HTTPException(403, detail="conversation_history_disabled")
    conversation = await create_conversation(
        db, principal.user.id, payload, policy.settings.history_retention_days
    )
    if conversation is None:
        raise HTTPException(403, detail="conversation_history_disabled")
    return conversation


@router.get("/conversations/{conversation_id}")
async def conversation(conversation_id: UUID, principal: Current, db: Db) -> ConversationView:
    result = await get_conversation(db, principal.user.id, conversation_id, datetime.now(UTC))
    if result is None:
        raise HTTPException(404)
    return result


@router.delete("/conversations/{conversation_id}", status_code=204)
async def remove_conversation(conversation_id: UUID, principal: Current, db: Db) -> Response:
    if not await delete_conversation(db, principal.user.id, conversation_id):
        raise HTTPException(404)
    return Response(status_code=204)


@router.post("/traces/ingest")
async def ingest_trace_batch(
    payload: TraceBatch, request: Request, principal: Current, db: Db
) -> TraceIngestResult:
    policy = await current_policy(db, request.app.state.control_defaults, lock=True)
    if principal.session.client != Client.ANDROID or not policy.flags.tracing:
        raise HTTPException(403)
    accepted, duplicates, sampled_out, enabled = await ingest_spans(
        db,
        principal.user.id,
        payload,
        policy.settings.trace_retention_days,
        request.app.state.trace_sample_rate,
    )
    if not enabled:
        raise HTTPException(403, detail="metadata_tracing_disabled")
    return TraceIngestResult(accepted=accepted, duplicates=duplicates, sampled_out=sampled_out)


@router.get("/traces")
async def traces(
    principal: Current,
    db: Db,
    filters: Annotated[TraceFilters, Query()],
) -> list[TraceSummary]:
    rows = await list_traces(db, principal.user.id, datetime.now(UTC), filters)
    return [TraceSummary.model_validate(row) for row in rows]


@router.get("/traces/{trace_id}")
async def trace(trace_id: UUID, principal: Current, db: Db) -> TraceView:
    result = await get_trace(db, principal.user.id, trace_id, datetime.now(UTC))
    if result is None:
        raise HTTPException(404)
    return result


@router.delete("/traces/{trace_id}", status_code=204)
async def remove_trace(trace_id: UUID, principal: Current, db: Db) -> Response:
    if not await delete_trace(db, principal.user.id, trace_id):
        raise HTTPException(404)
    return Response(status_code=204)


@router.delete("/traces/{trace_id}/content", status_code=204)
async def remove_trace_content(trace_id: UUID, principal: Current, db: Db) -> Response:
    await delete_trace_content(db, principal.user.id, trace_id)
    return Response(status_code=204)


@router.post("/admin/users/{owner_id}/traces/{trace_id}/content-access")
async def admin_trace_content(
    owner_id: UUID,
    trace_id: UUID,
    request: TraceContentAccess,
    http_request: Request,
    principal: Current,
    db: Db,
) -> list[TraceContentView]:
    principal = await lock_active_principal(db, principal.identity)
    if principal.user.role not in {Role.ADMIN, Role.SUPER_ADMIN}:
        raise HTTPException(403)
    if not request.reason.strip():
        raise HTTPException(422, detail="access_reason_required")
    content = await access_trace_content(
        db,
        principal.user.id,
        owner_id,
        trace_id,
        request.reason,
        datetime.now(UTC),
        audit_request_id=UUID(http_request.state.request_id),
    )
    if content is None:
        raise HTTPException(404)
    return [TraceContentView.model_validate(row) for row in content]
