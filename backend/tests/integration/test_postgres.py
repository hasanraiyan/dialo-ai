from datetime import UTC, datetime
from decimal import Decimal

import pytest
from httpx import ASGITransport, AsyncClient
from pydantic import SecretStr
from sqlalchemy import delete, text
from sqlalchemy.exc import DBAPIError

from app.auth.models import User
from app.catalogue.models import Provider, ProviderCredential, ProviderSecret
from app.catalogue.secrets import CredentialUnavailable, PostgresSecrets
from app.control.policy import current_policy
from app.core.config import Settings
from app.core.identifiers import new_uuid7
from app.credits.models import Budget, CreditTransaction, StarterPolicy, Wallet
from app.db.session import Database
from app.main import create_app
from tests.postgres_fixtures import alembic, isolated_url

pytestmark = pytest.mark.postgres


@pytest.mark.asyncio
async def test_baseline_migration_is_repeatable_and_reversible(
    integration_settings: Settings,
) -> None:
    database = Database(integration_settings)
    try:
        async with database.sessions() as session:
            identity = await session.execute(text("SELECT current_database(), current_user"))
            assert tuple(identity.one()) == ("dialo_test", "dialo_test")

        alembic(integration_settings, "upgrade", "head")
        alembic(integration_settings, "downgrade", "base")
        async with database.sessions() as session:
            result = await session.execute(text("SELECT version_num FROM alembic_version"))
            assert result.scalars().all() == []

        alembic(integration_settings, "upgrade", "0001_baseline")
        async with database.sessions() as session:
            result = await session.execute(text("SELECT version_num FROM alembic_version"))
            assert result.scalars().all() == ["0001_baseline"]
        alembic(integration_settings, "upgrade", "head")
        alembic(integration_settings, "upgrade", "head")
        async with database.sessions() as session:
            assert (
                await session.scalar(text("SELECT version_num FROM alembic_version"))
                == "0011_persist_billing_policy"
            )
            assert await session.scalar(text("SELECT to_regclass('users')::text")) == "users"
            policy = await current_policy(session)
            assert policy.version == 0 and policy.starter.amount_microcredits == 0
            assert policy.settings.global_cap_usd == 0 and policy.settings.provider_caps_usd == {}
        alembic(integration_settings, "check")
    finally:
        await database.close()


@pytest.mark.asyncio
async def test_billing_policy_migration_preserves_prior_configuration_and_ledger(
    integration_settings: Settings,
) -> None:
    prior = "0010_encrypted_provider_secrets"
    alembic(integration_settings, "downgrade", prior)
    database = Database(integration_settings)
    owner = new_uuid7()
    entry = new_uuid7()
    now = datetime.now(UTC)
    try:
        async with database.sessions.begin() as db:
            await db.execute(
                text("""
                UPDATE runtime_config SET version = 9,
                        settings = jsonb_build_object('global_cap_usd', '0.13',
                                                      'user_requests_per_minute', 17),
                        flags = jsonb_build_object('live', false) WHERE id=1
            """)
            )
            db.add(
                User(
                    id=owner,
                    role="super_admin",
                    status="active",
                    created_at=now,
                    google_issuer="https://accounts.google.com",
                    google_subject_digest=owner.bytes * 2,
                )
            )
            await db.flush()
            db.add(Wallet(user_id=owner, available=321, reserved=0))
            await db.flush()
            db.add(
                CreditTransaction(
                    id=entry, user_id=owner, kind="starter", amount=321, created_at=now
                )
            )
            db.add(
                StarterPolicy(
                    actor_id=owner,
                    amount=987,
                    expiry_days=3,
                    reason="Legacy policy",
                    created_at=now,
                )
            )
            db.add(
                Budget(
                    scope=f"provider:{owner}",
                    cap=Decimal("2"),
                    spent=Decimal("0.2"),
                    reserved=Decimal("0.1"),
                )
            )

        alembic(integration_settings, "upgrade", "head")
        async with database.sessions() as db:
            policy = await current_policy(db)
            assert policy.version == 9 and not policy.flags.live
            assert policy.starter.amount_microcredits == 987 and policy.starter.expiry_days == 3
            assert policy.settings.global_cap_usd == Decimal("0.13")
            assert policy.settings.user_requests_per_minute == 17
            assert policy.settings.provider_caps_usd == {}
            assert policy.settings.model_requests_per_minute == 600
        alembic(integration_settings, "downgrade", prior)
        async with database.sessions() as db:
            wallet = await db.get(Wallet, owner)
            ledger = await db.get(CreditTransaction, entry)
            budget = await db.get(Budget, f"provider:{owner}")
            assert wallet and wallet.available == 321
            assert ledger and ledger.amount == 321
            assert budget and budget.spent == Decimal("0.2") and budget.reserved == Decimal("0.1")
            assert await db.scalar(text("SELECT version FROM runtime_config WHERE id=1")) == 9
    finally:
        await database.close()
        alembic(integration_settings, "upgrade", "head")


