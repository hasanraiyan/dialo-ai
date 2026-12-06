"""Add signed call webhook endpoints and a transactional delivery queue."""

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects.postgresql import JSONB

revision = "0019_developer_webhooks"
down_revision = "0018_gateway_routing"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "webhook_endpoints",
        sa.Column("id", sa.Uuid(), primary_key=True),
        sa.Column(
            "project_id",
            sa.Uuid(),
            sa.ForeignKey("developer_projects.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("url", sa.String(2048), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("disabled_at", sa.DateTime(timezone=True)),
    )
    op.create_index("ix_webhook_endpoints_project_id", "webhook_endpoints", ["project_id"])
    op.create_table(
        "webhook_deliveries",
        sa.Column("id", sa.Uuid(), primary_key=True),
        sa.Column(
            "endpoint_id",
            sa.Uuid(),
            sa.ForeignKey("webhook_endpoints.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("event", JSONB(), nullable=False),
        sa.Column("attempts", sa.Integer(), server_default="0", nullable=False),
        sa.Column("next_attempt_at", sa.DateTime(timezone=True)),
        sa.Column("delivered_at", sa.DateTime(timezone=True)),
        sa.Column("failed_at", sa.DateTime(timezone=True)),
    )
    op.create_index("ix_webhook_deliveries_due", "webhook_deliveries", ["next_attempt_at"])
    op.create_index("ix_webhook_deliveries_endpoint_id", "webhook_deliveries", ["endpoint_id"])
    op.execute("REVOKE ALL ON webhook_endpoints, webhook_deliveries FROM PUBLIC")
    op.execute("""
        DO $$ DECLARE role_name text;
        BEGIN
            FOR role_name IN SELECT rolname FROM pg_roles WHERE rolname IN ('anon', 'authenticated')
            LOOP
                EXECUTE format('REVOKE ALL ON webhook_endpoints, webhook_deliveries FROM %I',
                               role_name);
            END LOOP;
        END $$;
    """)
    op.execute("""
        CREATE FUNCTION enqueue_call_webhook() RETURNS trigger
        LANGUAGE plpgsql SET search_path = pg_catalog, public AS $$
        DECLARE event_id uuid := gen_random_uuid();
        BEGIN
            IF NEW.project_id IS NULL OR (TG_OP = 'UPDATE' AND NEW.status = OLD.status) THEN
                RETURN NEW;
            END IF;
            INSERT INTO webhook_deliveries (id, endpoint_id, event, next_attempt_at)
            SELECT gen_random_uuid(), endpoint.id, jsonb_build_object(
                'id', event_id,
                'type', CASE NEW.status
                    WHEN 'in_progress' THEN 'call.answered'
                    ELSE 'call.' || NEW.status
                END,
                'created_at', clock_timestamp(),
                'data', jsonb_build_object(
                    'call_id', NEW.call_id, 'device_id', NEW.device_id,
                    'status', NEW.status, 'mode', NEW.mode
                )
            ), clock_timestamp()
            FROM webhook_endpoints endpoint
            WHERE endpoint.project_id = NEW.project_id AND endpoint.disabled_at IS NULL;
            RETURN NEW;
        END;
        $$;
    """)
    op.execute("""
        CREATE TRIGGER enqueue_call_webhook_trigger
        AFTER INSERT OR UPDATE OF status ON call_jobs
        FOR EACH ROW EXECUTE FUNCTION enqueue_call_webhook()
    """)


def downgrade() -> None:
    op.execute("DROP TRIGGER enqueue_call_webhook_trigger ON call_jobs")
    op.execute("DROP FUNCTION enqueue_call_webhook()")
    op.drop_table("webhook_deliveries")
    op.drop_table("webhook_endpoints")
