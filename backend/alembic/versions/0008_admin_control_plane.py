"""Administrative runtime configuration and append-only audit history."""

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects.postgresql import JSONB

revision = "0008_admin_control_plane"
down_revision = "0007_history_tracing"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.drop_constraint("ck_sessions_revocation_reason", "user_sessions", type_="check")
    op.create_check_constraint(
        "ck_sessions_revocation_reason",
        "user_sessions",
        "revocation_reason IN ('logout', 'owner', 'replay', "
        "'account_deleted', 'account_suspended')",
    )
    op.create_table(
        "runtime_config",
        sa.Column("id", sa.Integer, primary_key=True, autoincrement=False),
        sa.Column("version", sa.Integer, nullable=False),
        sa.Column("settings", JSONB, nullable=False),
        sa.Column("flags", JSONB, nullable=False),
        sa.CheckConstraint("id = 1 AND version >= 0", name="ck_runtime_config_singleton"),
    )
    op.execute("INSERT INTO runtime_config VALUES (1, 0, '{}', '{}')")
    op.create_table(
        "admin_audit_events",
        sa.Column("id", sa.Uuid, primary_key=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("actor_id", sa.Uuid, nullable=False),
        sa.Column("request_id", sa.Uuid, nullable=False),
        sa.Column("action", sa.String(64), nullable=False),
        sa.Column("target", sa.String(128), nullable=False),
        sa.Column("reason", sa.Text, nullable=False),
        sa.Column("change", JSONB, nullable=False),
    )
    op.create_index("ix_admin_audit_events_created_at", "admin_audit_events", ["created_at"])
    op.execute("""
        CREATE FUNCTION reject_admin_audit_mutation() RETURNS trigger
        LANGUAGE plpgsql AS $$
        BEGIN
            RAISE EXCEPTION 'administrative audit history is append-only';
        END;
        $$;
    """)
    op.execute("""
        CREATE TRIGGER admin_audit_append_only
        BEFORE UPDATE OR DELETE OR TRUNCATE ON admin_audit_events
        FOR EACH STATEMENT EXECUTE FUNCTION reject_admin_audit_mutation();
    """)


def downgrade() -> None:
    op.drop_constraint("ck_sessions_revocation_reason", "user_sessions", type_="check")
    op.execute(
        "UPDATE user_sessions SET revocation_reason = 'owner' "
        "WHERE revocation_reason = 'account_suspended'"
    )
    op.create_check_constraint(
        "ck_sessions_revocation_reason",
        "user_sessions",
        "revocation_reason IN ('logout', 'owner', 'replay', 'account_deleted')",
    )
    op.drop_table("admin_audit_events")
    op.execute("DROP FUNCTION reject_admin_audit_mutation()")
    op.drop_table("runtime_config")