@pytest.mark.asyncio
async def test_readiness_uses_the_real_database(integration_settings: Settings) -> None:
    app = create_app(integration_settings)
    async with (
        app.router.lifespan_context(app),
        AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client,
    ):
        assert (await client.get("/healthz")).json() == {"status": "ok"}
        assert (await client.get("/readyz")).json() == {"status": "ready"}


@pytest.mark.asyncio
async def test_postgres_uuid_round_trip_and_statement_timeout(
    integration_settings: Settings,
) -> None:
    value = new_uuid7()
    database = Database(integration_settings)
    try:
        async with database.sessions() as session:
            result = await session.scalar(text("SELECT CAST(:value AS uuid)"), {"value": value})
            assert result == value
            assert await session.scalar(text("SHOW lock_timeout")) == "500ms"
            assert await session.scalar(text("SHOW statement_timeout")) == "1s"
            with pytest.raises((TimeoutError, DBAPIError)):
                await session.execute(text("SELECT pg_sleep(5)"))

        async with database.sessions() as session:
            assert await session.scalar(text("SELECT 1")) == 1
    finally:
        await database.close()


@pytest.mark.parametrize(
    "url",
    [
        "postgresql://dialo_test@db.example:5432/dialo_test",
        "postgresql://dialo_dev@127.0.0.1:5432/dialo_test",
        "postgresql://dialo_test@127.0.0.1:5432/postgres",
        "postgresql://dialo_test@127.0.0.1/dialo_test",
    ],
)
def test_test_database_guard_rejects_nonisolated_targets(url: str) -> None:
    with pytest.raises(ValueError, match="Integration tests require"):
        isolated_url(url)


@pytest.mark.asyncio
async def test_dynamic_provider_upgrade_preserves_old_catalogue(
    integration_settings: Settings,
) -> None:
    alembic(integration_settings, "downgrade", "0008_admin_control_plane")
    database = Database(integration_settings)
    price = new_uuid7()
    try:
        async with database.sessions.begin() as session:
            await session.execute(
                text("""
                INSERT INTO providers (id, adapter, display_name, secret_ref, enabled)
                VALUES ('legacy-migration', 'openai', 'Legacy', 'obsolete-reference', true)
            """)
            )
            await session.execute(
                text("""
                INSERT INTO models
                    (id, provider_id, upstream_id, display_name, capabilities, limits, enabled)
                VALUES ('legacy-model', 'legacy-migration', 'legacy-model', 'Legacy model',
                    '["chat"]'::json,
                    '{"max_input_tokens": 1024, "max_output_tokens": 64}'::json, true)
            """)
            )
            await session.execute(
                text("""
                    INSERT INTO model_pricing (id, model_id, version, rates)
                    VALUES (:price, 'legacy-model', 1, '{}'::json)
                """),
                {"price": price},
            )

        alembic(integration_settings, "upgrade", "head")
        async with database.sessions() as session:
            provider = await session.execute(
                text("""
                SELECT id, enabled, base_url FROM providers WHERE id = 'legacy-migration'
            """)
            )
            assert tuple(provider.one()) == ("legacy-migration", False, None)
            model = await session.execute(
                text("""
                SELECT provider_id, published, capabilities::jsonb ? 'chat_streaming'
                FROM models WHERE id = 'legacy-model'
            """)
            )
            assert tuple(model.one()) == ("legacy-migration", True, True)
            assert (
                await session.scalar(
                    text("SELECT id FROM model_pricing WHERE model_id = 'legacy-model'")
                )
                == price
            )
            assert await session.scalar(text("SELECT count(*) FROM provider_credentials")) == 0

        alembic(integration_settings, "downgrade", "0008_admin_control_plane")
        async with database.sessions() as session:
            result = await session.execute(
                text("""
                SELECT enabled, secret_ref FROM providers WHERE id = 'legacy-migration'
            """)
            )
            assert tuple(result.one()) == (False, "unconfigured")
            assert (
                await session.scalar(
                    text("SELECT id FROM model_pricing WHERE model_id = 'legacy-model'")
                )
                == price
            )
    finally:
        await database.close()
        alembic(integration_settings, "upgrade", "head")


