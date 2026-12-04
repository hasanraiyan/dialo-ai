from contextlib import suppress
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from typing import Annotated, cast
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Query, Request, Response
from sqlalchemy import func, or_, select, update
from sqlalchemy.exc import IntegrityError, SQLAlchemyError
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.http import Auth, Current, Db, check_transport, no_store, require_role
from app.auth.models import DeviceSession, User
from app.auth.service import Principal, lock_active_principal
from app.auth.types import AccountStatus, Client, Role
from app.catalogue.adapters import ProviderError
from app.catalogue.discovery import DiscoveryPage, discover
from app.catalogue.models import Model, PricingVersion, Provider, ProviderCredential
from app.catalogue.schemas import (
    Capability,
    ModelConfig,
    PublicID,
    RequestLimits,
)
from app.catalogue.secrets import CredentialUnavailable, valid_key
from app.catalogue.service import Catalogue, CatalogueAdmin, ModelUnavailable
from app.chat.schemas import Completion, Turn
from app.chat.service import prepare
from app.control.audit import audit
from app.control.models import AuditEvent, RuntimeConfig
from app.control.policy import Flags, current_policy
from app.control.schemas import (
    Adjustment,
    AdminPolicy,
    AuditView,
    ClientConfig,
    CredentialCreate,
    CredentialRotate,
    CredentialUpdate,
    CredentialView,
    DiscoverModels,
    FlagsWrite,
    ImportModels,
    LedgerView,
    ModelTest,
    ModelTestView,
    ModelView,
    ModelWrite,
    Overview,
    PricingView,
    PricingWrite,
    ProviderView,
    ProviderWrite,
    Reason,
    Reconciliation,
    RoleChange,
    SettingsWrite,
    Settlement,
    SpendView,
    StarterView,
    StatusChange,
    UsageView,
    UserView,
)
from app.core.identifiers import new_uuid7
from app.credits.models import Budget, CreditTransaction, Reservation, StarterPolicy, Wallet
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
    row = await db.get(RuntimeConfig, 1, with_for_update=True, populate_existing=True)
    if row is None:
        raise HTTPException(503)
    return row


async def admin_policy(request: Request, db: AsyncSession) -> AdminPolicy:
    policy = await current_policy(db, request.app.state.control_defaults, lock=True)
    latest = await db.scalar(select(StarterPolicy).order_by(StarterPolicy.id.desc()).limit(1))
    defaults = request.app.state.credits.config
    starter_amount = latest.amount if latest else defaults.starter_microcredits
    return AdminPolicy(
        **policy.model_dump(),
        starter=StarterView(
            amount_microcredits=starter_amount,
            amount_microcredits_exact=str(starter_amount),
            expiry_days=latest.expiry_days if latest else defaults.starter_expiry_days,
        ),
    )


@config_router.get("/config")
async def client_config(request: Request, principal: Current, db: Db) -> ClientConfig:
    policy = await current_policy(db, request.app.state.control_defaults)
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
    request: Request,
    actor: Operator,
    db: Db,
    limit: Size = 50,
    offset: Offset = 0,
) -> list[SpendView]:
    policy = await current_policy(db, request.app.state.control_defaults)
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


def provider_view(catalogue: Catalogue, row: Provider, ready: bool) -> ProviderView:
    adapter = catalogue.adapters.get(row.adapter)
    capabilities = set(adapter.capabilities) if adapter else set()
    if row.live_url is None:
        capabilities -= {Capability.LIVE, Capability.LIVE_AUDIO_INPUT, Capability.LIVE_AUDIO_OUTPUT}
    return ProviderView(
        id=row.id,
        display_name=row.display_name,
        adapter=row.adapter,
        enabled=row.enabled,
        base_url=row.base_url,
        live_url=row.live_url,
        capabilities=sorted(capabilities),
        credential_status="ready" if ready else "missing",
    )


