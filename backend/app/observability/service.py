import asyncio
import logging
import re
from datetime import UTC, datetime, timedelta
from hashlib import sha256
from uuid import UUID

from sqlalchemy import and_, case, delete, func, select
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.auth.models import User
from app.auth.types import AccountStatus, InvalidCredential
from app.control.audit import audit
from app.control.models import RuntimeConfig
from app.core.identifiers import new_uuid7
from app.credits.models import Reservation
from app.observability.models import (
    Conversation,
    ConversationMessage,
    ConversationPreference,
    TraceContent,
    TraceContentAudit,
    TracePreference,
    TraceSpan,
)
from app.observability.schemas import (
    ConversationCreate,
    ConversationSummary,
    ConversationView,
    HistoryMessageView,
    PreferencesPatch,
    PreferencesView,
    TraceBatch,
    TraceFilters,
    TraceSpanView,
    TraceView,
)

_LOG = logging.getLogger(__name__)
_SECRET_ASSIGNMENT = re.compile(
    r"""(?ix)\b(api[ _-]?key|access[_ -]?token|refresh[_ -]?token|password|secret|otp|
    verification[_ -]?code|one[ -]time[ -](?:code|password))["']?
    (?:\s*[:=]\s*|\s+is\s+|\s+(?=\d{4,8}\b))
    (?:"[^"\n]*"|'[^'\n]*'|[^\s,;]+)"""
)
_BEARER = re.compile(r"(?i)\bBearer\s+[A-Za-z0-9._~+/-]+=*")
_TOKEN = re.compile(
    r"\b(?:sk-[A-Za-z0-9_-]{12,}|AIza[A-Za-z0-9_-]{35}|"
    r"eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+)\b"
)
_MAX_PENDING_BACKEND_SPANS = 16
_TRACE_TASKS: set[asyncio.Task[None]] = set()


def redact(text: str) -> str:
    text = _BEARER.sub("Bearer [REDACTED]", text)
    text = _TOKEN.sub("[REDACTED]", text)
    return _SECRET_ASSIGNMENT.sub(r"\1=[REDACTED]", text).replace("\x00", "")


async def _lock_active_owner(db: AsyncSession, user_id: UUID, *, nowait: bool = False) -> None:
    # Account erasure takes the same row lock before changing status and removing records.
    status = await db.scalar(
        select(User.status).where(User.id == user_id).with_for_update(nowait=nowait)
    )
    if status != AccountStatus.ACTIVE:
        raise InvalidCredential


def _sampled(user_id: UUID, trace_id: UUID, sample_rate: float) -> bool:
    if sample_rate == 1:
        return True
    digest = sha256(user_id.bytes + trace_id.bytes).digest()
    return int.from_bytes(digest[:8]) < int(sample_rate * 2**64)


def parse_trace_context(
    trace_values: list[str], parent_values: list[str]
) -> tuple[UUID, UUID | None]:
    try:
        trace_id = UUID(trace_values[0]) if len(trace_values) == 1 else new_uuid7()
    except ValueError:
        trace_id = new_uuid7()
    try:
        parent_id = UUID(parent_values[0]) if len(parent_values) == 1 else None
    except ValueError:
        parent_id = None
    return trace_id, parent_id


def _preferences(
    history: ConversationPreference | None,
    trace: TracePreference | None,
    history_retention_days: int,
    trace_retention_days: int,
) -> PreferencesView:
    return PreferencesView(
        history_enabled=history.history_enabled if history is not None else False,
        metadata_tracing_enabled=trace.metadata_enabled if trace is not None else True,
        trace_content_enabled=trace.content_enabled if trace is not None else False,
        history_retention_days=history_retention_days,
        trace_retention_days=trace_retention_days,
    )


async def get_preferences(
    db: AsyncSession, user_id: UUID, history_days: int, trace_days: int
) -> PreferencesView:
    history = await db.get(ConversationPreference, user_id)
    trace = await db.get(TracePreference, user_id)
    return _preferences(history, trace, history_days, trace_days)


