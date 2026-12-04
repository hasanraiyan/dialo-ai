import re
from collections.abc import Mapping
from datetime import datetime, timedelta
from decimal import ROUND_CEILING, Decimal, localcontext
from uuid import UUID

from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.auth.models import User
from app.auth.service import Principal, lock_active_principal
from app.auth.types import Role
from app.catalogue.models import PricingVersion, ProviderCredential
from app.catalogue.schemas import Capability, PricingInput, UsageUnit
from app.catalogue.service import Catalogue, ModelUnavailable, RoutingSnapshot, SelectedCredential
from app.control.audit import audit
from app.control.policy import Policy, Settings, current_policy
from app.credits.config import MAX_UNITS, SUBUNITS, CreditSettings
from app.credits.limits import count_request, lock_budgets, prune_windows
from app.credits.models import Grant, LiveLease, RateWindow, Reservation, Wallet
from app.credits.wallet import (
    CreditError,
    allocate,
    clock,
    expire,
    lock_wallet,
    record,
    require_operator,
)


def price_usage(version: PricingVersion, units: dict[UsageUnit, int]) -> tuple[int, Decimal]:
    rates = PricingInput.model_validate({"rates": version.rates}).rates
    if not units.keys() <= rates.keys() or any(
        type(value) is not int or not 0 <= value <= MAX_UNITS for value in units.values()
    ):
        raise CreditError("invalid_usage_units")
    with localcontext() as context:
        context.prec = 50
        credits = sum(
            (rates[unit].credits_per_unit * count for unit, count in units.items()), Decimal(0)
        )
        cost = sum(
            (rates[unit].provider_cost_usd * count for unit, count in units.items()), Decimal(0)
        )
        amount = int((credits * SUBUNITS).to_integral_value(rounding=ROUND_CEILING))
    return amount, cost


