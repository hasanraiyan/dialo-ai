"""Add shared device socket leases and transient command delivery."""

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects.postgresql import JSONB

revision = "0018_gateway_routing"
down_revision = "0017_developer_projects"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "device_socket_leases",
        sa.Column(
            "device_id",
            sa.Uuid(),
            sa.ForeignKey("devices.id", ondelete="CASCADE"),
            primary_key=True,
        ),
        sa.Column("lease_id", sa.Uuid(), nullable=False, unique=True),
        sa.Column("owner_id", sa.Uuid(), nullable=False),
        sa.Column("native_calls", sa.Boolean(), nullable=False),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
    )
    op.create_table(
        "device_socket_commands",
        sa.Column("id", sa.Uuid(), primary_key=True),
        sa.Column(
            "device_id", sa.Uuid(), sa.ForeignKey("devices.id", ondelete="CASCADE"), nullable=False
        ),
        sa.Column("lease_id", sa.Uuid(), nullable=False),
        sa.Column("owner_id", sa.Uuid(), nullable=False),
        sa.Column("message", JSONB(), nullable=False),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
    )
    op.create_index("ix_device_socket_leases_expires_at", "device_socket_leases", ["expires_at"])
    op.create_index(
        "ix_device_socket_commands_expires_at", "device_socket_commands", ["expires_at"]
    )
    op.create_index(
        "ix_device_socket_commands_owner_id_id", "device_socket_commands", ["owner_id", "id"]
    )
    op.execute("REVOKE ALL ON device_socket_leases, device_socket_commands FROM PUBLIC")
    op.execute("""
        DO $$ DECLARE role_name text;
        BEGIN
            FOR role_name IN SELECT rolname FROM pg_roles WHERE rolname IN ('anon', 'authenticated')
            LOOP
                EXECUTE format(
                    'REVOKE ALL ON device_socket_leases, device_socket_commands FROM %I', role_name
                );
            END LOOP;
        END $$;
    """)


def downgrade() -> None:
    op.drop_table("device_socket_commands")
    op.drop_table("device_socket_leases")
