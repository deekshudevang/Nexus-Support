"""add organizations metadata and quota table

Revision ID: h3d5e7f9a1b3
Revises: g2c4d6e8f0a2
Create Date: 2026-12-03 19:00:00.000000

"""
from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa


revision: str = "h3d5e7f9a1b3"
down_revision: Union[str, Sequence[str], None] = "g2c4d6e8f0a2"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


def upgrade() -> None:
    op.create_table(
        "organizations",
        sa.Column("id", sa.String(length=64), nullable=False),
        sa.Column("name", sa.String(length=128), nullable=False),
        sa.Column("slug", sa.String(length=64), nullable=False),
        sa.Column("status", sa.String(length=32), nullable=False, server_default="active"),
        sa.Column("max_ws_connections", sa.Integer(), nullable=False, server_default="25"),
        sa.Column("max_devices", sa.Integer(), nullable=False, server_default="500"),
        sa.Column("created_at", sa.BigInteger().with_variant(sa.Integer(), "sqlite"), nullable=False, server_default="0"),
        sa.PrimaryKeyConstraint("id"),
        sa.UniqueConstraint("slug", name="uq_organizations_slug"),
    )
    op.create_index("ix_organizations_id", "organizations", ["id"], unique=False)
    op.create_index("ix_organizations_slug", "organizations", ["slug"], unique=True)
    op.execute(
        sa.text(
            "INSERT INTO organizations (id, name, slug, status, max_ws_connections, max_devices, created_at) "
            "VALUES ('org-default', 'Default Operations Org', 'org-default', 'active', 25, 500, 0)"
        )
    )


def downgrade() -> None:
    op.drop_index("ix_organizations_slug", table_name="organizations")
    op.drop_index("ix_organizations_id", table_name="organizations")
    op.drop_table("organizations")
