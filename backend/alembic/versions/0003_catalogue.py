"""Add provider catalogue and append-only pricing versions."""

import sqlalchemy as sa
from alembic import op

revision = "0003_catalogue"
down_revision = "0002_identity"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "providers",
        sa.Column("id", sa.String(80), primary_key=True),
        sa.Column("adapter", sa.String(80), nullable=False),
        sa.Column("display_name", sa.String(100), nullable=False),
        sa.Column("secret_ref", sa.String(300), nullable=False),
        sa.Column("enabled", sa.Boolean(), nullable=False),
    )
    op.create_table(
        "models",
        sa.Column("id", sa.String(80), primary_key=True),
        sa.Column("provider_id", sa.String(80), sa.ForeignKey("providers.id"), nullable=False),
        sa.Column("upstream_id", sa.String(160), nullable=False),
        sa.Column("display_name", sa.String(100), nullable=False),
        sa.Column("capabilities", sa.JSON(), nullable=False),
        sa.Column("limits", sa.JSON(), nullable=False),
        sa.Column("enabled", sa.Boolean(), nullable=False),
        sa.UniqueConstraint("provider_id", "upstream_id", name="uq_model_upstream"),
    )
    op.create_table(
        "model_pricing",
        sa.Column("id", sa.Uuid(), primary_key=True),
        sa.Column("model_id", sa.String(80), sa.ForeignKey("models.id"), nullable=False),
        sa.Column("version", sa.Integer(), nullable=False),
        sa.Column(
            "effective_at",
            sa.DateTime(timezone=True),
            server_default=sa.func.clock_timestamp(),
            nullable=False,
        ),
        sa.Column("rates", sa.JSON(), nullable=False),
        sa.UniqueConstraint("model_id", "version", name="uq_model_pricing_version"),
        sa.CheckConstraint("version > 0", name="ck_model_pricing_version"),
    )
    op.execute("""
        CREATE FUNCTION reject_model_pricing_mutation() RETURNS trigger
        LANGUAGE plpgsql AS $$
        BEGIN
            RAISE EXCEPTION 'Model pricing versions are immutable';
        END;
        $$
    """)
    op.execute("""
        CREATE TRIGGER model_pricing_immutable
        BEFORE UPDATE OR DELETE OR TRUNCATE ON model_pricing
        FOR EACH STATEMENT EXECUTE FUNCTION reject_model_pricing_mutation()
    """)


def downgrade() -> None:
    op.drop_table("model_pricing")
    op.execute("DROP FUNCTION reject_model_pricing_mutation()")
    op.drop_table("models")
    op.drop_table("providers")