async def update_preferences(
    db: AsyncSession,
    user_id: UUID,
    patch: PreferencesPatch,
    history_days: int,
    trace_days: int,
) -> PreferencesView:
    await _lock_active_owner(db, user_id)
    now = datetime.now(UTC)
    if patch.history_enabled is not None:
        await db.execute(
            insert(ConversationPreference)
            .values(user_id=user_id, history_enabled=patch.history_enabled, updated_at=now)
            .on_conflict_do_update(
                index_elements=[ConversationPreference.user_id],
                set_={"history_enabled": patch.history_enabled, "updated_at": now},
            )
        )
    trace_updates = {
        key: value
        for key, value in {
            "metadata_enabled": patch.metadata_tracing_enabled,
            "content_enabled": patch.trace_content_enabled,
        }.items()
        if value is not None
    }
    if trace_updates:
        insert_values = {
            "user_id": user_id,
            "metadata_enabled": trace_updates.get("metadata_enabled", True),
            "content_enabled": trace_updates.get("content_enabled", False),
            "updated_at": now,
        }
        await db.execute(
            insert(TracePreference)
            .values(**insert_values)
            .on_conflict_do_update(
                index_elements=[TracePreference.user_id],
                set_={**trace_updates, "updated_at": now},
            )
        )
    await db.commit()
    return await get_preferences(db, user_id, history_days, trace_days)


def _summary(conversation: Conversation, message_count: int) -> ConversationSummary:
    return ConversationSummary(
        id=conversation.id,
        title=conversation.title,
        created_at=conversation.created_at,
        updated_at=conversation.updated_at,
        expires_at=conversation.expires_at,
        message_count=message_count,
    )


def _message_view(message: ConversationMessage) -> HistoryMessageView:
    return HistoryMessageView(
        id=message.id,
        role=message.role,
        content=message.content,
        created_at=message.created_at,
    )


async def create_conversation(
    db: AsyncSession,
    user_id: UUID,
    payload: ConversationCreate,
    retention_days: int,
) -> ConversationView | None:
    await _lock_active_owner(db, user_id)
    preference = await db.get(ConversationPreference, user_id)
    if preference is None or not preference.history_enabled:
        return None
    now = datetime.now(UTC)
    conversation = Conversation(
        id=new_uuid7(),
        user_id=user_id,
        title=redact(payload.title).strip()[:160],
        created_at=now,
        updated_at=now,
        expires_at=now + timedelta(days=retention_days),
    )
    messages = [
        ConversationMessage(
            id=new_uuid7(),
            conversation_id=conversation.id,
            position=index,
            role=message.role,
            content=redact(message.content).encode()[:65_536].decode(errors="ignore")
            or "[REDACTED]",
            created_at=now,
        )
        for index, message in enumerate(payload.messages)
    ]
    db.add(conversation)
    await db.flush()
    db.add_all(messages)
    await db.commit()
    return ConversationView(
        **_summary(conversation, len(messages)).model_dump(),
        messages=[_message_view(message) for message in messages],
    )


async def list_conversations(
    db: AsyncSession, user_id: UUID, now: datetime, limit: int, offset: int
) -> list[ConversationSummary]:
    message_count = (
        select(func.count(ConversationMessage.id))
        .where(ConversationMessage.conversation_id == Conversation.id)
        .correlate(Conversation)
        .scalar_subquery()
    )
    rows = await db.execute(
        select(Conversation, message_count)
        .where(Conversation.user_id == user_id, Conversation.expires_at > now)
        .order_by(Conversation.updated_at.desc(), Conversation.id.desc())
        .limit(limit)
        .offset(offset)
    )
    return [_summary(conversation, count) for conversation, count in rows]


async def get_conversation(
    db: AsyncSession, user_id: UUID, conversation_id: UUID, now: datetime
) -> ConversationView | None:
    conversation = await db.scalar(
        select(Conversation).where(
            Conversation.id == conversation_id,
            Conversation.user_id == user_id,
            Conversation.expires_at > now,
        )
    )
    if conversation is None:
        return None
    messages = await db.scalars(
        select(ConversationMessage)
        .where(ConversationMessage.conversation_id == conversation.id)
        .order_by(ConversationMessage.position)
    )
    records = messages.all()
    return ConversationView(
        **_summary(conversation, len(records)).model_dump(),
        messages=[_message_view(message) for message in records],
    )


async def delete_conversation(db: AsyncSession, user_id: UUID, conversation_id: UUID) -> bool:
    conversation = await db.scalar(
        select(Conversation).where(
            Conversation.id == conversation_id, Conversation.user_id == user_id
        )
    )
    if conversation is None:
        return False
    await db.delete(conversation)
    await db.commit()
    return True


