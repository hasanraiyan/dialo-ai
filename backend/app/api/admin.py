from datetime import UTC, datetime, timedelta
from decimal import Decimal
from typing import Annotated, cast
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Query, Request, Response
from sqlalchemy import func, or_, select, update
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.http import Auth, Current, Db, check_transport, no_store, require_role
from app.auth.models import DeviceSession, User
from app.auth.service import Principal, lock_active_principal
from app.auth.types import AccountStatus, Client, Role
from app.catalogue.models import Provider
from app.catalogue.schemas import PublicID
from app.control.audit import audit
from app.control.models import AuditEvent, RuntimeConfig
from app.control.policy import Policy, PolicyUnavailable, current_policy, policy_from_row
from app.control.schemas import (
    Adjustment,
    AdminPolicy,
    AuditView,
    ClientConfig,
    FlagsWrite,
    LedgerView,
    Overview,
    Reason,
    Reconciliation,
    RoleChange,
    RoleModelView,
    SettingsWrite,
    Settlement,
    SpendView,
    StarterView,
    StatusChange,
    UsageView,
    UserView,
)
from app.core.config import Settings
from app.core.errors import ErrorEnvelope
from app.core.models import MODEL_ROLES, ROLE_BY_ID, ModelRoleConfig
from app.credits.models import Budget, CreditTransaction, Reservation, Wallet
from app.credits.service import Credits
from app.credits.wallet import CreditError, adjust, configure_starter
from app.observability.models import Conversation, TraceSpan
from app.observability.schemas import TraceFilters, TraceSummary, TraceView
from app.observability.service import get_trace, list_traces, redact


def admin_transport(request: Request, actor: Current, auth: Auth) -> None:
    if request.method not in {"GET", "HEAD"}:
        check_transport(request, auth, Client(actor.session.client))


router = APIRouter(
    prefix="/api/v1/admin",
    tags=["administration"],
    dependencies=[Depends(no_store), Depends(admin_transport)],
)
config_router = APIRouter(
    prefix="/api/v1", tags=["runtime configuration"], dependencies=[Depends(no_store)]
)
Operator = Annotated[Principal, Depends(require_role(Role.ADMIN, Role.SUPER_ADMIN))]
SuperAdmin = Annotated[Principal, Depends(require_role(Role.SUPER_ADMIN))]
Size = Annotated[int, Query(ge=1, le=100)]
Offset = Annotated[int, Query(ge=0, le=100_000)]


async def lock_actor(db: AsyncSession, actor: Principal, *, super_admin: bool = False) -> None:
    current = await lock_active_principal(db, actor.identity, read=True)
    roles = {Role.SUPER_ADMIN} if super_admin else {Role.ADMIN, Role.SUPER_ADMIN}
    if current.user.role not in roles:
        raise HTTPException(403)


def record(
    db: AsyncSession,
    request: Request,
    actor: Principal,
    action: str,
    target: str,
    reason: str,
    change: dict[str, object],
) -> None:
    audit(db, actor.user.id, UUID(request.state.request_id), action, target, redact(reason), change)


async def config_row(db: AsyncSession) -> RuntimeConfig:
    try:
        row = await db.get(RuntimeConfig, 1, with_for_update=True, populate_existing=True)
    except (SQLAlchemyError, TimeoutError, OSError):
        raise PolicyUnavailable() from None
    if row is None:
        raise PolicyUnavailable()
    return row


def admin_policy(policy: Policy) -> AdminPolicy:
    return AdminPolicy(
        version=policy.version,
        settings=policy.settings,
        flags=policy.flags,
        starter=StarterView(
            amount_microcredits=policy.starter.amount_microcredits,
            amount_microcredits_exact=str(policy.starter.amount_microcredits),
            expiry_days=policy.starter.expiry_days,
        ),
    )


@config_router.get("/config")
async def client_config(principal: Current, db: Db) -> ClientConfig:
    policy = await current_policy(db)
    return ClientConfig(
        version=policy.version,
        flags=policy.flags,
        live_session_seconds=policy.settings.live_session_seconds,
        user_requests_per_minute=policy.settings.user_requests_per_minute,
        history_retention_days=policy.settings.history_retention_days,
        trace_retention_days=policy.settings.trace_retention_days,
    )


@router.get("/overview")
async def overview(actor: Operator, db: Db) -> Overview:
    users = await db.execute(select(User.status, func.count()).group_by(User.status))
    requests = await db.execute(select(Reservation.state, func.count()).group_by(Reservation.state))
    balances = (
        await db.execute(select(func.sum(Wallet.available), func.sum(Wallet.reserved)))
    ).one()
    cost = await db.scalar(select(func.sum(Reservation.actual_cost)))
    net = await db.scalar(
        select(func.sum(CreditTransaction.amount)).where(
            CreditTransaction.created_at >= datetime.now(UTC) - timedelta(days=1)
        )
    )
    return Overview(
        users_by_status={status: count for status, count in users},
        requests_by_state={state: count for state, count in requests},
        provider_cost_usd=cost or Decimal(0),
        available_microcredits=balances[0] or 0,
        reserved_microcredits=balances[1] or 0,
        credit_net_24h_microcredits=net or 0,
        database_ready=True,
    )


