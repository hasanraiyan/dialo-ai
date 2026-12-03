"""Add Google identity, device sessions and authentication replay state."""

import sqlalchemy as sa
from alembic import op

revision = "0002_identity"
down_revision = "0001_baseline"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "users",
        sa.Column("id", sa.Uuid(), primary_key=True),
        sa.Column("google_issuer", sa.String(64), nullable=False),
        sa.Column("google_subject_digest", sa.LargeBinary(), nullable=False),
        sa.Column("email", sa.String(320)),
        sa.Column("display_name", sa.String(200)),
        sa.Column("picture_url", sa.String(2048)),
        sa.Column("role", sa.String(16), server_default="user", nullable=False),
        sa.Column("status", sa.String(16), server_default="active", nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("deleted_at", sa.DateTime(timezone=True)),
        sa.UniqueConstraint(
            "google_issuer", "google_subject_digest", name="uq_users_google_identity"
        ),
        sa.CheckConstraint(
            "octet_length(google_subject_digest) = 32", name="ck_users_subject_digest"
        ),
        sa.CheckConstraint("role IN ('user', 'admin', 'super_admin')", name="ck_users_role"),
        sa.CheckConstraint("status IN ('active', 'suspended', 'deleted')", name="ck_users_status"),
        sa.CheckConstraint(
            "(status = 'deleted') = (deleted_at IS NOT NULL)", name="ck_users_deleted_at"
        ),
    )
    op.create_table(
        "user_sessions",
        sa.Column("id", sa.Uuid(), primary_key=True),
        sa.Column(
            "user_id", sa.Uuid(), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False
        ),
        sa.Column("client", sa.String(8), nullable=False),
        sa.Column("device_label", sa.String(80)),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("last_activity_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("revoked_at", sa.DateTime(timezone=True)),
        sa.Column("revocation_reason", sa.String(20)),
        sa.CheckConstraint("client IN ('android', 'web')", name="ck_sessions_client"),
        sa.CheckConstraint("expires_at > created_at", name="ck_sessions_expiry"),
        sa.CheckConstraint(
            "(revoked_at IS NULL) = (revocation_reason IS NULL)", name="ck_sessions_revocation"
        ),
        sa.CheckConstraint(
            "revocation_reason IN ('logout', 'owner', 'replay', 'account_deleted')",
            name="ck_sessions_revocation_reason",
        ),
    )
    op.create_index("ix_sessions_owner_created", "user_sessions", ["user_id", "created_at", "id"])
    op.create_table(
        "refresh_credentials",
        sa.Column("token_digest", sa.LargeBinary(), primary_key=True),
        sa.Column(
            "session_id",
            sa.Uuid(),
            sa.ForeignKey("user_sessions.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("issued_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("used_at", sa.DateTime(timezone=True)),
        sa.CheckConstraint("octet_length(token_digest) = 32", name="ck_refresh_token_digest"),
        sa.CheckConstraint("used_at >= issued_at", name="ck_refresh_rotation_time"),
    )
    op.create_index("ix_refresh_session", "refresh_credentials", ["session_id"])
    op.create_index(
        "uq_refresh_unspent_per_session",
        "refresh_credentials",
        ["session_id"],
        unique=True,
        postgresql_where=sa.text("used_at IS NULL"),
    )
    op.create_table(
        "used_auth_challenges",
        sa.Column("nonce_digest", sa.LargeBinary(), primary_key=True),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
        sa.CheckConstraint("octet_length(nonce_digest) = 32", name="ck_auth_challenge_digest"),
    )
    op.create_index("ix_auth_challenges_expires", "used_auth_challenges", ["expires_at"])


def downgrade() -> None:
    op.drop_table("used_auth_challenges")
    op.drop_table("refresh_credentials")
    op.drop_table("user_sessions")
    op.drop_table("users")
