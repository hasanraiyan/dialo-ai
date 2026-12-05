"""Add device execution gateway tables."""

import sqlalchemy as sa

from alembic import op

revision = "0014_device_execution_gateway"
down_revision = "0013_drop_deprecated_modules"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "devices",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("name", sa.String(length=120), nullable=False),
        sa.Column("is_default", sa.Boolean(), server_default="false", nullable=False),
        sa.Column("online", sa.Boolean(), server_default="false", nullable=False),
        sa.Column("last_seen_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("call_state", sa.String(length=32), server_default="idle", nullable=False),
        sa.Column("ai_enabled", sa.Boolean(), server_default="false", nullable=False),
        sa.Column("voice_model_ready", sa.Boolean(), server_default="false", nullable=False),
        sa.Column("audio_helper_ready", sa.Boolean(), server_default="false", nullable=False),
        sa.Column("default_dialer", sa.Boolean(), server_default="false", nullable=False),
        sa.Column("remote_calling_enabled", sa.Boolean(), server_default="false", nullable=False),
        sa.Column("queued_calls", sa.Integer(), server_default="0", nullable=False),
        sa.Column("fcm_token", sa.String(length=512), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("revoked_at", sa.DateTime(timezone=True), nullable=True),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_index("ix_devices_user_created", "devices", ["user_id", "created_at"])
    op.create_index(
        "uq_devices_default_per_user",
        "devices",
        ["user_id"],
        unique=True,
        postgresql_where=sa.text("is_default IS TRUE AND revoked_at IS NULL"),
    )

    op.create_table(
        "device_sims",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("device_id", sa.Uuid(), nullable=False),
        sa.Column("sim_id", sa.String(length=120), nullable=False),
        sa.Column("carrier", sa.String(length=120), server_default="", nullable=False),
        sa.Column("label", sa.String(length=120), server_default="", nullable=False),
        sa.Column("is_default", sa.Boolean(), server_default="false", nullable=False),
        sa.ForeignKeyConstraint(["device_id"], ["devices.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_index("ix_device_sims_device", "device_sims", ["device_id"])

    op.create_table(
        "device_credentials",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("device_id", sa.Uuid(), nullable=False),
        sa.Column("token_digest", sa.LargeBinary(), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("last_used_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("revoked_at", sa.DateTime(timezone=True), nullable=True),
        sa.CheckConstraint("octet_length(token_digest) = 32", name="ck_device_cred_digest"),
        sa.ForeignKeyConstraint(["device_id"], ["devices.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_index("ix_device_creds_device", "device_credentials", ["device_id"])
    op.create_index("ix_device_creds_digest", "device_credentials", ["token_digest"], unique=True)

    op.create_table(
        "call_jobs",
        sa.Column("call_id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("device_id", sa.Uuid(), nullable=False),
        sa.Column("client_id", sa.String(length=128), nullable=True),
        sa.Column("grant_id", sa.Uuid(), nullable=True),
        sa.Column("phone_number", sa.String(length=32), nullable=False),
        sa.Column("objective", sa.Text(), nullable=False),
        sa.Column("instructions", sa.Text(), server_default="", nullable=False),
        sa.Column("language", sa.String(length=64), server_default="", nullable=False),
        sa.Column("sim_id", sa.String(length=120), nullable=True),
        sa.Column("if_busy", sa.String(length=16), server_default="reject", nullable=False),
        sa.Column("status", sa.String(length=32), server_default="accepted", nullable=False),
        sa.Column("phone_state", sa.String(length=32), server_default="idle", nullable=False),
        sa.Column("agent_state", sa.String(length=32), server_default="idle", nullable=False),
        sa.Column("scheduled_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("max_duration_seconds", sa.Integer(), server_default="180", nullable=False),
        sa.Column("idempotency_key", sa.String(length=128), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("started_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("connected_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("ended_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("failure_code", sa.String(length=64), nullable=True),
        sa.Column("failure_message", sa.Text(), nullable=True),
        sa.Column("ended_by", sa.String(length=32), nullable=True),
        sa.CheckConstraint("if_busy IN ('reject', 'queue')", name="ck_call_jobs_if_busy"),
        sa.CheckConstraint(
            "max_duration_seconds >= 30 AND max_duration_seconds <= 300",
            name="ck_call_jobs_duration",
        ),
        sa.ForeignKeyConstraint(["device_id"], ["devices.id"], ondelete="CASCADE"),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("call_id"),
    )
    op.create_index("ix_call_jobs_user_created", "call_jobs", ["user_id", "created_at"])
    op.create_index("ix_call_jobs_device_status", "call_jobs", ["device_id", "status"])
    op.create_index(
        "uq_call_jobs_idempotency",
        "call_jobs",
        ["user_id", "idempotency_key"],
        unique=True,
        postgresql_where=sa.text("idempotency_key IS NOT NULL"),
    )

    op.create_table(
        "call_events",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("call_id", sa.Uuid(), nullable=False),
        sa.Column("seq", sa.Integer(), nullable=False),
        sa.Column("event_type", sa.String(length=48), nullable=False),
        sa.Column("status", sa.String(length=32), nullable=False),
        sa.Column("phone_state", sa.String(length=32), nullable=False),
        sa.Column("agent_state", sa.String(length=32), nullable=False),
        sa.Column("payload_json", sa.Text(), server_default="{}", nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.ForeignKeyConstraint(["call_id"], ["call_jobs.call_id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_index("ix_call_events_call_seq", "call_events", ["call_id", "seq"])

    op.create_table(
        "call_results",
        sa.Column("call_id", sa.Uuid(), nullable=False),
        sa.Column("outcome", sa.String(length=64), nullable=False),
        sa.Column("summary", sa.Text(), server_default="", nullable=False),
        sa.Column("key_findings_json", sa.Text(), server_default="[]", nullable=False),
        sa.Column("action_items_json", sa.Text(), server_default="[]", nullable=False),
        sa.Column("commitments_made_json", sa.Text(), server_default="[]", nullable=False),
        sa.Column("transcript_available", sa.Boolean(), server_default="false", nullable=False),
        sa.Column("retention_expires_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False),
        sa.ForeignKeyConstraint(["call_id"], ["call_jobs.call_id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("call_id"),
    )

    op.create_table(
        "call_audit_logs",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("call_id", sa.Uuid(), nullable=True),
        sa.Column("device_id", sa.Uuid(), nullable=True),
        sa.Column("actor_type", sa.String(length=24), nullable=False),
        sa.Column("action", sa.String(length=64), nullable=False),
        sa.Column("detail_json", sa.Text(), server_default="{}", nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_index("ix_call_audit_user_created", "call_audit_logs", ["user_id", "created_at"])


def downgrade() -> None:
    op.drop_index("ix_call_audit_user_created", table_name="call_audit_logs")
    op.drop_table("call_audit_logs")
    op.drop_table("call_results")
    op.drop_index("ix_call_events_call_seq", table_name="call_events")
    op.drop_table("call_events")
    op.drop_index("uq_call_jobs_idempotency", table_name="call_jobs")
    op.drop_index("ix_call_jobs_device_status", table_name="call_jobs")
    op.drop_index("ix_call_jobs_user_created", table_name="call_jobs")
    op.drop_table("call_jobs")
    op.drop_index("ix_device_creds_digest", table_name="device_credentials")
    op.drop_index("ix_device_creds_device", table_name="device_credentials")
    op.drop_table("device_credentials")
    op.drop_index("ix_device_sims_device", table_name="device_sims")
    op.drop_table("device_sims")
    op.drop_index("uq_devices_default_per_user", table_name="devices")
    op.drop_index("ix_devices_user_created", table_name="devices")
    op.drop_table("devices")