@router.get("/providers")
async def providers(
    request: Request,
    actor: Operator,
    db: Db,
    limit: Size = 50,
    offset: Offset = 0,
) -> list[ProviderView]:
    catalogue: Catalogue = request.app.state.catalogue
    eligible = catalogue.eligible(Provider.id, Provider.endpoint_revision).correlate(Provider)
    rows = await db.execute(
        select(Provider, eligible.exists()).order_by(Provider.id).offset(offset).limit(limit)
    )
    return [provider_view(catalogue, row, ready) for row, ready in rows]


async def find_provider(db: AsyncSession, provider_id: str, *, lock: bool = False) -> Provider:
    row = await db.get(Provider, provider_id, with_for_update=lock)
    if row is None:
        raise HTTPException(404)
    return row


@router.get("/providers/{provider_id}")
async def provider(
    provider_id: PublicID, request: Request, actor: Operator, db: Db
) -> ProviderView:
    catalogue: Catalogue = request.app.state.catalogue
    row = await find_provider(db, provider_id)
    ready = await db.scalar(select(catalogue.eligible(row.id, row.endpoint_revision).exists()))
    return provider_view(catalogue, row, bool(ready))


@router.put("/providers/{provider_id}")
async def configure_provider(
    provider_id: PublicID,
    body: ProviderWrite,
    request: Request,
    actor: SuperAdmin,
    db: Db,
) -> ProviderView:
    await lock_actor(db, actor, super_admin=True)
    service: CatalogueAdmin = request.app.state.catalogue_admin
    before = await db.get(Provider, provider_id, with_for_update=True)
    previous = (
        {"enabled": before.enabled, "display_name": redact(before.display_name)} if before else None
    )
    endpoint_changed = before is None or (before.base_url, before.live_url) != (
        body.config.base_url,
        body.config.live_url,
    )
    try:
        await service.configure_provider(db, actor, provider_id, body.config)
    except PermissionError:
        raise HTTPException(403) from None
    except (ValueError, CredentialUnavailable):
        raise HTTPException(422, detail="invalid_provider_configuration") from None
    except IntegrityError:
        raise HTTPException(409, detail="provider_conflict") from None
    record(
        db,
        request,
        actor,
        "provider.configure",
        provider_id,
        body.reason,
        {
            "before": previous,
            "enabled": body.config.enabled,
            "display_name": redact(body.config.display_name),
            "endpoint_changed": endpoint_changed,
        },
    )
    await db.commit()
    return await provider(provider_id, request, actor, db)


def credential_view(row: ProviderCredential) -> CredentialView:
    return CredentialView(
        id=row.id,
        label=row.label,
        priority=row.priority,
        enabled=row.enabled,
        revoked=row.revoked_at is not None,
        masked="•••• " + row.id.hex[-8:],
        cooldown_until=row.cooldown_until,
        requests_per_minute=row.requests_per_minute,
        cleanup_pending=bool(row.retired_refs or (row.revoked_at is not None and row.secret_ref)),
    )


async def find_credential(
    db: AsyncSession,
    actor: Principal,
    provider_id: str,
    credential_id: UUID,
) -> ProviderCredential:
    await lock_actor(db, actor, super_admin=True)
    await find_provider(db, provider_id, lock=True)
    row = await db.get(ProviderCredential, credential_id, with_for_update=True)
    if row is None or row.provider_id != provider_id:
        raise HTTPException(404)
    return row


@router.get("/providers/{provider_id}/credentials")
async def provider_credentials(
    provider_id: PublicID,
    actor: SuperAdmin,
    db: Db,
    limit: Size = 50,
    offset: Offset = 0,
) -> list[CredentialView]:
    await find_provider(db, provider_id)
    rows = await db.scalars(
        select(ProviderCredential)
        .where(ProviderCredential.provider_id == provider_id)
        .order_by(ProviderCredential.priority, ProviderCredential.id)
        .offset(offset)
        .limit(limit)
    )
    return [credential_view(row) for row in rows]