class Credits:
    def __init__(
        self,
        sessions: async_sessionmaker[AsyncSession],
        catalogue: Catalogue,
        config: CreditSettings,
        policy_defaults: Settings | None = None,
    ) -> None:
        self.sessions = sessions
        self.catalogue = catalogue
        self.config = config
        self.policy_defaults = policy_defaults

    async def runtime_policy(self, db: AsyncSession) -> Policy | None:
        if self.policy_defaults is None:
            return None
        defaults = self.policy_defaults.model_copy(
            update=self.config.model_dump(include=set(Settings.model_fields))
        )
        return await current_policy(db, defaults)

    async def _runtime_credits(self, db: AsyncSession) -> CreditSettings:
        policy = await self.runtime_policy(db)
        return policy.settings.credit_settings(self.config) if policy else self.config

    @staticmethod
    def _quotas(
        config: CreditSettings,
        user_id: UUID,
        model_id: str,
        capability: Capability,
    ) -> dict[str, int]:
        return {
            f"user:{user_id}": config.user_requests_per_minute,
            f"model:{model_id}": config.model_requests_per_minute,
            f"request:{capability.value}": config.capability_requests_per_minute,
        }

    @staticmethod
    def _check_request_limits(
        capability: Capability,
        limits: dict[str, int | None],
        maximum: Mapping[str, int],
    ) -> None:
        for unit, key in (
            (UsageUnit.INPUT_TOKEN, "max_input_tokens"),
            (UsageUnit.OUTPUT_TOKEN, "max_output_tokens"),
            (UsageUnit.IMAGE, "max_images"),
        ):
            limit = limits.get(key)
            if (
                capability is not Capability.LIVE
                and limit is not None
                and maximum.get(unit, 0) > limit
            ):
                raise CreditError("model_limit")

    async def _check_dispatch(
        self,
        db: AsyncSession,
        item: Reservation,
        now: datetime,
        required: frozenset[Capability] = frozenset(),
        *,
        preview: bool = False,
    ) -> datetime:
        capability = Capability(item.capability)
        config = self.config
        deadline = item.deadline
        policy = await self.runtime_policy(db)
        if policy is not None:
            if not policy.flags.allows(capability):
                raise CreditError("feature_disabled")
            config = policy.settings.credit_settings(self.config)
            if capability is Capability.LIVE:
                deadline = min(
                    deadline,
                    item.created_at + timedelta(seconds=policy.settings.live_session_seconds),
                )
        try:
            model, _, _ = await self.catalogue.lookup(
                db, item.model_id, capability, preview=preview
            )
        except ModelUnavailable:
            raise CreditError("model_not_found") from None
        if not required.issubset(model.capabilities):
            raise CreditError("model_not_found")
        self._check_request_limits(capability, model.limits, item.maximum_units)
        model_seconds = model.limits.get("max_session_seconds")
        if model_seconds is not None:
            deadline = min(deadline, item.created_at + timedelta(seconds=model_seconds))
        if now >= deadline:
            raise CreditError(
                "live_session_inactive"
                if capability is Capability.LIVE
                else "reservation_not_startable"
            )
        quotas = self._quotas(config, item.user_id, item.model_id, capability)
        expiry = now.replace(second=0, microsecond=0) + timedelta(minutes=1)
        windows = await db.scalars(
            select(RateWindow).where(
                RateWindow.scope.in_(quotas),
                RateWindow.expires_at == expiry,
            )
        )
        if any(window.requests > quotas[window.scope] for window in windows):
            raise CreditError("rate_limited")
        for budget in await lock_budgets(db, config, item.provider_id):
            if budget.cap <= 0 or budget.spent + budget.reserved > budget.cap:
                raise CreditError("spending_cap")
        return deadline

    async def reserve(
        self,
        *,
        user_id: UUID,
        request_id: UUID,
        model_id: str,
        capability: Capability,
        maximum: dict[UsageUnit, int],
        duration_seconds: int,
        required_capabilities: frozenset[Capability] = frozenset(),
        idempotency_digest: str | None = None,
        route: RoutingSnapshot | None = None,
        credential: SelectedCredential | None = None,
        preview: bool = False,
    ) -> Reservation:
        if not 1 <= duration_seconds <= 3600 or not maximum or not any(maximum.values()):
            raise CreditError("invalid_reservation")
        async with self.sessions.begin() as db:
            await self._check_active(db, user_id)
            wallet = await lock_wallet(db, user_id)
            now = await clock(db)
            await expire(db, wallet, now)
            if await db.get(Reservation, request_id):
                raise CreditError("duplicate_request")
            if idempotency_digest is not None and await db.scalar(
                select(Reservation.id).where(
                    Reservation.user_id == user_id,
                    Reservation.idempotency_digest == idempotency_digest,
                )
            ):
                raise CreditError("duplicate_request")
            model, provider, price = await self.catalogue.lookup(
                db, model_id, capability, preview=preview
            )
            if route is not None and route != RoutingSnapshot.capture(model, provider, price):
                raise ModelUnavailable()
            key_limit = None
            if credential is not None:
                row = await db.get(ProviderCredential, credential.id, with_for_update=True)
                if (
                    row is None
                    or row.provider_id != provider.id
                    or not row.enabled
                    or row.secret_ref != credential.reference
                    or (row.cooldown_until is not None and row.cooldown_until > now)
                ):
                    raise ModelUnavailable()
                key_limit = row.requests_per_minute
            if not required_capabilities.issubset(model.capabilities):
                raise CreditError(
                    "unsupported_image_operation"
                    if capability is Capability.IMAGE
                    else "unsupported_chat_feature"
                )
            if capability is Capability.LIVE:
                lease = await db.get(LiveLease, user_id)
                if lease and lease.expires_at > now:
                    raise CreditError("live_session_active")
                if lease:
                    await db.delete(lease)
                    await db.flush()
            self._check_request_limits(
                capability, model.limits, {unit.value: value for unit, value in maximum.items()}
            )
            time_limit = model.limits.get("max_session_seconds")
            if time_limit is not None and duration_seconds > time_limit:
                raise CreditError("model_limit")
            config = self.config
            policy = await self.runtime_policy(db)
            if policy is not None:
                if not policy.flags.allows(capability):
                    raise CreditError("feature_disabled")
                if capability is Capability.LIVE:
                    duration_seconds = min(duration_seconds, policy.settings.live_session_seconds)
                config = policy.settings.credit_settings(self.config)
            quotas = self._quotas(config, user_id, model.id, capability)
            if credential is not None and key_limit is not None:
                quotas[f"credential:{credential.id}"] = key_limit
            await count_request(db, now, quotas)
            credits, cost = price_usage(price, maximum)
            allocations = await self._hold(db, wallet, provider.id, credits, cost, config)
            deadline = now + timedelta(seconds=duration_seconds)
            recover_at = deadline + timedelta(seconds=self.config.reconciliation_grace_seconds)
            reservation = Reservation(
                id=request_id,
                user_id=user_id,
                model_id=model.id,
                provider_id=provider.id,
                price_id=price.id,
                capability=capability.value,
                credits=credits,
                provider_cost=cost,
                idempotency_digest=idempotency_digest,
                allocations=allocations,
                maximum_units={unit.value: count for unit, count in maximum.items()},
                state="held",
                deadline=deadline,
                recover_at=recover_at,
                created_at=now,
            )
            db.add(reservation)
            if capability is Capability.LIVE:
                await db.flush()
                db.add(
                    LiveLease(
                        user_id=user_id,
                        reservation_id=request_id,
                        expires_at=recover_at,
                    )
                )
            return reservation

    async def _hold(
        self,
        db: AsyncSession,
        wallet: Wallet,
        provider_id: str,
        credits: int,
        cost: Decimal,
        config: CreditSettings,
    ) -> dict[str, int]:
        if wallet.available == 0 or credits > wallet.available:
            raise CreditError("insufficient_credits")
        budgets = await lock_budgets(db, config, provider_id)
        for budget in budgets:
            if budget.cap <= 0 or budget.spent + budget.reserved + cost > budget.cap:
                raise CreditError("spending_cap")
            budget.reserved += cost
        allocations = await allocate(db, wallet, credits)
        wallet.reserved += credits
        return allocations

    @staticmethod
    async def _check_active(db: AsyncSession, user_id: UUID) -> None:
        active = await db.scalar(
            select(User.id)
            .where(User.id == user_id, User.status == "active")
            .with_for_update(read=True)
        )
        if active is None:
            raise CreditError("inactive_user")

    async def _owned(
        self, db: AsyncSession, user_id: UUID, request_id: UUID
    ) -> tuple[Wallet, Reservation]:
        wallet = await lock_wallet(db, user_id)
        item = await db.get(Reservation, request_id, populate_existing=True)
        if item is None or item.user_id != user_id:
            raise CreditError("reservation_missing")
        return wallet, item

    async def start(
        self,
        user_id: UUID,
        request_id: UUID,
        required: frozenset[Capability] = frozenset(),
        *,
        preview: bool = False,
    ) -> datetime:
        """Commit this transition before sending upstream. Enforce the returned stop deadline."""
        async with self.sessions.begin() as db:
            await self._check_active(db, user_id)
            _, item = await self._owned(db, user_id, request_id)
            if item.state != "held" or item.deadline <= await clock(db):
                raise CreditError("reservation_not_startable")
            deadline = await self._check_dispatch(
                db, item, await clock(db), required, preview=preview
            )
            item.state = "started"
            return deadline

    async def check_running(
        self,
        user_id: UUID,
        request_id: UUID,
        required: frozenset[Capability],
        *,
        preview: bool = False,
    ) -> None:
        async with self.sessions.begin() as db:
            await self._check_active(db, user_id)
            _, item = await self._owned(db, user_id, request_id)
            if item.state == "started":
                await self._check_dispatch(db, item, await clock(db), required, preview=preview)

    async def extend_live(
        self, user_id: UUID, request_id: UUID, maximum: dict[UsageUnit, int]
    ) -> None:
        """Authorize a cumulative usage ceiling before forwarding the next live chunk."""
        if not maximum or any(type(value) is not int or value < 0 for value in maximum.values()):
            raise CreditError("invalid_usage_units")
        async with self.sessions.begin() as db:
            await self._check_active(db, user_id)
            wallet, item = await self._owned(db, user_id, request_id)
            now = await clock(db)
            if (
                item.capability != Capability.LIVE
                or item.state != "started"
                or now >= item.deadline
            ):
                raise CreditError("live_session_inactive")
            await self._check_dispatch(db, item, now)
            if maximum == item.maximum_units:
                return
            if any(
                maximum.get(UsageUnit(unit), -1) < count
                for unit, count in item.maximum_units.items()
            ):
                raise CreditError("live_ceiling_decreased")
            await expire(db, wallet, now)
            price = await db.get(PricingVersion, item.price_id)
            if price is None:
                raise RuntimeError("Pinned pricing row unavailable.")
            credits, cost = price_usage(price, maximum)
            allocations = await self._hold(
                db,
                wallet,
                item.provider_id,
                credits - item.credits,
                cost - item.provider_cost,
                await self._runtime_credits(db),
            )
            combined = dict(item.allocations)
            for grant_id, amount in allocations.items():
                combined[grant_id] = combined.get(grant_id, 0) + amount
            item.allocations = combined
            item.maximum_units = {unit.value: count for unit, count in maximum.items()}
            item.credits = credits
            item.provider_cost = cost

    async def checkpoint_live(
        self,
        user_id: UUID,
        request_id: UUID,
        verified: dict[UsageUnit, int],
        *,
        unclassified: tuple[int, int] = (0, 0),
    ) -> None:
        """Persist cumulative live usage without releasing the session's hold."""
        async with self.sessions.begin() as db:
            _, item = await self._owned(db, user_id, request_id)
            if item.capability != Capability.LIVE or item.state != "started":
                raise CreditError("live_session_inactive")
            if any(
                verified.get(UsageUnit(unit), -1) < count
                for unit, count in (item.usage or {}).items()
            ):
                raise CreditError("conflicting_settlement")
            price = await db.get(PricingVersion, item.price_id)
            if price is None:
                raise RuntimeError("Pinned pricing row unavailable.")
            price_usage(price, verified)
            input_gap, output_gap = unclassified
            if (
                not item.unclassified_input <= input_gap <= MAX_UNITS
                or not item.unclassified_output <= output_gap <= MAX_UNITS
            ):
                raise CreditError("conflicting_settlement")
            item.usage = {unit.value: count for unit, count in verified.items()}
            item.unclassified_input = input_gap
            item.unclassified_output = output_gap

    async def check_live(self, user_id: UUID, request_id: UUID) -> None:
        async with self.sessions.begin() as db:
            await self._check_active(db, user_id)
            _, item = await self._owned(db, user_id, request_id)
            lease = await db.get(LiveLease, user_id)
            if (
                item.capability != Capability.LIVE
                or item.state != "started"
                or lease is None
                or lease.reservation_id != item.id
                or item.deadline <= await clock(db)
            ):
                raise CreditError("live_session_inactive")
            await self._check_dispatch(db, item, await clock(db))

    async def mark_live_pending(self, user_id: UUID, request_id: UUID) -> None:
        """Retain an uncertain hold after the caller has closed its live transport."""
        async with self.sessions.begin() as db:
            wallet, item = await self._owned(db, user_id, request_id)
            if item.capability != Capability.LIVE or item.state not in {"started", "pending"}:
                raise CreditError("live_session_inactive")
            await self._consume_live_checkpoint(db, wallet, item, await clock(db))
            item.state = "pending"
            await db.execute(delete(LiveLease).where(LiveLease.reservation_id == item.id))

    async def _consume_live_checkpoint(
        self, db: AsyncSession, wallet: Wallet, item: Reservation, now: datetime
    ) -> None:
        if not item.usage or item.actual_cost is not None:
            return
        price = await db.get(PricingVersion, item.price_id)
        if price is None:
            raise RuntimeError("Pinned pricing row unavailable.")
        amount, cost = price_usage(
            price, {UsageUnit(unit): count for unit, count in item.usage.items()}
        )
        charged = min(item.credits, amount)
        left = charged
        allocations = {}
        for grant_id, held in item.allocations.items():
            consumed = min(left, held)
            left -= consumed
            if held > consumed:
                allocations[grant_id] = held - consumed
        if left:
            raise RuntimeError("Credit hold allocation is inconsistent.")
        wallet.reserved -= charged
        item.credits -= charged
        item.allocations = allocations
        reserved_cost = min(item.provider_cost, cost)
        for budget in await lock_budgets(db, await self._runtime_credits(db), item.provider_id):
            with localcontext() as context:
                context.prec = 50
                budget.reserved -= reserved_cost
                budget.spent += cost
        item.provider_cost -= reserved_cost
        item.overrun = Decimal(amount - charged)
        item.charged = charged
        item.actual_cost = cost
        if charged:
            record(db, wallet, now, -charged, "usage", request_id=item.id)

    async def cancel_before_start(self, user_id: UUID, request_id: UUID) -> None:
        async with self.sessions.begin() as db:
            wallet, item = await self._owned(db, user_id, request_id)
            if item.state == "released":
                return
            if item.state != "held":
                raise CreditError("reservation_already_started")
            await self._release(db, wallet, item, await clock(db), 0, Decimal(0))
            item.state = "released"

    @staticmethod
    def _record_provider_id(item: Reservation, provider_request_id: str | None) -> None:
        if provider_request_id is None:
            return
        if not re.fullmatch(r"[A-Za-z0-9._-]{1,160}", provider_request_id):
            raise CreditError("invalid_provider_request_id")
        if item.provider_request_id not in {None, provider_request_id}:
            raise CreditError("conflicting_provider_request_id")
        item.provider_request_id = provider_request_id

    async def mark_unknown(
        self, user_id: UUID, request_id: UUID, provider_request_id: str | None = None
    ) -> None:
        async with self.sessions.begin() as db:
            _, item = await self._owned(db, user_id, request_id)
            if item.state not in {"started", "pending"}:
                raise CreditError("reservation_not_started")
            self._record_provider_id(item, provider_request_id)
            item.state = "pending"

    async def settle(
        self,
        user_id: UUID,
        request_id: UUID,
        verified: dict[UsageUnit, int] | None,
        *,
        final: bool = True,
        provider_request_id: str | None = None,
        actor: Principal | None = None,
        reason: str | None = None,
        audit_request_id: UUID | None = None,
    ) -> int | None:
        """Return the charge, or None when upstream totals require reconciliation."""
        verified = verified or {}
        if actor is not None:
            require_operator(actor)
            reason = (reason or "").strip()
            if not reason or len(reason) > 500:
                raise CreditError("reconciliation_reason_required")
        elif reason is not None:
            raise CreditError("reconciliation_actor_required")
        async with self.sessions.begin() as db:
            if actor is not None and audit_request_id is not None:
                actor = await lock_active_principal(db, actor.identity, read=True)
                require_operator(actor)
                target_role = await db.scalar(select(User.role).where(User.id == user_id))
                if actor.user.id == user_id or (
                    actor.user.role == Role.ADMIN and target_role != Role.USER
                ):
                    raise PermissionError("Reconciliation forbidden.")
            wallet, item = await self._owned(db, user_id, request_id)
            if item.state == "settled":
                if item.usage != verified:
                    raise CreditError("conflicting_settlement")
                if item.charged is None:
                    raise RuntimeError("Settlement charge unavailable.")
                return item.charged
            if item.state not in {"started", "pending"}:
                raise CreditError("reservation_not_started")
            if actor is not None and item.state != "pending":
                raise CreditError("reconciliation_not_pending")
            if final and actor is None and (item.unclassified_input or item.unclassified_output):
                raise CreditError("reconciliation_actor_required")
            self._record_provider_id(item, provider_request_id)
            price = await db.get(PricingVersion, item.price_id)
            if price is None:
                raise RuntimeError("Pinned pricing row unavailable.")
            previous = {UsageUnit(unit): count for unit, count in (item.usage or {}).items()}
            if any(unit in verified and verified[unit] < count for unit, count in previous.items()):
                raise CreditError("conflicting_settlement")
            amount, cost = price_usage(price, verified)
            if not final or item.maximum_units.keys() - verified.keys():
                if actor is not None:
                    raise CreditError("incomplete_usage")
                item.usage = {unit.value: count for unit, count in (previous | verified).items()}
                item.state = "pending"
                return None
            if previous.keys() - verified.keys():
                raise CreditError("incomplete_usage")
            now = await clock(db)
            paid = item.charged or 0
            additional = min(amount - paid, item.credits)
            charged = paid + additional
            item.overrun = Decimal(amount - charged)
            with localcontext() as context:
                context.prec = 50
                cost_delta = cost - (item.actual_cost or Decimal(0))
            await self._release(db, wallet, item, now, additional, cost_delta)
            if additional or actor is not None:
                record(
                    db,
                    wallet,
                    now,
                    -additional,
                    "usage",
                    actor_id=actor.user.id if actor else None,
                    reason=reason,
                    request_id=item.id,
                )
            item.state = "settled"
            item.usage = {unit.value: count for unit, count in verified.items()}
            item.charged = charged
            item.actual_cost = cost
            if actor is not None and audit_request_id is not None and reason is not None:
                audit(
                    db,
                    actor.user.id,
                    audit_request_id,
                    "credit.reconcile",
                    str(user_id),
                    reason,
                    {
                        "reservation_id": str(item.id),
                        "additional_microcredits": str(additional),
                        "charged_microcredits": str(charged),
                        "usage": item.usage,
                    },
                )
            return charged

    async def _release(
        self,
        db: AsyncSession,
        wallet: Wallet,
        item: Reservation,
        now: datetime,
        charged: int,
        actual_cost: Decimal | None,
    ) -> None:
        left = charged
        # Stored JSON preserves the original expiry-first allocation order.
        for grant_id, held in item.allocations.items():
            consumed = min(left, held)
            unused = held - consumed
            left -= consumed
            grant = await db.get(Grant, UUID(grant_id))
            if grant is None:
                raise RuntimeError("Allocated grant row unavailable.")
            if grant.expires_at is None or grant.expires_at > now:
                grant.remaining += unused
                wallet.available += unused
            elif unused:
                record(db, wallet, now, -unused, "expiry")
        if left:
            raise RuntimeError("Credit hold allocation is inconsistent.")
        wallet.reserved -= item.credits
        if actual_cost is not None:
            for budget in await lock_budgets(db, await self._runtime_credits(db), item.provider_id):
                with localcontext() as context:
                    context.prec = 50
                    budget.reserved -= item.provider_cost
                    budget.spent += actual_cost
            item.provider_cost = Decimal(0)
        item.credits = 0
        item.allocations = {}
        await db.execute(delete(LiveLease).where(LiveLease.reservation_id == item.id))

    async def recover(self, limit: int = 100) -> int:
        """Release expired holds in bounded transactions. Keep uncertain work reconcilable."""
        async with self.sessions.begin() as db:
            now = await clock(db)
            rows = (
                await db.execute(
                    select(Reservation.user_id, Reservation.id)
                    .where(
                        ((Reservation.state == "held") & (Reservation.deadline <= now))
                        | (
                            Reservation.state.in_(("started", "pending"))
                            & (Reservation.recover_at <= now)
                        )
                    )
                    .order_by(Reservation.recover_at, Reservation.id)
                    .limit(limit)
                )
            ).all()
            await prune_windows(db, now)
        recovered = 0
        for user_id, request_id in rows:
            async with self.sessions.begin() as db:
                wallet, item = await self._owned(db, user_id, request_id)
                now = await clock(db)
                if item.state == "held" and item.deadline <= now:
                    await self._release(db, wallet, item, now, 0, Decimal(0))
                    item.state = "released"
                elif (
                    item.state in {"started", "pending"}
                    and item.recover_at is not None
                    and item.recover_at <= now
                ):
                    if item.capability == Capability.LIVE:
                        await self._consume_live_checkpoint(db, wallet, item, now)
                    await self._release(db, wallet, item, now, 0, None)
                    item.state = "pending"
                    item.recover_at = None
                else:
                    continue
                recovered += 1
        return recovered