async def ingest_spans(
    db: AsyncSession,
    user_id: UUID,
    payload: TraceBatch,
    trace_retention_days: int,
    sample_rate: float,
) -> tuple[int, int, int, bool]:
    await _lock_active_owner(db, user_id)
    preference = await db.get(TracePreference, user_id)
    if preference is not None and not preference.metadata_enabled:
        return 0, 0, 0, False

    now = datetime.now(UTC)
    expires_at = now + timedelta(days=trace_retention_days)
    rows = []
    contents = []
    content_enabled = preference is not None and preference.content_enabled
    sampled_out = 0
    for item in payload.spans:
        if not _sampled(user_id, item.trace_id, sample_rate):
            sampled_out += 1
            continue
        skewed = (
            item.started_at is not None
            and item.ended_at is not None
            and item.ended_at < item.started_at
        )
        rows.append(
            {
                "user_id": user_id,
                "id": item.span_id,
                "trace_id": item.trace_id,
                "parent_span_id": item.parent_span_id,
                "source": "android",
                "name": item.name,
                "status": item.status,
                "started_at": item.started_at,
                "ended_at": item.ended_at,
                "model": item.model,
                "provider": item.provider,
                "usage": item.usage,
                "error_code": item.error_code,
                "correlation_id": item.correlation_id,
                "partial": item.partial or item.started_at is None or item.ended_at is None,
                "clock_skewed": skewed,
                "created_at": now,
                "expires_at": expires_at,
            }
        )
        if content_enabled and item.content:
            contents.append(
                {
                    "user_id": user_id,
                    "span_id": item.span_id,
                    "redacted_content": redact(item.content),
                    "created_at": now,
                    "expires_at": expires_at,
                }
            )
    if not rows:
        return 0, 0, sampled_out, True
    inserted = await db.execute(
        insert(TraceSpan)
        .values(rows)
        .on_conflict_do_nothing(index_elements=[TraceSpan.user_id, TraceSpan.id])
        .returning(TraceSpan.id)
    )
    accepted_ids = set(inserted.scalars().all())
    accepted_contents = [row for row in contents if row["span_id"] in accepted_ids]
    if accepted_contents:
        await db.execute(
            insert(TraceContent)
            .values(accepted_contents)
            .on_conflict_do_nothing(index_elements=[TraceContent.user_id, TraceContent.span_id])
        )
    await db.commit()
    accepted = len(accepted_ids)
    return accepted, len(rows) - accepted, sampled_out, True


def _span_view(
    span: TraceSpan, parent_id: UUID | None, first_start: datetime | None
) -> TraceSpanView:
    duration = None
    if span.started_at is not None and span.ended_at is not None and not span.clock_skewed:
        duration = int((span.ended_at - span.started_at).total_seconds() * 1000)
    missing_parent = span.parent_span_id is not None and parent_id is None
    return TraceSpanView(
        span_id=span.id,
        parent_span_id=parent_id,
        source=span.source,
        name=span.name,
        status=span.status,
        started_at=span.started_at,
        ended_at=span.ended_at,
        duration_ms=duration,
        offset_ms=int((span.started_at - first_start).total_seconds() * 1000)
        if span.started_at is not None and first_start is not None
        else None,
        model=span.model,
        provider=span.provider,
        usage=span.usage,
        error_code=span.error_code,
        correlation_id=span.correlation_id,
        partial=span.partial or missing_parent or span.status == "running",
        clock_skewed=span.clock_skewed,
    )


async def list_traces(
    db: AsyncSession, user_id: UUID, now: datetime, filters: TraceFilters
) -> list[dict[str, object]]:
    updated = func.max(TraceSpan.created_at).label("updated_at")
    count = func.count(TraceSpan.id).label("span_count")
    status = case(
        (func.bool_or(TraceSpan.status == "error"), "error"),
        (func.bool_or(TraceSpan.status == "running"), "running"),
        (func.bool_or(TraceSpan.status == "cancelled"), "cancelled"),
        (func.bool_and(TraceSpan.status == "ok"), "ok"),
        else_="unknown",
    ).label("status")
    query = (
        select(TraceSpan.trace_id, updated, count, status)
        .where(TraceSpan.user_id == user_id, TraceSpan.expires_at > now)
        .group_by(TraceSpan.trace_id)
        .order_by(updated.desc(), TraceSpan.trace_id.desc())
        .limit(filters.limit)
        .offset(filters.offset)
    )
    if filters.from_time is not None:
        query = query.having(updated >= filters.from_time)
    if filters.to_time is not None:
        query = query.having(updated < filters.to_time)
    if filters.status is not None:
        query = query.having(status == filters.status)
    labels = []
    if filters.model is not None:
        labels.append(TraceSpan.model == filters.model)
    if filters.provider is not None:
        labels.append(TraceSpan.provider == filters.provider)
    if labels:
        query = query.having(func.bool_or(and_(*labels)))
    rows = await db.execute(query)
    return [dict(row) for row in rows.mappings()]


