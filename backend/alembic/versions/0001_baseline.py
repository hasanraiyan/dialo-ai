"""Establish the Phase 1 migration baseline without domain tables."""

revision = "0001_baseline"
down_revision = None
branch_labels = None
depends_on = None


def upgrade() -> None:
    """Record the baseline in Alembic's version table."""


def downgrade() -> None:
    """Return to an unversioned schema. There are no domain objects to remove."""
