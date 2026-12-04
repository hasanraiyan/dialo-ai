"""Store provider credentials as authenticated ciphertext in a private schema."""

import sqlalchemy as sa
from alembic import op

revision = "0010_encrypted_provider_secrets"
down_revision = "0009_dynamic_providers"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.execute("CREATE SCHEMA dialo_private")
    op.execute("REVOKE ALL ON SCHEMA dialo_private FROM PUBLIC")
    op.create_table(
        "provider_secrets",
        sa.Column("reference", sa.String(120), primary_key=True),
        sa.Column(
            "credential_id",
            sa.Uuid(),
            sa.ForeignKey("public.provider_credentials.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("credential_version", sa.Integer(), nullable=False),
        sa.Column("encryption_schema_version", sa.Integer(), nullable=False),
        sa.Column("key_version", sa.Integer(), nullable=False),
        sa.Column("nonce", sa.LargeBinary(12), nullable=False),
        sa.Column("ciphertext", sa.LargeBinary(), nullable=False),
        sa.Column(
            "created_at",
            sa.DateTime(timezone=True),
            server_default=sa.text("clock_timestamp()"),
            nullable=False,
        ),
        sa.CheckConstraint("credential_version > 0", name="ck_provider_secret_credential_version"),
        sa.CheckConstraint(
            "reference ~ '^dialo-db:v1:[0-9a-f]{32}:[1-9][0-9]{0,9}$'",
            name="ck_provider_secret_reference",
        ),
        sa.CheckConstraint(
            "encryption_schema_version > 0", name="ck_provider_secret_schema_version"
        ),
        sa.CheckConstraint("key_version > 0", name="ck_provider_secret_key_version"),
        sa.CheckConstraint("octet_length(nonce) = 12", name="ck_provider_secret_nonce_length"),
        sa.CheckConstraint("octet_length(ciphertext) > 16", name="ck_provider_secret_ciphertext"),
        sa.UniqueConstraint(
            "credential_id", "credential_version", name="uq_provider_secret_version"
        ),
        schema="dialo_private",
    )
    op.create_index(
        "ix_dialo_private_provider_secrets_credential_id",
        "provider_secrets",
        ["credential_id"],
        schema="dialo_private",
    )
    op.create_table(
        "legacy_provider_secret_references",
        sa.Column("id", sa.Uuid(), primary_key=True),
        sa.Column(
            "credential_id",
            sa.Uuid(),
            sa.ForeignKey("public.provider_credentials.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("position", sa.Integer(), nullable=False),
        sa.Column("was_current", sa.Boolean(), nullable=False),
        sa.Column("reference", sa.String(300), nullable=False),
        sa.UniqueConstraint("credential_id", "position", name="uq_legacy_provider_secret_position"),
        sa.CheckConstraint("position >= 0", name="ck_legacy_provider_secret_position"),
        schema="dialo_private",
    )
    op.execute("""
        INSERT INTO dialo_private.legacy_provider_secret_references
            (id, credential_id, position, was_current, reference)
        SELECT gen_random_uuid(), id, 0, true, secret_ref
        FROM public.provider_credentials
        WHERE secret_ref IS NOT NULL
    """)
    op.execute("""
        INSERT INTO dialo_private.legacy_provider_secret_references
            (id, credential_id, position, was_current, reference)
        SELECT gen_random_uuid(), provider_credentials.id, refs.ordinal::integer,
            false, refs.reference
        FROM public.provider_credentials
        CROSS JOIN LATERAL
            json_array_elements_text(provider_credentials.retired_refs::json)
                WITH ORDINALITY AS refs(reference, ordinal)
    """)
    op.execute("""
        UPDATE public.provider_credentials
        SET secret_ref = NULL, retired_refs = '[]'::json, enabled = false
        WHERE secret_ref IS NOT NULL OR retired_refs::jsonb <> '[]'::jsonb
    """)
    op.execute("REVOKE ALL ON ALL TABLES IN SCHEMA dialo_private FROM PUBLIC")
    op.execute("""
        ALTER DEFAULT PRIVILEGES IN SCHEMA dialo_private
        REVOKE ALL ON TABLES FROM PUBLIC
    """)
    op.execute("""
        DO $$
        DECLARE role_name text;
        BEGIN
            FOREACH role_name IN ARRAY ARRAY['anon', 'authenticated', 'service_role'] LOOP
                IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = role_name) THEN
                    EXECUTE format('REVOKE ALL ON SCHEMA dialo_private FROM %I', role_name);
                    EXECUTE format(
                        'REVOKE ALL ON ALL TABLES IN SCHEMA dialo_private FROM %I',
                        role_name
                    );
                END IF;
            END LOOP;
        END
        $$;
    """)


def downgrade() -> None:
    op.execute("""
        DO $$
        BEGIN
            IF EXISTS (SELECT 1 FROM dialo_private.provider_secrets)
                OR EXISTS (
                    SELECT 1 FROM public.provider_credentials
                    WHERE secret_ref LIKE 'dialo-db:%'
                       OR retired_refs::text LIKE '%dialo-db:%'
                )
            THEN
                RAISE EXCEPTION
                    'Refusing downgrade while encrypted provider credentials exist; '
                    're-onboard or securely export them first';
            END IF;
        END
        $$;
    """)
    op.execute("""
        UPDATE public.provider_credentials AS credential
        SET secret_ref = (
                SELECT reference
                FROM dialo_private.legacy_provider_secret_references
                WHERE credential_id = credential.id AND was_current
                LIMIT 1
            ),
            retired_refs = COALESCE((
                SELECT json_agg(reference ORDER BY position)
                FROM dialo_private.legacy_provider_secret_references
                WHERE credential_id = credential.id AND NOT was_current
            ), '[]'::json),
            enabled = false
    """)
    op.drop_table("legacy_provider_secret_references", schema="dialo_private")
    op.drop_index(
        "ix_dialo_private_provider_secrets_credential_id",
        table_name="provider_secrets",
        schema="dialo_private",
    )
    op.drop_table("provider_secrets", schema="dialo_private")
    op.execute("DROP SCHEMA dialo_private")