@pytest.mark.asyncio
async def test_encrypted_credentials_persist_across_instances_and_rekey_atomically(
    integration_settings: Settings,
) -> None:
    alembic(integration_settings, "upgrade", "head")
    provider_id = "encrypted-" + new_uuid7().hex[:20]
    credential_id = new_uuid7()
    plaintext = "fixture-only-postgres-provider-key"
    first_value = SecretStr(plaintext)
    second_value = SecretStr("fixture-only-rotated-provider-key")
    key_one = bytes(range(32))
    key_two = bytes(reversed(range(32)))
    first_store = PostgresSecrets(1, {1: key_one})
    database = Database(integration_settings)
    other_database = Database(integration_settings)
    try:
        async with database.sessions.begin() as db:
            provider = Provider(
                id=provider_id,
                adapter="openai-compatible",
                display_name="Isolated encrypted test",
                base_url="https://provider.example.test/v1",
                live_url=None,
                endpoint_revision=0,
                enabled=False,
            )
            credential = ProviderCredential(
                id=credential_id,
                provider_id=provider_id,
                endpoint_revision=0,
                label="test credential",
                secret_ref=None,
                retired_refs=[],
                priority=1,
                requests_per_minute=None,
                enabled=False,
                revoked_at=None,
                cooldown_until=None,
            )
            db.add_all((provider, credential))
            await db.flush()
            reference = await first_store.create(db, credential_id, first_value)
            credential.secret_ref = reference
            credential.enabled = True

        async with other_database.sessions() as db:
            second_instance = PostgresSecrets(1, {1: key_one})
            assert await second_instance.access(db, reference, credential_id) == first_value
            encrypted = await db.get(ProviderSecret, reference)
            assert encrypted is not None
            assert plaintext.encode() not in encrypted.nonce + encrypted.ciphertext

        async with database.sessions.begin() as db:
            credential = await db.get(ProviderCredential, credential_id, with_for_update=True)
            assert credential is not None and credential.secret_ref == reference
            rotated = await first_store.rotate(db, reference, credential_id, second_value)
            credential.secret_ref = rotated
            await first_store.destroy(db, reference, credential_id)

        async with other_database.sessions() as db:
            assert (
                await PostgresSecrets(1, {1: key_one}).access(db, rotated, credential_id)
                == second_value
            )
            with pytest.raises(CredentialUnavailable):
                await PostgresSecrets(1, {1: key_one}).access(db, reference, credential_id)

        failed_reference = ""
        with pytest.raises(RuntimeError, match="test rollback"):
            async with database.sessions.begin() as db:
                credential = await db.get(ProviderCredential, credential_id, with_for_update=True)
                assert credential is not None
                failed_reference = await first_store.rotate(
                    db, rotated, credential_id, SecretStr("fixture-only-rollback-key")
                )
                credential.secret_ref = failed_reference
                await first_store.destroy(db, rotated, credential_id)
                raise RuntimeError("test rollback")

        async with other_database.sessions() as db:
            assert (
                await PostgresSecrets(1, {1: key_one}).access(db, rotated, credential_id)
                == second_value
            )
            with pytest.raises(CredentialUnavailable):
                await PostgresSecrets(1, {1: key_one}).access(db, failed_reference, credential_id)

        rotation_store = PostgresSecrets(2, {1: key_one, 2: key_two})
        async with database.sessions.begin() as db:
            assert await rotation_store.reencrypt_all(db) == 1
        async with other_database.sessions() as db:
            assert await rotation_store.access(db, rotated, credential_id) == second_value
            with pytest.raises(CredentialUnavailable):
                await first_store.access(db, rotated, credential_id)
        async with database.sessions.begin() as db:
            assert await rotation_store.reencrypt_all(db) == 0
    finally:
        async with database.sessions.begin() as db:
            await first_store.remove(db, credential_id)
            await db.execute(
                delete(ProviderCredential).where(ProviderCredential.id == credential_id)
            )
            await db.execute(delete(Provider).where(Provider.id == provider_id))
        await other_database.close()
        await database.close()