async def get_trace(
    db: AsyncSession, user_id: UUID, trace_id: UUID, now: datetime
) -> TraceView | None:
    rows = await db.scalars(
        select(TraceSpan)
        .where(
            TraceSpan.user_id == user_id,
            TraceSpan.trace_id == trace_id,
            TraceSpan.expires_at > now,
        )
        .order_by(TraceSpan.started_at, TraceSpan.id)
    )
    spans = rows.all()
    if not spans:
        return None
    known_ids = {span.id for span in spans}
    parents = {
        span.id: span.parent_span_id if span.parent_span_id in known_ids else None for span in spans
    }
    # A cycle may be assembled across separate uploads, including on older data.
    visited: set[UUID] = set()
    for span_id in parents:
        path: set[UUID] = set()
        current: UUID | None = span_id
        while current is not None and current not in visited and current not in path:
            path.add(current)
            current = parents[current]
        if current in path:
            parents[current] = None
        visited.update(path)
    first_start = next((span.started_at for span in spans if span.started_at is not None), None)
    views = [_span_view(span, parents[span.id], first_start) for span in spans]
    correlations = {
        span.correlation_id
        for span in spans
        if span.source == "backend" and span.correlation_id is not None
    }
    if correlations:
        settlements = await db.scalars(
            select(Reservation).where(
                Reservation.user_id == user_id,
                Reservation.id.in_(correlations),
                Reservation.state == "settled",
                Reservation.charged.is_not(None),
            )
        )
        settled = {item.id: item for item in settlements}
        for view in views:
            if view.source != "backend" or view.correlation_id is None:
                continue
            item = settled.get(view.correlation_id)
            if item is not None:
                view.verified_usage = item.usage
                view.charged_microcredits = str(item.charged)
    return TraceView(
        trace_id=trace_id,
        partial=any(span.partial for span in views),
        spans=views,
    )


async def delete_trace(db: AsyncSession, user_id: UUID, trace_id: UUID) -> bool:
    result = await db.execute(
        delete(TraceSpan)
        .where(TraceSpan.user_id == user_id, TraceSpan.trace_id == trace_id)
        .returning(TraceSpan.id)
    )
    await db.commit()
    return result.scalars().first() is not None


async def delete_trace_content(db: AsyncSession, user_id: UUID, trace_id: UUID) -> int:
    result = await db.execute(
        delete(TraceContent)
        .where(
            TraceContent.user_id == user_id,
            TraceContent.span_id.in_(
                select(TraceSpan.id).where(
                    TraceSpan.user_id == user_id, TraceSpan.trace_id == trace_id
                )
            ),
        )
        .returning(TraceContent.span_id)
    )
    await db.commit()
    return len(result.scalars().all())


async def access_trace_content(
    db: AsyncSession,
    actor_id: UUID,
    owner_id: UUID,
    trace_id: UUID,
    reason: str,
    now: datetime,
    *,
    audit_request_id: UUID | None = None,
) -> list[dict[str, object]] | None:
    try:
        await _lock_active_owner(db, owner_id)
    except InvalidCredential:
        return None
    spans = await db.scalars(
        select(TraceSpan).where(
            TraceSpan.user_id == owner_id,
            TraceSpan.source == "android",
            TraceSpan.trace_id == trace_id,
            TraceSpan.expires_at > now,
        )
    )
    span_rows = spans.all()
    if not span_rows:
        return None
    preference = await db.get(TracePreference, owner_id)
    if preference is None or not preference.content_enabled:
        return None
    content_rows = await db.scalars(
        select(TraceContent).where(
            TraceContent.user_id == owner_id,
            TraceContent.span_id.in_([span.id for span in span_rows]),
            TraceContent.expires_at > now,
        )
    )
    content = [
        {"span_id": row.span_id, "redacted_content": row.redacted_content} for row in content_rows
    ]
    if not content:
        return None
    db.add(
        TraceContentAudit(
            id=new_uuid7(),
            actor_id=actor_id,
            owner_id=owner_id,
            trace_id=trace_id,
            reason=redact(reason.strip()),
            accessed_at=now,
        )
    )
    if audit_request_id is not None:
        audit(
            db,
            actor_id,
            audit_request_id,
            "trace.content_access",
            str(owner_id),
            redact(reason.strip()),
            {"trace_id": str(trace_id)},
        )
    await db.commit()
    return content