@router.get("/spend")
async def spend(
    actor: Operator,
    db: Db,
    limit: Size = 50,
    offset: Offset = 0,
) -> list[SpendView]:
    policy = await current_policy(db)
    caps = policy.settings.provider_caps_usd
    rows = await db.scalars(select(Budget).order_by(Budget.scope).offset(offset).limit(limit))
    return [
        SpendView(
            scope=row.scope,
            cap_usd=policy.settings.global_cap_usd
            if row.scope == "global"
            else caps.get(row.scope.removeprefix("provider:"), Decimal(0)),
            spent_usd=row.spent,
            reserved_usd=row.reserved,
        )
        for row in rows
    ]


@router.get("/users")
async def users(
    actor: Operator,
    db: Db,
    limit: Size = 50,
    offset: Offset = 0,
    q: Annotated[str | None, Query(min_length=1, max_length=320)] = None,
    status: AccountStatus | None = None,
) -> list[UserView]:
    query = select(User)
    if q is not None:
        terms = [
            User.email.icontains(q, autoescape=True),
            User.display_name.icontains(q, autoescape=True),
        ]
        try:
            terms.append(User.id == UUID(q))
        except ValueError:
            pass
        query = query.where(or_(*terms))
    if status is not None:
        query = query.where(User.status == status)
    rows = await db.scalars(query.order_by(User.id.desc()).offset(offset).limit(limit))
    return [UserView.model_validate(row, from_attributes=True) for row in rows]


async def account_target(db: AsyncSession, actor: Principal, user_id: UUID) -> User:
    await config_row(db)
    await lock_actor(db, actor)
    if actor.user.id == user_id:
        raise HTTPException(403)
    target = await db.get(User, user_id, with_for_update=True, populate_existing=True)
    if target is None or target.status == AccountStatus.DELETED:
        raise HTTPException(404)
    if actor.user.role == Role.ADMIN and target.role != Role.USER:
        raise HTTPException(403)
    return target


@router.patch("/users/{user_id}/status")
async def change_status(
    user_id: UUID,
    body: StatusChange,
    request: Request,
    actor: Operator,
    db: Db,
) -> UserView:
    target = await account_target(db, actor, user_id)
    previous = target.status
    target.status = AccountStatus.SUSPENDED if body.suspended else AccountStatus.ACTIVE
    if body.suspended:
        await db.execute(
            update(DeviceSession)
            .where(
                DeviceSession.user_id == user_id,
                DeviceSession.revoked_at.is_(None),
            )
            .values(revoked_at=datetime.now(UTC), revocation_reason="account_suspended")
        )
    record(
        db,
        request,
        actor,
        "user.status",
        str(user_id),
        body.reason,
        {"before": previous, "after": target.status},
    )
    await db.commit()
    return UserView.model_validate(target, from_attributes=True)


@router.patch("/users/{user_id}/role")
async def change_role(
    user_id: UUID,
    body: RoleChange,
    request: Request,
    actor: SuperAdmin,
    db: Db,
) -> UserView:
    target = await account_target(db, actor, user_id)
    if actor.user.role != Role.SUPER_ADMIN:
        raise HTTPException(403)
    previous = target.role
    target.role = body.role
    record(
        db,
        request,
        actor,
        "user.role",
        str(user_id),
        body.reason,
        {"before": previous, "after": target.role},
    )
    await db.commit()
    return UserView.model_validate(target, from_attributes=True)


def role_model_view(role: ModelRoleConfig, settings: Settings | None) -> RoleModelView:
    base_url, api_key = settings.role_credentials(role.role) if settings else (None, None)
    api_key_configured = api_key is not None and bool(api_key.get_secret_value().strip())
    configured = bool(base_url and api_key_configured)
    return RoleModelView(
        id=role.id,
        role=role.role,
        provider_id=role.provider_id,
        display_name=role.display_name,
        model_name=role.model_name,
        provider_type=role.provider_type,
        capabilities=sorted(role.capabilities),
        base_url=base_url,
        configured=configured,
        api_key_configured=api_key_configured,
        env_base_url=role.env_base_url,
        env_api_key=role.env_api_key,
    )


@router.get("/models")
async def models(request: Request, actor: Operator) -> list[RoleModelView]:
    settings = cast(Settings | None, getattr(request.app.state, "settings", None))
    return [role_model_view(role, settings) for role in MODEL_ROLES]


