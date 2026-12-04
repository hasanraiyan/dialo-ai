import asyncio
from collections.abc import AsyncIterator
from datetime import datetime, timedelta
from decimal import Decimal
from uuid import UUID

import httpx
import pytest
import pytest_asyncio
from sqlalchemy import delete, select, update
from sqlalchemy.exc import DBAPIError
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.models import DeviceSession, User
from app.auth.service import Principal
from app.catalogue.models import Provider
from app.catalogue.schemas import (
    Capability,
    ModelConfig,
    Price,
    PricingInput,
    RequestLimits,
    UsageUnit,
)
from app.catalogue.secrets import MemorySecrets
from app.catalogue.service import Catalogue, CatalogueAdmin
from app.control.models import RuntimeConfig
from app.control.policy import PolicyUnavailable
from app.core.config import Settings
from app.core.identifiers import new_uuid7
from app.credits import service as credit_service
from app.credits.config import CreditSettings
from app.credits.models import Budget, CreditTransaction, Grant, Reservation, Wallet
from app.credits.service import Credits
from app.credits.wallet import CreditAccountHooks, CreditError, adjust, clock, configure_starter
from app.db.session import Database
from tests.integration.test_catalogue import MockAdapter
from tests.live_fixtures import seed_provider
from tests.postgres_fixtures import alembic, seed_billing_policy

pytestmark = [pytest.mark.postgres, pytest.mark.asyncio]
INPUT = UsageUnit.INPUT_TOKEN
OUTPUT = UsageUnit.OUTPUT_TOKEN
AUDIO = UsageUnit.AUDIO_INPUT_SECOND


class LiveMock(MockAdapter):
    capabilities = frozenset({Capability.CHAT, Capability.LIVE})


def rates(credit: str) -> PricingInput:
    rate = Price.from_provider_cost(Decimal("0.001"), Decimal("1.25"), Decimal(credit) * 800)
    return PricingInput(
        rates=dict.fromkeys(
            {INPUT, OUTPUT, AUDIO, UsageUnit.AUDIO_INPUT_TOKEN, UsageUnit.AUDIO_OUTPUT_TOKEN}, rate
        )
    )


@pytest_asyncio.fixture
async def ledger(
    integration_settings: Settings,
) -> AsyncIterator[tuple[Credits, Credits, Principal, UUID, UUID]]:
    alembic(integration_settings, "downgrade", "base")
    alembic(integration_settings, "upgrade", "head")
    # Exercise wallet and policy contention without the timeout test's subsecond deadline.
    financial_settings = integration_settings.model_copy(
        update={"db_connect_timeout": 5, "db_command_timeout": 5, "db_lock_timeout": 4}
    )
    database = Database(financial_settings)
    replica = Database(financial_settings)
    http = httpx.AsyncClient(transport=httpx.MockTransport(lambda request: httpx.Response(500)))
    catalogue = Catalogue(http, MemorySecrets(), {"mock": LiveMock})
    config = CreditSettings()
    admin = CatalogueAdmin(catalogue)
    first = Credits(database.sessions, catalogue, config)
    second = Credits(replica.sessions, catalogue, config)
    people = [
        User(
            id=new_uuid7(),
            role=role,
            status="active",
            google_issuer="https://accounts.google.com",
            google_subject_digest=index.to_bytes(32),
        )
        for index, role in enumerate(("super_admin", "user", "user"))
    ]
    actor = Principal(people[0], DeviceSession())
    try:
        async with database.sessions.begin() as db:
            await seed_billing_policy(
                db, starter=10_000_000, provider_caps_usd={"beta": "0.10"}, global_cap_usd="1"
            )
            now = await clock(db)
            for user in people:
                user.created_at = now
                db.add(user)
            await db.flush()
            for user in people[1:]:
                await CreditAccountHooks().initialize(db, user.id)
            await seed_provider(
                db,
                catalogue,
                actor,
                "beta",
                "mock",
                "mock-key",
                "https://beta.example.test/v1",
            )
            # The isolated ledger adapter covers both metering modalities.
            provider = await db.get(Provider, "beta")
            assert provider is not None
            provider.live_url = "wss://beta.example.test/ws"
            model = ModelConfig(
                upstream_id="upstream-model",
                display_name="Beta",
                capabilities=frozenset({Capability.CHAT, Capability.LIVE}),
                limits=RequestLimits(max_input_tokens=10000, max_output_tokens=100),
            )
            await admin.configure_model(db, actor, "beta-model", "beta", model)
            await admin.publish_pricing(db, actor, "beta-model", rates("1"))
            await admin.configure_model(
                db,
                actor,
                "beta-model",
                "beta",
                model.model_copy(update={"enabled": True, "published": True}),
            )
        yield first, second, actor, people[1].id, people[2].id
    finally:
        await http.aclose()
        await replica.close()
        await database.close()