@router.post("/providers/{provider_id}/credentials", status_code=201)
async def create_credential(
    provider_id: PublicID,
    body: CredentialCreate,
    request: Request,
    actor: SuperAdmin,
    db: Db,
) -> CredentialView:
    await lock_actor(db, actor, super_admin=True)
    provider = await find_provider(db, provider_id, lock=True)
    if provider.base_url is None:
        raise HTTPException(422)
    existing = await db.scalar(
        select(func.count())
        .select_from(ProviderCredential)
        .where(
            ProviderCredential.provider_id == provider_id, ProviderCredential.revoked_at.is_(None)
        )
    )
    if existing is not None and existing >= 20:
        raise HTTPException(409)
    catalogue: Catalogue = request.app.state.catalogue
    credential_id = new_uuid7()
    key = body.key.get_secret_value()
    try:
        valid_key(body.key)
    except CredentialUnavailable:
        raise HTTPException(422) from None
    try:
        reference = await catalogue.secrets.create(credential_id, body.key)
    except CredentialUnavailable:
        raise HTTPException(503) from None
    row = ProviderCredential(
        id=credential_id,
        provider_id=provider_id,
        endpoint_revision=provider.endpoint_revision,
        secret_ref=reference,
        label=body.label.replace(key, "[redacted]")[:100],
        priority=body.priority,
        enabled=body.enabled,
        requests_per_minute=body.requests_per_minute,
    )
    db.add(row)
    record(
        db,
        request,
        actor,
        "credential.create",
        str(row.id),
        body.reason.replace(key, "[redacted]"),
        {"provider_id": provider_id, "enabled": row.enabled, "priority": row.priority},
    )
    try:
        await db.flush()
    except SQLAlchemyError:
        await db.rollback()
        with suppress(CredentialUnavailable):
            await catalogue.secrets.remove(reference)
        raise HTTPException(503) from None
    # A commit failure can have an unknown outcome. Retain the version in that
    # case so a committed credential remains usable and operators can reconcile it.
    await db.commit()
    return credential_view(row)


@router.patch("/providers/{provider_id}/credentials/{credential_id}")
async def update_credential(
    provider_id: PublicID,
    credential_id: UUID,
    body: CredentialUpdate,
    request: Request,
    actor: SuperAdmin,
    db: Db,
) -> CredentialView:
    row = await find_credential(db, actor, provider_id, credential_id)
    if row.revoked_at is not None or row.secret_ref is None:
        raise HTTPException(409)
    changes = body.model_dump(exclude_unset=True, exclude={"reason"})
    if not changes or any(
        value is None and field != "requests_per_minute" for field, value in changes.items()
    ):
        raise HTTPException(422)
    catalogue: Catalogue = request.app.state.catalogue
    try:
        key = (await catalogue.secrets.access(row.secret_ref)).get_secret_value()
    except CredentialUnavailable:
        if body.enabled is True or body.label is not None:
            raise HTTPException(503) from None
        key = None
    if body.label is not None and key:
        changes["label"] = body.label.replace(key, "[redacted]")[:100]
    prior = {
        "enabled": row.enabled,
        "priority": row.priority,
        "requests_per_minute": row.requests_per_minute,
    }
    for field, value in changes.items():
        setattr(row, field, value)
    record(
        db,
        request,
        actor,
        "credential.configure",
        str(row.id),
        body.reason.replace(key, "[redacted]") if key else body.reason,
        {
            "provider_id": provider_id,
            "before": prior,
            "enabled": row.enabled,
            "priority": row.priority,
            "requests_per_minute": row.requests_per_minute,
        },
    )
    await db.commit()
    return credential_view(row)


async def cleanup_credential(
    db: AsyncSession, catalogue: Catalogue, credential_id: UUID
) -> CredentialView:
    row = await db.get(
        ProviderCredential, credential_id, with_for_update=True, populate_existing=True
    )
    if row is None:
        raise HTTPException(404)
    try:
        if row.revoked_at:
            if row.secret_ref:
                await catalogue.secrets.remove(row.secret_ref)
                row.secret_ref = None
            row.retired_refs = []
        else:
            while row.retired_refs:
                await catalogue.secrets.destroy(row.retired_refs[0])
                row.retired_refs = row.retired_refs[1:]
    except CredentialUnavailable:
        pass
    await db.commit()
    return credential_view(row)