@pytest.mark.asyncio
async def test_legacy_references_are_archived_disabled_and_downgrade_is_guarded(
    integration_settings: Settings,
) -> None:
    alembic(integration_settings, "upgrade", "head")
    database = Database(integration_settings)
    provider_id = "legacy-secret-" + new_uuid7().hex[:18]
    credential_id = new_uuid7()
    model_id = provider_id + "-model"
    pricing_id = new_uuid7()
    current_reference = f"projects/123456/secrets/dialo-provider-{credential_id.hex}/versions/1"
    retired_reference = f"projects/123456/secrets/dialo-provider-{credential_id.hex}/versions/2"
    key = bytes(range(32))
    store = PostgresSecrets(1, {1: key})
    try:
        alembic(integration_settings, "downgrade", "0009_dynamic_providers")
        async with database.sessions.begin() as db:
            await db.execute(
                text("""
                    INSERT INTO providers
                        (id, adapter, display_name, base_url, live_url, endpoint_revision, enabled)
                    VALUES (:provider_id, 'openai-compatible', 'Legacy provider',
                        'https://provider.example.test/v1', NULL, 0, true)
                """),
                {"provider_id": provider_id},
            )
            await db.execute(
                text("""
                    INSERT INTO models
                        (id, provider_id, upstream_id, display_name, capabilities, limits,
                         enabled, published)
                    VALUES (:model_id, :provider_id, 'legacy-upstream', 'Legacy model',
                        '["chat"]'::json,
                        '{"max_input_tokens": 1024, "max_output_tokens": 64}'::json, true, true)
                """),
                {"model_id": model_id, "provider_id": provider_id},
            )
            await db.execute(
                text("""
                    INSERT INTO model_pricing (id, model_id, version, rates)
                    VALUES (:pricing_id, :model_id, 1, '{}'::json)
                """),
                {"pricing_id": pricing_id, "model_id": model_id},
            )
            db.add(
                ProviderCredential(
                    id=credential_id,
                    provider_id=provider_id,
                    endpoint_revision=0,
                    label="Legacy key",
                    secret_ref=current_reference,
                    retired_refs=[retired_reference],
                    priority=1,
                    requests_per_minute=None,
                    enabled=True,
                    revoked_at=None,
                    cooldown_until=None,
                )
            )
        alembic(integration_settings, "upgrade", "head")
        async with database.sessions() as db:
            credential = await db.get(ProviderCredential, credential_id)
            assert credential is not None
            assert (credential.enabled, credential.secret_ref, credential.retired_refs) == (
                False,
                None,
                [],
            )
            archived = (
                await db.execute(
                    text("""
                        SELECT was_current, reference
                        FROM dialo_private.legacy_provider_secret_references
                        WHERE credential_id = :credential_id ORDER BY position
                    """),
                    {"credential_id": credential_id},
                )
            ).all()
            assert archived == [(True, current_reference), (False, retired_reference)]
            assert (
                await db.scalar(
                    text("SELECT id FROM model_pricing WHERE id=:id"), {"id": pricing_id}
                )
                == pricing_id
            )
            assert (
                await db.scalar(text("SELECT id FROM models WHERE id=:id"), {"id": model_id})
                == model_id
            )

        async with database.sessions.begin() as db:
            await store.create(db, credential_id, SecretStr("fixture-only-migration-key"))
        with pytest.raises(AssertionError):
            alembic(integration_settings, "downgrade", "0009_dynamic_providers")
        async with database.sessions() as db:
            assert (
                await db.scalar(text("SELECT version_num FROM alembic_version"))
                == "0011_persist_billing_policy"
            )
            assert await db.scalar(text("SELECT count(*) FROM dialo_private.provider_secrets")) == 1
        async with database.sessions.begin() as db:
            await store.remove(db, credential_id)
        alembic(integration_settings, "downgrade", "0009_dynamic_providers")
        async with database.sessions() as db:
            credential = await db.get(ProviderCredential, credential_id)
            assert credential is not None
            assert credential.enabled is False
            assert credential.secret_ref == current_reference
            assert credential.retired_refs == [retired_reference]
        alembic(integration_settings, "upgrade", "head")
    finally:
        async with database.sessions.begin() as db:
            await store.remove(db, credential_id)
            await db.execute(
                delete(ProviderCredential).where(ProviderCredential.id == credential_id)
            )
        await database.close()
        alembic(integration_settings, "upgrade", "head")
