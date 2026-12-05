from datetime import UTC, datetime
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Query, Request
from sqlalchemy import func, or_, select, update
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.http import Auth, Current, Db, check_transport, no_store, require_role
from app.auth.models import DeviceSession, User
from app.auth.service import Principal, lock_active_principal
from app.auth.types import AccountStatus, Client, Role
from app.control.audit import audit, redact
from app.control.models import AuditEvent, RuntimeConfig
from app.control.policy import PolicyUnavailable, Settings, policy_from_row
from app.control.schemas import (
    AdminPolicy,
    AuditView,
    ClientConfig,
    FlagsWrite,
    Overview,
    RoleChange,
    SettingsWrite,
    StatusChange,
    UserView,
)
from app.core.errors import ErrorEnvelope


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


@config_router.get("/config")
async def client_config(principal: Current, db: Db) -> ClientConfig:
    row = await config_row_read(db)
    policy = policy_from_row(row)
    return ClientConfig(
        version=policy.version,
        flags=dict(row.flags),
        user_requests_per_minute=policy.settings.user_requests_per_minute,
    )


async def config_row_read(db: AsyncSession) -> RuntimeConfig:
    try:
        row = await db.get(RuntimeConfig, 1, populate_existing=True)
    except (SQLAlchemyError, TimeoutError, OSError):
        raise PolicyUnavailable() from None
    if row is None:
        raise PolicyUnavailable()
    return row


@router.get("/overview")
async def overview(actor: Operator, db: Db) -> Overview:
    users = await db.execute(select(User.status, func.count()).group_by(User.status))
    return Overview(
        users_by_status={status: count for status, count in users},
        database_ready=True,
    )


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


@router.get(
    "/settings",
    responses={503: {"model": ErrorEnvelope, "description": "Runtime policy unavailable"}},
)
async def read_settings(actor: SuperAdmin, db: Db) -> AdminPolicy:
    row = await config_row_read(db)
    policy = policy_from_row(row)
    return AdminPolicy(
        version=policy.version,
        settings=policy.settings.model_dump(mode="json"),
        flags=dict(row.flags),
    )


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
    validated = Settings.model_validate(body.settings)
    row.settings = validated.model_dump(mode="json")
    row.version += 1
    after = policy_from_row(row)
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
            "before": before.settings.model_dump(mode="json"),
            "after": after.settings.model_dump(mode="json"),
        },
    )
    await db.commit()
    return AdminPolicy(
        version=after.version,
        settings=after.settings.model_dump(mode="json"),
        flags=dict(row.flags),
    )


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
    await lock_actor(db, actor, super_admin=True)
    if row.version != body.version:
        raise HTTPException(409, detail="config_version_conflict")
    previous = dict(row.flags)
    row.flags = dict(body.flags)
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
            "before": previous,
            "after": row.flags,
        },
    )
    await db.commit()
    return await client_config(actor, db)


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