@router.post("/providers/{provider_id}/credentials/{credential_id}/rotate")
async def rotate_credential(
    provider_id: PublicID,
    credential_id: UUID,
    body: CredentialRotate,
    request: Request,
    actor: SuperAdmin,
    db: Db,
) -> CredentialView:
    row = await find_credential(db, actor, provider_id, credential_id)
    if row.revoked_at is not None or row.secret_ref is None:
        raise HTTPException(409)
    catalogue: Catalogue = request.app.state.catalogue
    old_ref = row.secret_ref
    # Bound the retirement queue when Secret Manager is partially unavailable.
    try:
        if len(row.retired_refs) >= 10:
            await catalogue.secrets.destroy(row.retired_refs[0])
            row.retired_refs = row.retired_refs[1:]
        valid_key(body.key)
        reference = await catalogue.secrets.rotate(old_ref, body.key)
    except CredentialUnavailable:
        raise HTTPException(503) from None
    row.secret_ref = reference
    row.retired_refs = [*row.retired_refs, old_ref]
    row.cooldown_until = None
    record(
        db,
        request,
        actor,
        "credential.rotate",
        str(row.id),
        body.reason.replace(body.key.get_secret_value(), "[redacted]"),
        {"provider_id": provider_id},
    )
    try:
        await db.flush()
    except SQLAlchemyError:
        await db.rollback()
        with suppress(CredentialUnavailable):
            await catalogue.secrets.destroy(reference)
        raise HTTPException(503) from None
    await db.commit()
    return await cleanup_credential(db, catalogue, credential_id)


@router.delete("/providers/{provider_id}/credentials/{credential_id}")
async def revoke_credential(
    provider_id: PublicID,
    credential_id: UUID,
    body: Reason,
    request: Request,
    actor: SuperAdmin,
    db: Db,
) -> CredentialView:
    row = await find_credential(db, actor, provider_id, credential_id)
    catalogue: Catalogue = request.app.state.catalogue
    if row.revoked_at is None:
        row.enabled = False
        row.revoked_at = datetime.now(UTC)
        record(
            db,
            request,
            actor,
            "credential.revoke",
            str(row.id),
            body.reason,
            {"provider_id": provider_id},
        )
    await db.commit()
    return await cleanup_credential(db, catalogue, credential_id)


async def fetch_models(
    provider_id: str,
    body: DiscoverModels,
    request: Request,
    db: AsyncSession,
) -> DiscoveryPage:
    row = await find_provider(db, provider_id)
    catalogue: Catalogue = request.app.state.catalogue
    try:
        credential = await catalogue.credential(db, row, check_quota=False)
    except CredentialUnavailable:
        raise HTTPException(422) from None
    # Release the database connection before the bounded upstream operation.
    await db.commit()
    try:
        return await discover(catalogue.http, row, credential, body.cursor, body.limit)
    except ProviderError as error:
        await credential.report_failure(request.app.state.database.sessions, error.code)
        if error.code == "invalid_cursor":
            raise HTTPException(422) from None
        raise HTTPException(502) from None


@router.post("/providers/{provider_id}/test-connection")
async def test_connection(
    provider_id: PublicID,
    request: Request,
    actor: Operator,
    db: Db,
) -> dict[str, str | int]:
    page = await fetch_models(provider_id, DiscoverModels(), request, db)
    return {"status": "ok", "count": len(page.models)}


@router.post("/providers/{provider_id}/discover")
async def discover_models(
    provider_id: PublicID,
    body: DiscoverModels,
    request: Request,
    actor: Operator,
    db: Db,
) -> DiscoveryPage:
    return await fetch_models(provider_id, body, request, db)


