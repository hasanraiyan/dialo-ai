"""Drop deprecated inference, catalogue, credits, and observability tables."""

from alembic import op

revision = "0013_drop_deprecated_modules"
down_revision = "0012_default_five_dollar_starter"
branch_labels = None
depends_on = None


def upgrade() -> None:
    # Observability (history & tracing)
    op.execute("DROP TABLE IF EXISTS trace_content_access_audits CASCADE")
    op.execute("DROP TABLE IF EXISTS trace_content CASCADE")
    op.execute("DROP TABLE IF EXISTS trace_spans CASCADE")
    op.execute("DROP TABLE IF EXISTS conversation_messages CASCADE")
    op.execute("DROP TABLE IF EXISTS conversations CASCADE")
    op.execute("DROP TABLE IF EXISTS trace_preferences CASCADE")
    op.execute("DROP TABLE IF EXISTS conversation_preferences CASCADE")

    # Encrypted provider secrets & dynamic providers
    op.execute("DROP SCHEMA IF EXISTS dialo_private CASCADE")
    op.execute("DROP TABLE IF EXISTS provider_credentials CASCADE")

    # Credits & distributed limits
    op.execute("DROP TABLE IF EXISTS credit_grants CASCADE")
    op.execute("DROP TABLE IF EXISTS live_sessions CASCADE")
    op.execute("DROP TABLE IF EXISTS credit_starter_policies CASCADE")
    op.execute("DROP TABLE IF EXISTS credit_transactions CASCADE")
    op.execute("DROP TABLE IF EXISTS credit_reservations CASCADE")
    op.execute("DROP TABLE IF EXISTS wallets CASCADE")
    op.execute("DROP TABLE IF EXISTS spending_budgets CASCADE")
    op.execute("DROP TABLE IF EXISTS rate_limits CASCADE")

    # Catalogue
    op.execute("DROP TABLE IF EXISTS model_pricing CASCADE")
    op.execute("DROP TABLE IF EXISTS models CASCADE")
    op.execute("DROP TABLE IF EXISTS providers CASCADE")

    # Remove starter credit columns & constraint from runtime_config
    op.execute("ALTER TABLE runtime_config DROP CONSTRAINT IF EXISTS ck_runtime_starter_policy")
    op.execute("ALTER TABLE runtime_config DROP COLUMN IF EXISTS starter_microcredits")
    op.execute("ALTER TABLE runtime_config DROP COLUMN IF EXISTS starter_expiry_days")


def downgrade() -> None:
    raise NotImplementedError("Dropping deprecated modules is irreversible.")
