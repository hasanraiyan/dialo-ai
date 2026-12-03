"""Record Gemini Live token counts with an unresolved modality."""

import sqlalchemy as sa
from alembic import op

revision = "0005_live_usage"
down_revision = "0004_credits"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "credit_reservations",
        sa.Column("unclassified_input", sa.BigInteger(), nullable=False, server_default="0"),
    )
    op.add_column(
        "credit_reservations",
        sa.Column("unclassified_output", sa.BigInteger(), nullable=False, server_default="0"),
    )
    op.create_check_constraint(
        "ck_live_unclassified_usage",
        "credit_reservations",
        "unclassified_input >= 0 AND unclassified_output >= 0",
    )


def downgrade() -> None:
    op.drop_constraint("ck_live_unclassified_usage", "credit_reservations", type_="check")
    op.drop_column("credit_reservations", "unclassified_output")
    op.drop_column("credit_reservations", "unclassified_input")
