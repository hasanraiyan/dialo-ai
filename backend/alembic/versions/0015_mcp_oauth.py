"""Add MCP OAuth clients, grants, authorization codes, and tokens tables."""

import sqlalchemy as sa

from alembic import op

revision = "0015_mcp_oauth"
down_revision = "0014_device_execution_gateway"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "oauth_clients",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("client_id", sa.String(length=256), nullable=False),
        sa.Column("client_name", sa.String(length=200), nullable=False),
        sa.Column("registration_type", sa.String(length=16), server_default="dcr", nullable=False),
        sa.Column("redirect_uris_json", sa.Text(), server_default="[]", nullable=False),
        sa.Column("scopes_json", sa.Text(), server_default="[]", nullable=False),
        sa.Column("client_secret_digest", sa.LargeBinary(), nullable=True),
        sa.Column("metadata_url", sa.String(length=2048), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.CheckConstraint(
            "registration_type IN ('dcr', 'cimd', 'predefined')",
            name="ck_oauth_clients_reg_type",
        ),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_index("ix_oauth_clients_client_id", "oauth_clients", ["client_id"], unique=True)

    op.create_table(
        "oauth_grants",
        sa.Column("id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("client_id", sa.String(length=256), nullable=False),
        sa.Column("scopes_json", sa.Text(), server_default="[]", nullable=False),
        sa.Column("require_call_approval", sa.Boolean(), server_default="true", nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("revoked_at", sa.DateTime(timezone=True), nullable=True),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("id"),
    )
    op.create_index("ix_oauth_grants_user_client", "oauth_grants", ["user_id", "client_id"])

    op.create_table(
        "oauth_authorization_codes",
        sa.Column("code_digest", sa.LargeBinary(), nullable=False),
        sa.Column("grant_id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("client_id", sa.String(length=256), nullable=False),
        sa.Column("redirect_uri", sa.String(length=2048), nullable=False),
        sa.Column("code_challenge", sa.String(length=256), nullable=False),
        sa.Column(
            "code_challenge_method", sa.String(length=16), server_default="S256", nullable=False
        ),
        sa.Column("scopes_json", sa.Text(), server_default="[]", nullable=False),
        sa.Column("resource", sa.String(length=2048), nullable=True),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("used_at", sa.DateTime(timezone=True), nullable=True),
        sa.CheckConstraint("octet_length(code_digest) = 32", name="ck_oauth_code_digest"),
        sa.ForeignKeyConstraint(["grant_id"], ["oauth_grants.id"], ondelete="CASCADE"),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("code_digest"),
    )
    op.create_index("ix_oauth_codes_expires", "oauth_authorization_codes", ["expires_at"])

    op.create_table(
        "oauth_tokens",
        sa.Column("token_digest", sa.LargeBinary(), nullable=False),
        sa.Column("token_type", sa.String(length=16), nullable=False),
        sa.Column("grant_id", sa.Uuid(), nullable=False),
        sa.Column("user_id", sa.Uuid(), nullable=False),
        sa.Column("client_id", sa.String(length=256), nullable=False),
        sa.Column("scopes_json", sa.Text(), server_default="[]", nullable=False),
        sa.Column("issued_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("revoked_at", sa.DateTime(timezone=True), nullable=True),
        sa.CheckConstraint("octet_length(token_digest) = 32", name="ck_oauth_token_digest"),
        sa.CheckConstraint("token_type IN ('access', 'refresh')", name="ck_oauth_token_type"),
        sa.ForeignKeyConstraint(["grant_id"], ["oauth_grants.id"], ondelete="CASCADE"),
        sa.ForeignKeyConstraint(["user_id"], ["users.id"], ondelete="CASCADE"),
        sa.PrimaryKeyConstraint("token_digest"),
    )
    op.create_index("ix_oauth_tokens_grant", "oauth_tokens", ["grant_id"])
    op.create_index("ix_oauth_tokens_expires", "oauth_tokens", ["expires_at"])


def downgrade() -> None:
    op.drop_index("ix_oauth_tokens_expires", table_name="oauth_tokens")
    op.drop_index("ix_oauth_tokens_grant", table_name="oauth_tokens")
    op.drop_table("oauth_tokens")
    op.drop_index("ix_oauth_codes_expires", table_name="oauth_authorization_codes")
    op.drop_table("oauth_authorization_codes")
    op.drop_index("ix_oauth_grants_user_client", table_name="oauth_grants")
    op.drop_table("oauth_grants")
    op.drop_index("ix_oauth_clients_client_id", table_name="oauth_clients")
    op.drop_table("oauth_clients")
