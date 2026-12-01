"""add multi tenant organization isolation

Revision ID: 5d8e2a10b42f
Revises: 3b9a1f28e05c
Create Date: 2026-11-03 19:20:00.000000

"""
from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa


# revision identifiers, used by Alembic.
revision: str = '5d8e2a10b42f'
down_revision: Union[str, Sequence[str], None] = '3b9a1f28e05c'
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


TABLES = ["users", "incidents", "responders", "teams", "assignments", "devices"]


def upgrade() -> None:
    bind = op.get_bind()
    inspector = sa.inspect(bind)
    for table in TABLES:
        if not inspector.has_table(table):
            continue
        existing_cols = {c["name"] for c in inspector.get_columns(table)}
        if "organization_id" not in existing_cols:
            op.add_column(
                table,
                sa.Column("organization_id", sa.String(length=64), nullable=False, server_default="org-default"),
            )
        existing_idxs = {idx["name"] for idx in inspector.get_indexes(table)}
        idx_name = f"ix_{table}_organization_id"
        if idx_name not in existing_idxs:
            op.create_index(idx_name, table, ["organization_id"])


def downgrade() -> None:
    bind = op.get_bind()
    inspector = sa.inspect(bind)
    for table in reversed(TABLES):
        if not inspector.has_table(table):
            continue
        existing_idxs = {idx["name"] for idx in inspector.get_indexes(table)}
        idx_name = f"ix_{table}_organization_id"
        if idx_name in existing_idxs:
            op.drop_index(idx_name, table_name=table)
        existing_cols = {c["name"] for c in inspector.get_columns(table)}
        if "organization_id" in existing_cols:
            op.drop_column(table, "organization_id")
