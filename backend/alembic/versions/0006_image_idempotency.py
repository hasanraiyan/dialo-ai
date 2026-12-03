"""Persist scoped image request idempotency keys."""

import sqlalchemy as sa
from alembic import op

revision = "0006_image_idempotency"
down_revision = "0005_live_usage"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("credit_reservations", sa.Column("idempotency_digest", sa.String(64)))
    op.create_index(
        "uq_credit_reservation_idempotency",
        "credit_reservations",
        ["user_id", "idempotency_digest"],
        unique=True,
        postgresql_where=sa.text("idempotency_digest IS NOT NULL"),
    )


def downgrade() -> None:
    op.drop_index("uq_credit_reservation_idempotency", table_name="credit_reservations")
    op.drop_column("credit_reservations", "idempotency_digest")
