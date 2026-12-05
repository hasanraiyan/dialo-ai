"""Set default $5 (5,000,000 microcredits) starter grant and backfill zero-balance users."""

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
    # Ensure every existing user has a wallet row.
    op.execute(
        "INSERT INTO wallets (user_id, available, reserved) "
        "SELECT id, 0, 0 FROM users "
        "ON CONFLICT (user_id) DO NOTHING"
    )
    # Case 1: Existing users who received a 0-microcredit starter row when starter was 0.
    op.execute(
        """
        WITH zero_starters AS (
            UPDATE credit_transactions ct
            SET amount = 5000000
            FROM wallets w
            WHERE ct.user_id = w.user_id
              AND w.available = 0
              AND ct.kind = 'starter'
              AND ct.amount = 0
            RETURNING ct.id, ct.user_id
        ),
        updated_grants AS (
            UPDATE credit_grants cg
            SET remaining = 5000000
            FROM zero_starters zs
            WHERE cg.id = zs.id
        )
        UPDATE wallets w
        SET available = w.available + 5000000
        FROM zero_starters zs
        WHERE w.user_id = zs.user_id
        """
    )
    # Case 2: Existing users with 0 balance and no starter transaction yet.
    op.execute(
        """
        WITH new_starters AS (
            INSERT INTO credit_transactions (id, user_id, kind, amount, created_at)
            SELECT gen_random_uuid(), w.user_id, 'starter', 5000000, clock_timestamp()
            FROM wallets w
            WHERE w.available = 0
              AND NOT EXISTS (
                  SELECT 1 FROM credit_transactions ct
                  WHERE ct.user_id = w.user_id AND ct.kind = 'starter'
              )
            RETURNING id, user_id
        ),
        inserted_grants AS (
            INSERT INTO credit_grants (id, user_id, remaining, expires_at)
            SELECT id, user_id, 5000000, NULL
            FROM new_starters
        )
        UPDATE wallets w
        SET available = w.available + 5000000
        FROM new_starters ns
        WHERE w.user_id = ns.user_id
        """
    )


def downgrade() -> None:
    op.execute(
        "UPDATE runtime_config SET starter_microcredits = 0 "
        "WHERE id = 1 AND starter_microcredits = 5000000"
    )
