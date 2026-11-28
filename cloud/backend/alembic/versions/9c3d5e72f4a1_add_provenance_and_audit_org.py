"""add provenance fields and audit_logs organization_id

Revision ID: 9c3d5e72f4a1
Revises: 8a2c4f91d3b0
Create Date: 2026-11-28 12:30:00.000000

"""
from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa


revision: str = "9c3d5e72f4a1"
down_revision: Union[str, Sequence[str], None] = "8a2c4f91d3b0"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


def upgrade() -> None:
    op.add_column("sos_packets", sa.Column("originChannel", sa.String(length=32), nullable=True))
    op.add_column("sos_packets", sa.Column("gatewayDeviceId", sa.String(length=128), nullable=True))
    op.add_column("sos_packets", sa.Column("relayDeviceId", sa.String(length=128), nullable=True))
    op.add_column("sos_packets", sa.Column("meshAckAt", sa.BigInteger(), nullable=True))

    op.add_column("incidents", sa.Column("origin_channel", sa.String(length=32), nullable=True))
    op.add_column("incidents", sa.Column("gateway_device_id", sa.String(length=128), nullable=True))
    op.add_column("incidents", sa.Column("relay_device_id", sa.String(length=128), nullable=True))
    op.add_column("incidents", sa.Column("mesh_ack_at", sa.BigInteger(), nullable=True))

    op.add_column(
        "audit_logs",
        sa.Column("organization_id", sa.String(length=64), nullable=False, server_default="org-default"),
    )
    op.create_index("ix_audit_logs_organization_id", "audit_logs", ["organization_id"])


def downgrade() -> None:
    op.drop_index("ix_audit_logs_organization_id", table_name="audit_logs")
    op.drop_column("audit_logs", "organization_id")

    op.drop_column("incidents", "mesh_ack_at")
    op.drop_column("incidents", "relay_device_id")
    op.drop_column("incidents", "gateway_device_id")
    op.drop_column("incidents", "origin_channel")

    op.drop_column("sos_packets", "meshAckAt")
    op.drop_column("sos_packets", "relayDeviceId")
    op.drop_column("sos_packets", "gatewayDeviceId")
    op.drop_column("sos_packets", "originChannel")