@router.get("/models/{model_id}")
async def model(model_id: PublicID, request: Request, actor: Operator) -> RoleModelView:
    role = ROLE_BY_ID.get(model_id)
    if role is None:
        raise HTTPException(404)
    settings = cast(Settings | None, getattr(request.app.state, "settings", None))
    return role_model_view(role, settings)


@router.get("/users/{user_id}/credits")
async def ledger(
    user_id: UUID, actor: Operator, db: Db, limit: Size = 50, offset: Offset = 0
) -> list[LedgerView]:
    rows = await db.scalars(
        select(CreditTransaction)
        .where(CreditTransaction.user_id == user_id)
        .order_by(CreditTransaction.id.desc())
        .offset(offset)
        .limit(limit)
    )
    return [LedgerView.model_validate(row, from_attributes=True) for row in rows]


@router.post("/users/{user_id}/credits", status_code=204)
async def adjust_credits(
    user_id: UUID,
    body: Adjustment,
    request: Request,
    actor: Operator,
    db: Db,
) -> Response:
    target = await account_target(db, actor, user_id)
    try:
        await adjust(
            db,
            actor,
            target.id,
            body.amount_microcredits,
            redact(body.reason),
            expires_at=body.expires_at,
        )
    except CreditError as error:
        raise HTTPException(
            409 if str(error) in {"insufficient_credits", "wallet_limit"} else 422,
            detail=str(error),
        ) from None
    record(
        db,
        request,
        actor,
        "credit.adjust",
        str(user_id),
        body.reason,
        {
            "amount_microcredits": str(body.amount_microcredits),
            "expires_at": body.expires_at.isoformat() if body.expires_at else None,
        },
    )
    await db.commit()
    return Response(status_code=204)


@router.get("/usage")
async def usage(
    actor: Operator,
    db: Db,
    limit: Size = 50,
    offset: Offset = 0,
    provider_id: PublicID | None = None,
    model_id: PublicID | None = None,
    request_id: UUID | None = None,
    user_id: UUID | None = None,
    status: Annotated[str | None, Query(max_length=16)] = None,
) -> list[UsageView]:
    query = select(Reservation)
    for column, value in (
        (Reservation.provider_id, provider_id),
        (Reservation.model_id, model_id),
        (Reservation.id, request_id),
        (Reservation.user_id, user_id),
        (Reservation.state, status),
    ):
        if value is not None:
            query = query.where(column == value)
    rows = await db.scalars(query.order_by(Reservation.id.desc()).offset(offset).limit(limit))
    return [UsageView.model_validate(row, from_attributes=True) for row in rows]


@router.post("/usage/{request_id}/reconcile")
async def reconcile(
    request_id: UUID,
    body: Reconciliation,
    request: Request,
    actor: Operator,
    db: Db,
) -> Settlement:
    item = await db.get(Reservation, request_id)
    if item is None or item.user_id is None:
        raise HTTPException(404)
    owner_id = item.user_id
    # The credit service owns the settlement transaction.
    db.expunge(actor.user)
    db.expunge(actor.session)
    await db.rollback()
    credits: Credits = request.app.state.credits
    try:
        amount = await credits.settle(
            owner_id,
            request_id,
            body.usage,
            actor=actor,
            reason=redact(body.reason),
            audit_request_id=UUID(request.state.request_id),
        )
    except PermissionError:
        raise HTTPException(403) from None
    except CreditError as error:
        status = 422 if str(error) in {"invalid_usage_units", "incomplete_usage"} else 409
        raise HTTPException(status, detail=str(error)) from None
    if amount is None:
        raise HTTPException(409)
    return Settlement(charged_microcredits=amount)


@router.get(
    "/settings",
    responses={503: {"model": ErrorEnvelope, "description": "Runtime policy unavailable"}},
)
async def read_settings(actor: SuperAdmin, db: Db) -> AdminPolicy:
    return admin_policy(await current_policy(db))


