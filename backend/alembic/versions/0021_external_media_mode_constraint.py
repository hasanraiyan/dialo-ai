"""Allow external_media in call_jobs.mode check constraint."""

from alembic import op

revision = "0021_external_media_mode_constraint"
down_revision = "0020_external_media"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.drop_constraint("ck_call_jobs_mode", "call_jobs", type_="check")
    op.create_check_constraint(
        "ck_call_jobs_mode",
        "call_jobs",
        "mode IN ('managed_ai', 'native', 'external_media')",
    )


def downgrade() -> None:
    op.execute("""
        DO $$ BEGIN
            IF EXISTS (SELECT 1 FROM call_jobs WHERE mode = 'external_media') THEN
                RAISE EXCEPTION 'Cannot downgrade while external_media call records exist';
            END IF;
        END $$;
    """)
    op.drop_constraint("ck_call_jobs_mode", "call_jobs", type_="check")
    op.create_check_constraint(
        "ck_call_jobs_mode",
        "call_jobs",
        "mode IN ('managed_ai', 'native')",
    )
