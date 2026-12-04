"""Make the singleton runtime row authoritative for billing policy."""

import sqlalchemy as sa
from alembic import op

revision = "0011_persist_billing_policy"
down_revision = "0010_encrypted_provider_secrets"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "runtime_config",
        sa.Column("starter_microcredits", sa.BigInteger(), nullable=False, server_default="0"),
    )
    op.add_column("runtime_config", sa.Column("starter_expiry_days", sa.Integer()))
    op.create_check_constraint(
        "ck_runtime_starter_policy",
        "runtime_config",
        "starter_microcredits BETWEEN 0 AND 9000000000000000000 "
        "AND (starter_expiry_days IS NULL OR starter_expiry_days BETWEEN 1 AND 3650)",
    )
    op.execute("""
        INSERT INTO runtime_config (id, version, settings, flags)
        VALUES (1, 0, '{}'::jsonb, '{}'::jsonb) ON CONFLICT (id) DO NOTHING
    """)
    op.execute("""
        UPDATE runtime_config SET settings = '{
          "user_requests_per_minute": 60,
          "model_requests_per_minute": 600,
          "capability_requests_per_minute": 300,
          "global_cap_usd": "0",
          "provider_caps_usd": {},
          "history_retention_days": 30,
          "trace_retention_days": 30,
          "live_session_seconds": 240
        }'::jsonb || settings WHERE id = 1
    """)
    op.execute("""
        UPDATE runtime_config
        SET starter_microcredits = latest.amount, starter_expiry_days = latest.expiry_days
        FROM (SELECT amount, expiry_days FROM credit_starter_policies ORDER BY id DESC LIMIT 1)
            AS latest
        WHERE runtime_config.id = 1
    """)
    op.alter_column("runtime_config", "starter_microcredits", server_default=None)


def downgrade() -> None:
    op.drop_constraint("ck_runtime_starter_policy", "runtime_config", type_="check")
    op.drop_column("runtime_config", "starter_expiry_days")
    op.drop_column("runtime_config", "starter_microcredits")