@router.post("/providers/{provider_id}/import", status_code=201)
async def import_models(
    provider_id: PublicID,
    body: ImportModels,
    request: Request,
    actor: Operator,
    db: Db,
) -> list[ModelView]:
    await lock_actor(db, actor)
    await find_provider(db, provider_id, lock=True)
    catalogue: CatalogueAdmin = request.app.state.catalogue_admin
    imported: list[ModelView] = []
    for item in body.models:
        existing = await db.scalar(
            select(Model).where(
                Model.provider_id == provider_id, Model.upstream_id == item.upstream_id
            )
        )
        if existing is not None:
            continue
        if await db.get(Model, item.id) is not None:
            raise HTTPException(409)
        config = ModelConfig(
            upstream_id=item.upstream_id,
            display_name=item.display_name,
            capabilities=frozenset(),
            limits=RequestLimits(),
        )
        try:
            await catalogue.configure_model(db, actor, item.id, provider_id, config)
        except ValueError:
            raise HTTPException(422) from None
        except IntegrityError:
            raise HTTPException(409) from None
        imported.append(ModelView(id=item.id, provider_id=provider_id, **config.model_dump()))
        record(
            db, request, actor, "model.import", item.id, body.reason, {"provider_id": provider_id}
        )
    await db.commit()
    return imported


@router.post("/models/{model_id}/test")
async def test_model(
    model_id: PublicID,
    body: ModelTest,
    request: Request,
    actor: Operator,
    db: Db,
) -> ModelTestView:
    await lock_actor(db, actor)
    inference_id = new_uuid7()
    record(
        db,
        request,
        actor,
        "model.test",
        model_id,
        body.reason,
        {"inference_id": str(inference_id), "max_output_tokens": body.max_output_tokens},
    )
    await db.commit()
    credits = cast(Credits, request.app.state.credits)

    async def check() -> None:
        async with credits.sessions() as session:
            await lock_actor(session, actor)

    try:
        flight = await prepare(
            credits,
            actor,
            Completion(
                model=model_id,
                messages=[Turn(role="user", content=body.prompt)],
                max_completion_tokens=body.max_output_tokens,
            ),
            check,
            min(request.app.state.chat_timeout, 30),
            inference_id,
            None,
            request.app.state.trace_retention_days,
            request.app.state.trace_sample_rate,
            request.app.state.trace_sessions,
            preview=True,
            inference_id=inference_id,
        )
    except (CredentialUnavailable, ModelUnavailable, CreditError):
        raise HTTPException(422) from None
    try:
        await flight.complete()
    except (ProviderError, CreditError):
        return ModelTestView(
            inference_id=inference_id, status="failed", usage=flight.result.usage or {}
        )
    finally:
        await flight.close()
    return ModelTestView(inference_id=inference_id, status="ok", usage=flight.result.usage or {})


@router.get("/models")
async def models(actor: Operator, db: Db, limit: Size = 50, offset: Offset = 0) -> list[ModelView]:
    rows = await db.scalars(select(Model).order_by(Model.id).offset(offset).limit(limit))
    return [ModelView.model_validate(row, from_attributes=True) for row in rows]


@router.get("/models/{model_id}")
async def model(model_id: PublicID, actor: Operator, db: Db) -> ModelView:
    row = await db.get(Model, model_id)
    if row is None:
        raise HTTPException(404)
    return ModelView.model_validate(row, from_attributes=True)


@router.put("/models/{model_id}")
async def configure_model(
    model_id: PublicID,
    body: ModelWrite,
    request: Request,
    actor: Operator,
    db: Db,
) -> ModelView:
    await lock_actor(db, actor)
    service: CatalogueAdmin = request.app.state.catalogue_admin
    existing = await db.get(Model, model_id, with_for_update=True)
    before = ModelView.model_validate(existing, from_attributes=True) if existing else None
    try:
        await service.configure_model(db, actor, model_id, body.provider_id, body.config)
    except ValueError:
        raise HTTPException(422, detail="invalid_model_configuration") from None
    except IntegrityError:
        raise HTTPException(409, detail="model_conflict") from None
    after = body.config.model_dump(mode="json")
    after["display_name"] = redact(body.config.display_name)
    prior = before.model_dump(mode="json") if before else None
    if prior is not None and before is not None:
        prior["display_name"] = redact(before.display_name)
    record(
        db,
        request,
        actor,
        "model.configure",
        model_id,
        body.reason,
        {
            "before": prior,
            "after": after,
            "provider_id": body.provider_id,
        },
    )
    await db.commit()
    return await model(model_id, actor, db)


