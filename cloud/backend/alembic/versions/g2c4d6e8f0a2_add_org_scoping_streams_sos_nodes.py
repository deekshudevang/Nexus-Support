"""add organization_id scoping to stream_events, outbox_events, sos_packets, and node_status (plus nullable node GPS)

Revision ID: g2c4d6e8f0a2
Revises: a2c4e6f8b0d1
Create Date: 2026-12-03 11:05:00.000000

"""
from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa


revision: str = "g2c4d6e8f0a2"
down_revision: Union[str, Sequence[str], None] = "a2c4e6f8b0d1"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


def upgrade() -> None:
    for table_name in ("stream_events", "outbox_events", "sos_packets", "node_status"):
        op.add_column(
            table_name,
            sa.Column(
                "organization_id",
                sa.String(length=64),
                nullable=False,
                server_default="org-default",
            ),
        )
        op.create_index(f"ix_{table_name}_organization_id", table_name, ["organization_id"], unique=False)

    with op.batch_alter_table("node_status") as batch_op:
        batch_op.alter_column("latitude", existing_type=sa.Float(), nullable=True)
        batch_op.alter_column("longitude", existing_type=sa.Float(), nullable=True)


def downgrade() -> None:
    with op.batch_alter_table("node_status") as batch_op:
        batch_op.alter_column("longitude", existing_type=sa.Float(), nullable=False)
        batch_op.alter_column("latitude", existing_type=sa.Float(), nullable=False)

    for table_name in ("node_status", "sos_packets", "outbox_events", "stream_events"):
        op.drop_index(f"ix_{table_name}_organization_id", table_name=table_name)
        op.drop_column(table_name, "organization_id")
