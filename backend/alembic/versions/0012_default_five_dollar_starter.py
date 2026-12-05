"""Set default $5 (5,000,000 microcredits) starter grant and backfill zero-balance users."""

from alembic import op
from sqlalchemy import text

from app.core.identifiers import new_uuid7

revision = "0012_default_five_dollar_starter"
down_revision = "0011_persist_billing_policy"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.execute(
        "UPDATE runtime_config SET starter_microcredits = 5000000 "
        "WHERE id = 1 AND starter_microcredits = 0"
    )
    op.execute(
        "INSERT INTO wallets (user_id, available, reserved) "
        "SELECT id, 0, 0 FROM users "
        "ON CONFLICT (user_id) DO NOTHING"
    )
    conn = op.get_bind()
    rows = conn.execute(
        text(
            """
            SELECT
                w.user_id,
                EXISTS (
                    SELECT 1 FROM credit_transactions ct
                    WHERE ct.user_id = w.user_id AND ct.kind = 'starter'
                ) AS has_starter
            FROM wallets w
            WHERE w.available = 0
              AND w.reserved = 0
              AND NOT EXISTS (
                  SELECT 1 FROM credit_transactions ct
                  WHERE ct.user_id = w.user_id AND ct.amount > 0
              )
            """
        )
    ).all()
    for user_id, has_starter in rows:
        tx_id = new_uuid7()
        kind = "adjust" if has_starter else "starter"
        reason = "Default $5 starter credit grant" if has_starter else None
        conn.execute(
            text(
                "INSERT INTO credit_transactions (id, user_id, kind, amount, reason, created_at) "
                "VALUES (:id, :user_id, :kind, 5000000, :reason, clock_timestamp())"
            ),
            {"id": tx_id, "user_id": user_id, "kind": kind, "reason": reason},
        )
        conn.execute(
            text(
                "INSERT INTO credit_grants (id, user_id, remaining, expires_at) "
                "VALUES (:id, :user_id, 5000000, NULL)"
            ),
            {"id": tx_id, "user_id": user_id},
        )
        conn.execute(
            text("UPDATE wallets SET available = available + 5000000 WHERE user_id = :user_id"),
            {"user_id": user_id},
        )


def downgrade() -> None:
    op.execute(
        "UPDATE runtime_config SET starter_microcredits = 0 "
        "WHERE id = 1 AND starter_microcredits = 5000000"
    )
