"""Persist call mode for gateway delivery."""

import sqlalchemy as sa
from alembic import op

revision = "0016_call_mode"
down_revision = "0015_mcp_oauth"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "call_jobs",
        sa.Column("mode", sa.String(16), server_default="managed_ai", nullable=False),
    )
    op.create_check_constraint("ck_call_jobs_mode", "call_jobs", "mode IN ('managed_ai', 'native')")


def downgrade() -> None:
    op.execute("""
        DO $$ BEGIN
            IF EXISTS (SELECT 1 FROM call_jobs WHERE mode = 'native') THEN
                RAISE EXCEPTION 'Cannot downgrade while native call records exist';
            END IF;
        END $$;
    """)
    op.drop_constraint("ck_call_jobs_mode", "call_jobs", type_="check")
    op.drop_column("call_jobs", "mode")