async def hold(
    service: Credits,
    user: UUID,
    maximum: dict[UsageUnit, int],
    capability: Capability = Capability.CHAT,
) -> Reservation:
    return await service.reserve(
        user_id=user,
        request_id=new_uuid7(),
        model_id="beta-model",
        capability=capability,
        maximum=maximum,
        duration_seconds=30,
    )


async def test_concurrent_reservations_and_idempotent_pinned_settlement(
    ledger: tuple[Credits, Credits, Principal, UUID, UUID],
) -> None:
    first, second, actor, user, _ = ledger
    results = await asyncio.gather(
        hold(first, user, {INPUT: 2, OUTPUT: 5}),
        hold(second, user, {INPUT: 2, OUTPUT: 5}),
        return_exceptions=True,
    )
    item = next(result for result in results if isinstance(result, Reservation))
    errors = [result for result in results if isinstance(result, Exception)]
    assert len(errors) == 1 and str(errors[0]) == "insufficient_credits"

    await first.start(user, item.id)
    with pytest.raises(CreditError, match="reservation_not_startable"):
        await second.start(user, item.id)
    async with first.sessions.begin() as db:
        v2 = await CatalogueAdmin(first.catalogue).publish_pricing(
            db, actor, "beta-model", rates("9")
        )
        assert v2.id != item.price_id
        with pytest.raises(CreditError, match="insufficient_credits"):
            await adjust(db, actor, user, -4_000_000, "Reserved credits are protected.")

    restarted = Credits(second.sessions, second.catalogue, second.config)
    settled = await asyncio.gather(
        first.settle(user, item.id, {INPUT: 2, OUTPUT: 1}),
        restarted.settle(user, item.id, {INPUT: 2, OUTPUT: 1}),
    )
    assert tuple(settled) == (3_000_000, 3_000_000)
    with pytest.raises(CreditError, match="conflicting_settlement"):
        await second.settle(user, item.id, {INPUT: 2, OUTPUT: 0})
    async with first.sessions() as db:
        wallet = await db.get(Wallet, user)
        assert wallet and (wallet.available, wallet.reserved) == (7_000_000, 0)
        debit = await db.scalar(
            select(CreditTransaction).where(CreditTransaction.request_id == item.id)
        )
        assert debit and debit.amount == -3_000_000
        with pytest.raises(DBAPIError, match="immutable"):
            await db.execute(delete(CreditTransaction))