async def record_backend_span(
    sessions: async_sessionmaker[AsyncSession],
    user_id: UUID,
    trace_id: UUID,
    span_id: UUID,
    parent_span_id: UUID | None,
    name: str,
    started_at: datetime,
    ended_at: datetime,
    status: str,
    model: str | None,
    provider: str | None,
    usage: dict[str, int] | None,
    error_code: str | None,
    retention_days: int,
    correlation_id: UUID | None = None,
) -> None:
    try:
        async with asyncio.timeout(2), sessions() as db:
            policy = await db.get(RuntimeConfig, 1, with_for_update={"read": True})
            if policy is not None:
                if not policy.flags.get("tracing", True):
                    return
                retention_days = int(
                    str(policy.settings.get("trace_retention_days", retention_days))
                )
            await _lock_active_owner(db, user_id, nowait=True)
            preference = await db.get(TracePreference, user_id)
            if preference is not None and not preference.metadata_enabled:
                return
            expires_at = ended_at + timedelta(days=retention_days)
            db.add(
                TraceSpan(
                    user_id=user_id,
                    id=span_id,
                    trace_id=trace_id,
                    parent_span_id=parent_span_id,
                    source="backend",
                    name=name,
                    status=status,
                    started_at=started_at,
                    ended_at=ended_at,
                    model=model,
                    provider=provider,
                    usage=usage,
                    error_code=error_code,
                    correlation_id=correlation_id or span_id,
                    partial=False,
                    clock_skewed=ended_at < started_at,
                    created_at=ended_at,
                    expires_at=expires_at,
                )
            )
            await db.commit()
    except InvalidCredential:
        return
    except (SQLAlchemyError, OSError, TimeoutError):
        _LOG.warning("trace_backend_span_write_failed", extra={"trace_id": str(trace_id)})


def schedule_backend_span(
    sessions: async_sessionmaker[AsyncSession],
    user_id: UUID,
    trace_id: UUID,
    span_id: UUID,
    parent_span_id: UUID | None,
    name: str,
    started_at: datetime,
    ended_at: datetime,
    status: str,
    model: str | None,
    provider: str | None,
    usage: dict[str, int] | None,
    error_code: str | None,
    retention_days: int,
    correlation_id: UUID | None = None,
    *,
    sample_rate: float = 1,
) -> None:
    if len(_TRACE_TASKS) >= _MAX_PENDING_BACKEND_SPANS or not _sampled(
        user_id, trace_id, sample_rate
    ):
        return
    task = asyncio.create_task(
        record_backend_span(
            sessions,
            user_id,
            trace_id,
            span_id,
            parent_span_id,
            name,
            started_at,
            ended_at,
            status,
            model,
            provider,
            usage,
            error_code,
            retention_days,
            correlation_id,
        )
    )
    _TRACE_TASKS.add(task)
    task.add_done_callback(_trace_task_finished)


def _trace_task_finished(task: asyncio.Task[None]) -> None:
    _TRACE_TASKS.discard(task)
    if not task.cancelled() and (error := task.exception()) is not None:
        _LOG.error(
            "trace_backend_span_unexpected_failure",
            extra={"error_type": type(error).__name__},
        )


async def erase_user_records(db: AsyncSession, user_id: UUID) -> None:
    await db.execute(delete(Conversation).where(Conversation.user_id == user_id))
    await db.execute(delete(TraceSpan).where(TraceSpan.user_id == user_id))
    await db.execute(
        delete(ConversationPreference).where(ConversationPreference.user_id == user_id)
    )
    await db.execute(delete(TracePreference).where(TracePreference.user_id == user_id))


async def purge_expired(db: AsyncSession, now: datetime | None = None) -> int:
    cutoff = now or datetime.now(UTC)
    conversations = await db.execute(
        delete(Conversation).where(Conversation.expires_at <= cutoff).returning(Conversation.id)
    )
    spans = await db.execute(
        delete(TraceSpan).where(TraceSpan.expires_at <= cutoff).returning(TraceSpan.id)
    )
    removed = len(conversations.scalars().all()) + len(spans.scalars().all())
    await db.commit()
    return removed