@router.delete("/models/{model_id}", status_code=204)
async def disable_model(
    model_id: PublicID,
    body: Reason,
    request: Request,
    actor: Operator,
    db: Db,
) -> Response:
    await lock_actor(db, actor)
    row = await db.get(Model, model_id, with_for_update=True)
    if row is None:
        raise HTTPException(404)
    previous = row.enabled
    row.enabled = False
    record(
        db,
        request,
        actor,
        "model.disable",
        model_id,
        body.reason,
        {"before": previous, "after": False},
    )
    await db.commit()
    return Response(status_code=204)


@router.get("/models/{model_id}/pricing")
async def pricing(
    model_id: PublicID,
    actor: Operator,
    db: Db,
    limit: Size = 50,
    offset: Offset = 0,
) -> list[PricingView]:
    rows = await db.scalars(
        select(PricingVersion)
        .where(PricingVersion.model_id == model_id)
        .order_by(PricingVersion.version.desc())
        .offset(offset)
        .limit(limit)
    )
    return [PricingView.model_validate(row, from_attributes=True) for row in rows]


@router.post("/models/{model_id}/pricing", status_code=201)
async def publish_pricing(
    model_id: PublicID,
    body: PricingWrite,
    request: Request,
    actor: Operator,
    db: Db,
) -> PricingView:
    await lock_actor(db, actor)
    service: CatalogueAdmin = request.app.state.catalogue_admin
    try:
        row = await service.publish_pricing(db, actor, model_id, body.pricing)
    except ModelUnavailable:
        raise HTTPException(404) from None
    except ValueError:
        raise HTTPException(422, detail="invalid_pricing") from None
    record(
        db,
        request,
        actor,
        "pricing.publish",
        model_id,
        body.reason,
        {"version": row.version, "rates": row.rates},
    )
    await db.commit()
    return PricingView.model_validate(row, from_attributes=True)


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


@router.get("/settings")
async def read_settings(request: Request, actor: SuperAdmin, db: Db) -> AdminPolicy:
    return await admin_policy(request, db)


@router.patch("/settings")
async def change_settings(
    body: SettingsWrite,
    request: Request,
    actor: SuperAdmin,
    db: Db,
) -> AdminPolicy:
    row = await config_row(db)
    await lock_actor(db, actor)
    if actor.user.role != Role.SUPER_ADMIN:
        raise HTTPException(403)
    if row.version != body.version:
        raise HTTPException(409, detail="config_version_conflict")
    before = await admin_policy(request, db)
    if body.settings is not None:
        providers = set(await db.scalars(select(Provider.id)))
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
    if body.starter is not None:
        await configure_starter(
            db,
            actor,
            body.starter.amount_microcredits,
            body.starter.expiry_days,
            redact(body.reason),
        )
    row.version += 1
    record(
        db,
        request,
        actor,
        "settings.configure",
        "runtime",
        body.reason,
        {
            "version": row.version,
            "before": before.settings.model_dump(mode="json"),
            "after": row.settings,
            "starter_before": before.starter.model_dump(
                mode="json", exclude={"amount_microcredits_exact"}
            ),
            "starter_after": (body.starter or before.starter).model_dump(
                mode="json", exclude={"amount_microcredits_exact"}
            ),
        },
    )
    await db.commit()
    return await admin_policy(request, db)


@router.get("/flags")
async def read_flags(request: Request, actor: SuperAdmin, db: Db) -> ClientConfig:
    return await client_config(request, actor, db)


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
    previous = Flags.model_validate(row.flags)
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
    return await client_config(request, actor, db)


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
) -> list[AuditView]:
    query = select(AuditEvent)
    if actor_id is not None:
        query = query.where(AuditEvent.actor_id == actor_id)
    rows = await db.scalars(
        query.order_by(AuditEvent.created_at.desc(), AuditEvent.id.desc())
        .offset(offset)
        .limit(limit)
    )
    return [AuditView.model_validate(row, from_attributes=True) for row in rows]
