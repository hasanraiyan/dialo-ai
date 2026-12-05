"""Set default $5 (5,000,000 microcredits) starter grant for new users."""

from alembic import op

revision = "0012_default_five_dollar_starter"
down_revision = "0011_persist_billing_policy"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.execute(
        "UPDATE runtime_config SET starter_microcredits = 5000000 "
        "WHERE id = 1 AND starter_microcredits = 0"
    )


def downgrade() -> None:
    op.execute(
        "UPDATE runtime_config SET starter_microcredits = 0 "
        "WHERE id = 1 AND starter_microcredits = 5000000"
    )
