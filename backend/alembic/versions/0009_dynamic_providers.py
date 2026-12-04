"""Manage provider endpoints and versioned credentials at runtime."""

import sqlalchemy as sa
from alembic import op

revision = "0009_dynamic_providers"
down_revision = "0008_admin_control_plane"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("providers", sa.Column("base_url", sa.String(512)))
    op.add_column("providers", sa.Column("live_url", sa.String(512)))
    op.add_column(
        "providers",
        sa.Column("endpoint_revision", sa.Integer(), server_default=sa.text("0"), nullable=False),
    )
    op.alter_column("providers", "endpoint_revision", server_default=None)
    op.execute("UPDATE providers SET enabled = false")
    op.drop_column("providers", "secret_ref")
    op.add_column(
        "models", sa.Column("published", sa.Boolean(), server_default=sa.true(), nullable=False)
    )
    op.alter_column("models", "published", server_default=None)
    op.execute("""
        UPDATE models
        SET capabilities = (capabilities::jsonb || '["chat_streaming"]'::jsonb)::json
        WHERE capabilities::jsonb ? 'chat'
    """)
    op.create_table(
        "provider_credentials",
        sa.Column("id", sa.Uuid(), primary_key=True),
        sa.Column("provider_id", sa.String(80), sa.ForeignKey("providers.id"), nullable=False),
        sa.Column("endpoint_revision", sa.Integer(), nullable=False),
        sa.Column("label", sa.String(100), nullable=False),
        sa.Column("secret_ref", sa.String(300), unique=True),
        sa.Column("retired_refs", sa.JSON(), nullable=False),
        sa.Column("priority", sa.Integer(), nullable=False),
        sa.Column("requests_per_minute", sa.Integer()),
        sa.Column("enabled", sa.Boolean(), nullable=False),
        sa.Column("revoked_at", sa.DateTime(timezone=True)),
        sa.Column("cooldown_until", sa.DateTime(timezone=True)),
        sa.CheckConstraint("requests_per_minute > 0", name="ck_credential_rate"),
        sa.CheckConstraint("priority BETWEEN 0 AND 1000", name="ck_credential_priority"),
        sa.CheckConstraint(
            "NOT enabled OR (revoked_at IS NULL AND secret_ref IS NOT NULL)",
            name="ck_credential_eligible",
        ),
    )
    op.create_index(
        "ix_provider_credential_selection",
        "provider_credentials",
        ["provider_id", "enabled", "priority", "id"],
    )


def downgrade() -> None:
    op.drop_table("provider_credentials")
    op.execute("UPDATE providers SET enabled = false")
    op.add_column(
        "providers",
        sa.Column("secret_ref", sa.String(300), server_default="unconfigured", nullable=False),
    )
    op.alter_column("providers", "secret_ref", server_default=None)
    op.execute("UPDATE models SET enabled = false WHERE NOT published")
    op.execute("""
        UPDATE models SET capabilities = (capabilities::jsonb - 'chat_streaming')::json
    """)
    op.drop_column("providers", "endpoint_revision")
    op.drop_column("providers", "live_url")
    op.drop_column("providers", "base_url")
    op.drop_column("models", "published")
