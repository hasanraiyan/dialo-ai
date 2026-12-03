"""credit ledger and distributed limits

Revision ID: 0004_credits
Revises: 0003_catalogue
Create Date: 2026-12-03 21:46:33.515817
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0004_credits"
down_revision: str | Sequence[str] | None = "0003_catalogue"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.create_table(
        "rate_limits",
        sa.Column("scope", sa.String(length=120), nullable=False),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("requests", sa.Integer(), nullable=False),
        sa.PrimaryKeyConstraint("scope", "expires_at"),
    )
    op.create_index("ix_credit_rate_window_expires", "rate_limits", ["expires_at"], unique=False)
    op.create_table(
        "spending_budgets",
        sa.Column("scope", sa.String(length=100), nullable=False),
        sa.Column("cap", sa.Numeric(precision=48, scale=10), nullable=False),
        sa.Column("reserved", sa.Numeric(precision=48, scale=10), nullable=False),
        sa.Column("spent", sa.Numeric(precision=48, scale=10), nullable=False),
        sa.CheckConstraint("cap >= 0 AND reserved >= 0 AND spent >= 0"),
        sa.PrimaryKeyConstraint("scope"),
    )
    op.create_table(
        "wallets",
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("available", sa.BigInteger(), nullable=False),
        sa.Column("reserved", sa.BigInteger(), nullable=False),
        sa.CheckConstraint("available >= 0 AND reserved >= 0"),
        sa.ForeignKeyConstraint(
            ["user_id"],
            ["users.id"],
        ),
        sa.PrimaryKeyConstraint("user_id"),
    )
    op.create_table(
        "credit_reservations",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("model_id", sa.String(length=80), nullable=False),
        sa.Column("provider_id", sa.String(length=80), nullable=False),
        sa.Column("price_id", sa.Uuid(), nullable=False),
        sa.Column("capability", sa.String(length=12), nullable=False),
        sa.Column("credits", sa.BigInteger(), nullable=False),
        sa.Column("provider_cost", sa.Numeric(precision=48, scale=10), nullable=False),
        sa.Column("allocations", sa.JSON(), nullable=False),
        sa.Column("maximum_units", sa.JSON(), nullable=False),
        sa.Column("state", sa.String(length=12), nullable=False),
        sa.Column("deadline", sa.DateTime(timezone=True), nullable=False),
        sa.Column("recover_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("usage", sa.JSON(), nullable=True),
        sa.Column("charged", sa.BigInteger(), nullable=True),
        sa.Column("overrun", sa.Numeric(precision=48, scale=10), nullable=True),
        sa.Column("actual_cost", sa.Numeric(precision=48, scale=10), nullable=True),
        sa.Column("provider_request_id", sa.String(length=160), nullable=True),
        sa.CheckConstraint("state IN ('held', 'started', 'pending', 'settled', 'released')"),
        sa.CheckConstraint("credits >= 0 AND provider_cost >= 0"),
        sa.ForeignKeyConstraint(
            ["model_id"],
            ["models.id"],
        ),
        sa.ForeignKeyConstraint(
            ["price_id"],
            ["model_pricing.id"],
        ),
        sa.ForeignKeyConstraint(
            ["provider_id"],
            ["providers.id"],
        ),
        sa.ForeignKeyConstraint(
            ["user_id"],
            ["wallets.user_id"],
        ),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_index(
        "ix_credit_reservation_recovery",
        "credit_reservations",
        ["state", "recover_at"],
        unique=False,
    )
    op.create_index("ix_credit_usage_owner", "credit_reservations", ["user_id", "id"], unique=False)
    op.create_table(
        "credit_transactions",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("actor_id", sa.Uuid(), nullable=True),
        sa.Column("request_id", sa.Uuid(), nullable=True),
        sa.Column("reason", sa.String(length=500), nullable=True),
        sa.Column("kind", sa.String(length=20), nullable=False),
        sa.Column("amount", sa.BigInteger(), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.ForeignKeyConstraint(
            ["actor_id"],
            ["users.id"],
        ),
        sa.ForeignKeyConstraint(
            ["request_id"],
            ["credit_reservations.id"],
        ),
        sa.ForeignKeyConstraint(
            ["user_id"],
            ["wallets.user_id"],
        ),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_index("ix_credit_history", "credit_transactions", ["user_id", "id"], unique=False)
    op.create_index(
        "uq_credit_starter_per_wallet",
        "credit_transactions",
        ["user_id"],
        unique=True,
        postgresql_where=sa.text("kind = 'starter'"),
    )
    op.create_table(
        "credit_starter_policies",
        sa.Column("id", sa.BigInteger(), primary_key=True),
        sa.Column("actor_id", sa.Uuid(), sa.ForeignKey("users.id"), nullable=False),
        sa.Column("amount", sa.BigInteger(), nullable=False),
        sa.Column("expiry_days", sa.Integer()),
        sa.Column("reason", sa.String(500), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.CheckConstraint("amount >= 0"),
        sa.CheckConstraint("expiry_days BETWEEN 1 AND 3650"),
    )
    op.create_table(
        "live_sessions",
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("reservation_id", sa.Uuid(), nullable=False),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
        sa.ForeignKeyConstraint(
            ["reservation_id"],
            ["credit_reservations.id"],
        ),
        sa.ForeignKeyConstraint(
            ["user_id"],
            ["wallets.user_id"],
        ),
        sa.PrimaryKeyConstraint("user_id"),
    )
    op.create_table(
        "credit_grants",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("remaining", sa.BigInteger(), nullable=False),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=True),
        sa.CheckConstraint("remaining >= 0"),
        sa.ForeignKeyConstraint(
            ["id"],
            ["credit_transactions.id"],
        ),
        sa.ForeignKeyConstraint(
            ["user_id"],
            ["wallets.user_id"],
        ),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_index("ix_credit_grants_owner", "credit_grants", ["user_id"], unique=False)
    op.execute("""
        CREATE FUNCTION reject_credit_transaction_mutation() RETURNS trigger
        LANGUAGE plpgsql AS $$
        BEGIN
            RAISE EXCEPTION 'Credit ledger records are immutable';
        END;
        $$
    """)
    op.execute("""
        CREATE TRIGGER credit_transactions_immutable
        BEFORE UPDATE OR DELETE OR TRUNCATE ON credit_transactions
        FOR EACH STATEMENT EXECUTE FUNCTION reject_credit_transaction_mutation()
    """)
    op.execute("""
        CREATE TRIGGER credit_starter_policies_immutable
        BEFORE UPDATE OR DELETE OR TRUNCATE ON credit_starter_policies
        FOR EACH STATEMENT EXECUTE FUNCTION reject_credit_transaction_mutation()
    """)


def downgrade() -> None:
    op.drop_index("ix_credit_grants_owner", table_name="credit_grants")
    op.drop_table("credit_grants")
    op.drop_table("live_sessions")
    op.drop_index(
        "uq_credit_starter_per_wallet",
        table_name="credit_transactions",
        postgresql_where=sa.text("kind = 'starter'"),
    )
    op.drop_index("ix_credit_history", table_name="credit_transactions")
    op.drop_table("credit_transactions")
    op.drop_table("credit_starter_policies")
    op.execute("DROP FUNCTION reject_credit_transaction_mutation()")
    op.drop_index("ix_credit_usage_owner", table_name="credit_reservations")
    op.drop_index("ix_credit_reservation_recovery", table_name="credit_reservations")
    op.drop_table("credit_reservations")
    op.drop_table("wallets")
    op.drop_table("spending_budgets")
    op.drop_index("ix_credit_rate_window_expires", table_name="rate_limits")
    op.drop_table("rate_limits")
