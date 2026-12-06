"""Add developer projects, device grants and API keys."""

import sqlalchemy as sa
from alembic import op

revision = "0017_developer_projects"
down_revision = "0016_call_mode"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "developer_projects",
        sa.Column("id", sa.Uuid(), primary_key=True),
        sa.Column(
            "owner_id", sa.Uuid(), sa.ForeignKey("users.id", ondelete="CASCADE"), nullable=False
        ),
        sa.Column("name", sa.String(120), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
    )
    op.create_index("ix_developer_projects_owner_id", "developer_projects", ["owner_id"])
    op.create_table(
        "project_device_grants",
        sa.Column(
            "project_id",
            sa.Uuid(),
            sa.ForeignKey("developer_projects.id", ondelete="CASCADE"),
            primary_key=True,
        ),
        sa.Column(
            "device_id",
            sa.Uuid(),
            sa.ForeignKey("devices.id", ondelete="CASCADE"),
            primary_key=True,
        ),
    )
    op.create_table(
        "developer_api_keys",
        sa.Column("id", sa.Uuid(), primary_key=True),
        sa.Column(
            "project_id",
            sa.Uuid(),
            sa.ForeignKey("developer_projects.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("name", sa.String(120), nullable=False),
        sa.Column("secret_digest", sa.LargeBinary(), nullable=False),
        sa.Column("scopes", sa.ARRAY(sa.String(32)), nullable=False),
        sa.Column(
            "device_id", sa.Uuid(), sa.ForeignKey("devices.id", ondelete="CASCADE"), nullable=True
        ),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("revoked_at", sa.DateTime(timezone=True)),
        sa.Column("last_used_at", sa.DateTime(timezone=True)),
        sa.CheckConstraint("octet_length(secret_digest) = 32", name="ck_developer_api_keys_digest"),
    )
    op.create_index("ix_developer_api_keys_project_id", "developer_api_keys", ["project_id"])

    op.execute("""
        REVOKE ALL ON developer_projects, project_device_grants, developer_api_keys FROM PUBLIC
    """)
    op.execute("""
        DO $$ DECLARE role_name text;
        BEGIN
            FOR role_name IN SELECT rolname FROM pg_roles WHERE rolname IN ('anon', 'authenticated')
            LOOP
                EXECUTE format(
                    'REVOKE ALL ON developer_projects, project_device_grants, '
                    'developer_api_keys FROM %I',
                    role_name
                );
            END LOOP;
        END $$;
    """)

    op.add_column(
        "call_jobs",
        sa.Column(
            "project_id",
            sa.Uuid(),
            sa.ForeignKey("developer_projects.id", ondelete="CASCADE"),
            nullable=True,
        ),
    )
    op.add_column("call_jobs", sa.Column("request_fingerprint", sa.LargeBinary(), nullable=True))
    op.drop_index("uq_call_jobs_idempotency", table_name="call_jobs")
    op.create_index(
        "uq_call_jobs_idempotency",
        "call_jobs",
        ["user_id", "idempotency_key"],
        unique=True,
        postgresql_where=sa.text("project_id IS NULL AND idempotency_key IS NOT NULL"),
    )
    op.create_index(
        "uq_call_jobs_project_idempotency",
        "call_jobs",
        ["project_id", "idempotency_key"],
        unique=True,
        postgresql_where=sa.text("project_id IS NOT NULL AND idempotency_key IS NOT NULL"),
    )


def downgrade() -> None:
    op.execute("LOCK TABLE call_jobs IN ACCESS EXCLUSIVE MODE")
    op.execute("""
        DO $$ BEGIN
            IF EXISTS (SELECT 1 FROM call_jobs WHERE project_id IS NOT NULL) THEN
                RAISE EXCEPTION 'Cannot downgrade while developer call records exist';
            END IF;
        END $$;
    """)
    op.drop_index("uq_call_jobs_project_idempotency", table_name="call_jobs")
    op.drop_index("uq_call_jobs_idempotency", table_name="call_jobs")
    op.drop_column("call_jobs", "request_fingerprint")
    op.drop_column("call_jobs", "project_id")
    op.create_index(
        "uq_call_jobs_idempotency",
        "call_jobs",
        ["user_id", "idempotency_key"],
        unique=True,
        postgresql_where=sa.text("idempotency_key IS NOT NULL"),
    )
    op.drop_table("developer_api_keys")
    op.drop_table("project_device_grants")
    op.drop_table("developer_projects")
