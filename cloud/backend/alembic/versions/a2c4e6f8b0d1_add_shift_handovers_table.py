"""add shift_handovers logbook table

Revision ID: a2c4e6f8b0d1
Revises: f1b3d5e7a9c0
Create Date: 2026-12-01 21:42:00.000000

"""
from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa


revision: str = "a2c4e6f8b0d1"
down_revision: Union[str, Sequence[str], None] = "f1b3d5e7a9c0"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


def upgrade() -> None:
    bind = op.get_bind()
    bigint_type = sa.Integer() if bind.dialect.name == "sqlite" else sa.BigInteger()

    op.create_table(
        "shift_handovers",
        sa.Column("id", sa.String(length=64), nullable=False),
        sa.Column("organization_id", sa.String(length=64), nullable=False, server_default="org-default"),
        sa.Column("author_actor_id", sa.String(length=128), nullable=False),
        sa.Column("author_username", sa.String(length=128), nullable=False),
        sa.Column("shift_label", sa.String(length=64), nullable=False),
        sa.Column("summary", sa.Text(), nullable=False),
        sa.Column("critical_notes", sa.Text(), nullable=True),
        sa.Column("open_incidents_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("active_responders_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("created_at", bigint_type, nullable=False),
        sa.PrimaryKeyConstraint("id", name="pk_shift_handovers"),
    )
    op.create_index("ix_shift_handovers_id", "shift_handovers", ["id"])
    op.create_index("ix_shift_handovers_organization_id", "shift_handovers", ["organization_id"])
    op.create_index("ix_shift_handovers_created_at", "shift_handovers", ["created_at"])
    op.create_index(
        "ix_shift_handovers_org_created",
        "shift_handovers",
        ["organization_id", sa.text("created_at DESC")],
    )


def downgrade() -> None:
    op.drop_index("ix_shift_handovers_org_created", table_name="shift_handovers")
    op.drop_index("ix_shift_handovers_created_at", table_name="shift_handovers")
    op.drop_index("ix_shift_handovers_organization_id", table_name="shift_handovers")
    op.drop_index("ix_shift_handovers_id", table_name="shift_handovers")
    op.drop_table("shift_handovers")
