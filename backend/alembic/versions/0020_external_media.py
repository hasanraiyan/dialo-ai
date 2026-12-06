"""Add external media URL and stream ID to call jobs."""

import sqlalchemy as sa
from alembic import op

revision = "0020_external_media"
down_revision = "0019_developer_webhooks"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("call_jobs", sa.Column("media_url", sa.String(2048), nullable=True))
    op.add_column("call_jobs", sa.Column("stream_id", sa.Uuid(), nullable=True))


def downgrade() -> None:
    op.drop_column("call_jobs", "stream_id")
    op.drop_column("call_jobs", "media_url")