async def test_unknown_recovery_expiry_and_late_reconciliation(
    ledger: tuple[Credits, Credits, Principal, UUID, UUID],
) -> None:
    first, second, actor, user, _ = ledger
    async with first.sessions.begin() as db:
        now = await clock(db)
        await adjust(
            db, actor, user, 2_000_000, "Expiring grant", expires_at=now + timedelta(days=1)
        )

    item = await hold(first, user, {INPUT: 1, OUTPUT: 2})
    await first.start(user, item.id)
    assert await first.settle(user, item.id, {INPUT: 1}) is None
    await first.mark_unknown(user, item.id, "upstream-request")
    untouched = await hold(first, user, {INPUT: 1})
    assert await second.recover() == 0
    async with first.sessions.begin() as db:
        past = await clock(db) - timedelta(seconds=1)
        await db.execute(update(Grant).where(Grant.expires_at.is_not(None)).values(expires_at=past))
        await db.execute(
            update(Reservation)
            .where(Reservation.id.in_((item.id, untouched.id)))
            .values(deadline=past, recover_at=past)
        )
    recovered = await asyncio.gather(first.recover(), second.recover())
    assert sum(recovered) == 2
    async with first.sessions() as db:
        wallet = await db.get(Wallet, user)
        budget = await db.get(Budget, "global")
        pending = await db.get(Reservation, item.id)
        released = await db.get(Reservation, untouched.id)
        assert wallet and (wallet.available, wallet.reserved) == (10_000_000, 0)
        assert budget and budget.reserved == Decimal("0.003")
        assert pending and pending.state == "pending" and pending.usage == {INPUT: 1}
        assert pending.provider_request_id == "upstream-request"
        assert released and released.state == "released"
    assert (
        await second.settle(
            user, item.id, {INPUT: 1, OUTPUT: 2}, actor=actor, reason="Verified provider totals"
        )
        == 0
    )
    async with first.sessions() as db:
        budget = await db.get(Budget, "global")
        assert budget and (budget.reserved, budget.spent) == (Decimal(0), Decimal("0.003"))
        audit = await db.scalar(
            select(CreditTransaction).where(CreditTransaction.request_id == item.id)
        )
        assert (
            audit and audit.actor_id == actor.user.id and audit.reason == "Verified provider totals"
        )


async def test_shared_limits_leases_caps_and_overrun(
    ledger: tuple[Credits, Credits, Principal, UUID, UUID], monkeypatch: pytest.MonkeyPatch
) -> None:
    first, second, actor, user, other = ledger
    async with first.sessions() as db:
        instant = await clock(db)

    async def fixed_clock(_db: AsyncSession) -> datetime:
        return instant

    monkeypatch.setattr(credit_service, "clock", fixed_clock)
    async with first.sessions.begin() as db:
        await seed_billing_policy(
            db,
            global_cap_usd="0.005",
            provider_caps_usd={"beta": "0.004"},
            user_requests_per_minute=2,
        )

    live = await hold(first, user, {AUDIO: 1}, Capability.LIVE)
    with pytest.raises(CreditError, match="live_session_active"):
        await hold(second, user, {AUDIO: 1}, Capability.LIVE)
    await second.start(user, live.id)
    await second.extend_live(user, live.id, {AUDIO: 2})
    await first.extend_live(user, live.id, {AUDIO: 2})
    with pytest.raises(CreditError, match="spending_cap"):
        await hold(second, other, {INPUT: 3})
    second_hold = await hold(second, user, {INPUT: 1})
    await second.cancel_before_start(user, second_hold.id)
    with pytest.raises(CreditError, match="rate_limited"):
        await hold(first, user, {INPUT: 1})

    assert await first.settle(user, live.id, {AUDIO: 6}) == 2_000_000
    async with second.sessions.begin() as db:
        await seed_billing_policy(db, provider_caps_usd={"beta": "1"})
    with pytest.raises(CreditError, match="spending_cap"):
        await hold(second, other, {INPUT: 1})
    async with first.sessions.begin() as db:
        with pytest.raises(CreditError, match="invalid_adjustment"):
            await adjust(db, actor, other, -1, " ")
        await adjust(db, actor, other, -10_000_000, "Operator adjustment")
    with pytest.raises(CreditError, match="insufficient_credits"):
        await hold(first, other, {INPUT: 1})
    async with first.sessions() as db:
        settled = await db.get(Reservation, live.id)
        assert settled and settled.overrun == Decimal("4000000")
        assert settled.actual_cost == Decimal("0.006")
        adjustment = await db.scalar(
            select(CreditTransaction).where(CreditTransaction.kind == "admin_deduct")
        )
        assert adjustment and adjustment.user_id == other
        assert adjustment.amount == -10_000_000 and adjustment.actor_id == actor.user.id
        assert adjustment.reason == "Operator adjustment"