@router.patch(
    "/settings",
    responses={
        409: {"model": ErrorEnvelope, "description": "Stale policy version"},
        503: {"model": ErrorEnvelope, "description": "Runtime policy unavailable"},
    },
)
async def change_settings(
    body: SettingsWrite,
    request: Request,
    actor: SuperAdmin,
    db: Db,
) -> AdminPolicy:
    row = await config_row(db)
    await lock_actor(db, actor, super_admin=True)
    if row.version != body.version:
        raise HTTPException(409, detail="config_version_conflict")
    before = policy_from_row(row)
    if body.settings is not None:
        providers = set(await db.scalars(select(Provider.id))) | set(ROLE_BY_ID)
        if body.settings.provider_caps_usd.keys() - providers:
            raise HTTPException(422, detail="unknown_provider_cap")
        for table, old_days, new_days in (
            (
                Conversation,
                before.settings.history_retention_days,
                body.settings.history_retention_days,
            ),
            (TraceSpan, before.settings.trace_retention_days, body.settings.trace_retention_days),
        ):
            if new_days < old_days:
                cutoff = table.created_at + timedelta(days=new_days)
                await db.execute(
                    update(table).where(table.expires_at > cutoff).values(expires_at=cutoff)
                )
        row.settings = body.settings.model_dump(mode="json")
    if body.starter is not None and body.starter.model_dump() != before.starter.model_dump():
        row.starter_microcredits = body.starter.amount_microcredits
        row.starter_expiry_days = body.starter.expiry_days
        await configure_starter(
            db,
            actor,
            body.starter.amount_microcredits,
            body.starter.expiry_days,
            redact(body.reason),
        )
    row.version += 1
    after = policy_from_row(row)
    old_settings = before.settings.model_dump(mode="json")
    new_settings = after.settings.model_dump(mode="json")
    changed = [field for field in old_settings if old_settings[field] != new_settings[field]]
    if before.starter != after.starter:
        changed.append("starter")
    old_caps, new_caps = before.settings.provider_caps_usd, after.settings.provider_caps_usd
    record(
        db,
        request,
        actor,
        "settings.configure",
        "runtime",
        body.reason,
        {
            "version": row.version,
            "previous_version": before.version,
            "before": old_settings,
            "after": new_settings,
            "starter_before": before.starter.model_dump(mode="json"),
            "starter_after": after.starter.model_dump(mode="json"),
            "changed_fields": changed,
            "changed_provider_ids": sorted(
                key
                for key in old_caps.keys() | new_caps.keys()
                if old_caps.get(key) != new_caps.get(key)
            ),
        },
    )
    await db.commit()
    return admin_policy(after)


@router.get("/flags")
async def read_flags(actor: SuperAdmin, db: Db) -> ClientConfig:
    return await client_config(actor, db)


@router.put("/flags")
async def change_flags(
    body: FlagsWrite,
    request: Request,
    actor: SuperAdmin,
    db: Db,
) -> ClientConfig:
    row = await config_row(db)
    await lock_actor(db, actor)
    if actor.user.role != Role.SUPER_ADMIN:
        raise HTTPException(403)
    if row.version != body.version:
        raise HTTPException(409, detail="config_version_conflict")
    previous = policy_from_row(row).flags
    row.flags = body.flags.model_dump()
    row.version += 1
    record(
        db,
        request,
        actor,
        "flags.configure",
        "runtime",
        body.reason,
        {
            "version": row.version,
            "before": previous.model_dump(),
            "after": row.flags,
        },
    )
    await db.commit()
    return await client_config(actor, db)


@router.post("/users/{user_id}/traces/search")
async def search_traces(
    user_id: UUID,
    body: Reason,
    request: Request,
    actor: Operator,
    db: Db,
    filters: Annotated[TraceFilters, Query()],
) -> list[TraceSummary]:
    await lock_actor(db, actor)
    if await db.get(User, user_id) is None:
        raise HTTPException(404)
    rows = await list_traces(db, user_id, datetime.now(UTC), filters)
    record(db, request, actor, "trace.search", str(user_id), body.reason, {"returned": len(rows)})
    await db.commit()
    return [TraceSummary.model_validate(row) for row in rows]


@router.post("/users/{user_id}/traces/{trace_id}/metadata-access")
async def inspect_trace(
    user_id: UUID,
    trace_id: UUID,
    body: Reason,
    request: Request,
    actor: Operator,
    db: Db,
) -> TraceView:
    await lock_actor(db, actor)
    result = await get_trace(db, user_id, trace_id, datetime.now(UTC))
    if result is None:
        raise HTTPException(404)
    record(
        db,
        request,
        actor,
        "trace.metadata_access",
        str(user_id),
        body.reason,
        {"trace_id": str(trace_id)},
    )
    await db.commit()
    return result


@router.get("/audit")
async def audit_history(
    actor: Operator,
    db: Db,
    limit: Size = 50,
    offset: Offset = 0,
    actor_id: UUID | None = None,
    action: Annotated[str | None, Query(min_length=1, max_length=64)] = None,
) -> list[AuditView]:
    query = select(AuditEvent)
    if actor_id is not None:
        query = query.where(AuditEvent.actor_id == actor_id)
    if action is not None:
        query = query.where(AuditEvent.action == action)
    rows = await db.scalars(
        query.order_by(AuditEvent.created_at.desc(), AuditEvent.id.desc())
        .offset(offset)
        .limit(limit)
    )
    return [AuditView.model_validate(row, from_attributes=True) for row in rows]