async def test_audited_starter_policy_applies_only_to_new_wallets(
    ledger: tuple[Credits, Credits, Principal, UUID, UUID],
) -> None:
    first, second, actor, user, _ = ledger
    contact = new_uuid7()

    async def initialize(service: Credits) -> None:
        async with service.sessions.begin() as db:
            await CreditAccountHooks().initialize(db, contact)

    async with first.sessions.begin() as db:
        row = await db.get(RuntimeConfig, 1, with_for_update=True)
        assert row is not None
        row.starter_microcredits = 1_000_000
        row.starter_expiry_days = 3
        await configure_starter(db, actor, 1_000_000, 3, "Adjusted beta starter")
        db.add(
            User(
                id=contact,
                role="user",
                status="active",
                google_issuer="https://accounts.google.com",
                google_subject_digest=b"1" * 32,
                created_at=await clock(db),
            )
        )
        attempts = [asyncio.create_task(initialize(service)) for service in (first, second)]
        done, _ = await asyncio.wait(attempts, timeout=0.05)
        assert not done
    await asyncio.gather(*attempts)
    async with first.sessions() as db:
        original = await db.get(Wallet, user)
        new = await db.get(Wallet, contact)
        grants = (await db.scalars(select(Grant).where(Grant.user_id == contact))).all()
        assert original and original.available == 10_000_000
        assert new and new.available == 1_000_000
        assert len(grants) == 1 and grants[0].expires_at is not None
        entry = await db.get(CreditTransaction, grants[0].id)
        assert entry is not None and grants[0].expires_at - entry.created_at == timedelta(days=3)


async def test_cross_instance_budget_edits_and_reconciliation(
    ledger: tuple[Credits, Credits, Principal, UUID, UUID],
) -> None:
    first, second, _, user, other = ledger
    async with first.sessions.begin() as db:
        await seed_billing_policy(db, global_cap_usd="0.006", provider_caps_usd={"beta": "0.006"})
    contenders = await asyncio.gather(
        hold(first, user, {INPUT: 4}), hold(second, other, {INPUT: 4}), return_exceptions=True
    )
    authorized = [item for item in contenders if isinstance(item, Reservation)]
    assert len(authorized) == 1
    denied = [item for item in contenders if isinstance(item, CreditError)]
    assert len(denied) == 1 and str(denied[0]) == "spending_cap"
    started = authorized[0]
    await first.start(started.user_id, started.id)

    # A reservation queued behind the editor sees the committed reduction.
    async with first.sessions.begin() as db:
        await seed_billing_policy(db, global_cap_usd="0.001")
        queued = asyncio.create_task(hold(second, other, {INPUT: 1}))
        done, _ = await asyncio.wait({queued}, timeout=0.05)
        assert not done
    with pytest.raises(CreditError, match="spending_cap"):
        await queued
    async with second.sessions.begin() as db:
        row = await db.get(RuntimeConfig, 1, with_for_update=True)
        assert row is not None
        saved = row.settings
        row.settings = {}
    with pytest.raises(PolicyUnavailable):
        await hold(second, user, {INPUT: 1})
    assert await second.settle(started.user_id, started.id, {INPUT: 3}) == 3_000_000
    async with first.sessions.begin() as db:
        row = await db.get(RuntimeConfig, 1, with_for_update=True)
        assert row is not None
        row.settings = saved
        budget = await db.get(Budget, "global")
        assert budget and budget.reserved == 0 and budget.spent == Decimal("0.003")
    with pytest.raises(CreditError, match="spending_cap"):
        await hold(second, other, {INPUT: 1})
    async with second.sessions.begin() as db:
        await seed_billing_policy(db, global_cap_usd="0.004", provider_caps_usd={})
    with pytest.raises(CreditError, match="spending_cap"):
        await hold(first, other, {INPUT: 1})
    async with first.sessions.begin() as db:
        await seed_billing_policy(db, provider_caps_usd={"beta": "0.004"})
    freed = await hold(second, other, {INPUT: 1})
    await second.cancel_before_start(other, freed.id)
