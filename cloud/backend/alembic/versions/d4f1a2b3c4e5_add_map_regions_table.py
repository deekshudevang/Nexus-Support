"""add map_regions and map_device_quotas tables

Revision ID: d4f1a2b3c4e5
Revises: 9c3d5e72f4a1
Create Date: 2026-11-28 14:25:00.000000

"""
from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa


revision: str = "d4f1a2b3c4e5"
down_revision: Union[str, Sequence[str], None] = "9c3d5e72f4a1"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None

EPOCH_BIGINT = sa.BigInteger().with_variant(sa.Integer, "sqlite")


def upgrade() -> None:
    op.create_table(
        "map_regions",
        sa.Column("id", sa.String(length=64), primary_key=True),
        sa.Column("cell_id", sa.String(length=48), nullable=False),
        sa.Column("radius_km", sa.Integer(), nullable=False),
        sa.Column("status", sa.String(length=24), nullable=False, server_default="queued"),
        sa.Column("bbox_min_lat", sa.Float(), nullable=False),
        sa.Column("bbox_min_lon", sa.Float(), nullable=False),
        sa.Column("bbox_max_lat", sa.Float(), nullable=False),
        sa.Column("bbox_max_lon", sa.Float(), nullable=False),
        sa.Column("file_rel_path", sa.String(length=256), nullable=True),
        sa.Column("size_bytes", EPOCH_BIGINT, nullable=False, server_default="0"),
        sa.Column("sha256", sa.String(length=64), nullable=True),
        sa.Column("etag", sa.String(length=128), nullable=True),
        sa.Column("data_version", sa.String(length=64), nullable=False, server_default="india-v1"),
        sa.Column("error_message", sa.Text(), nullable=True),
        sa.Column("attempts", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("requested_by_device_id", sa.String(length=128), nullable=True),
        sa.Column("created_at", EPOCH_BIGINT, nullable=False),
        sa.Column("updated_at", EPOCH_BIGINT, nullable=False),
        sa.Column("last_accessed_at", EPOCH_BIGINT, nullable=False),
        sa.Column("expires_at", EPOCH_BIGINT, nullable=True),
    )
    op.create_index("ix_map_regions_cell_id", "map_regions", ["cell_id"])
    op.create_index("ix_map_regions_status", "map_regions", ["status"])
    op.create_index("ix_map_regions_last_accessed_at", "map_regions", ["last_accessed_at"])
    op.create_index("ix_map_regions_status_created", "map_regions", ["status", "created_at"])

    op.create_table(
        "map_device_quotas",
        sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
        sa.Column("device_key", sa.String(length=128), nullable=False),
        sa.Column("day_bucket", sa.String(length=16), nullable=False),
        sa.Column("request_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("updated_at", EPOCH_BIGINT, nullable=False),
        sa.UniqueConstraint("device_key", "day_bucket", name="uq_map_device_quota_day"),
    )
    op.create_index("ix_map_device_quotas_key_day", "map_device_quotas", ["device_key", "day_bucket"])


def downgrade() -> None:
    op.drop_index("ix_map_device_quotas_key_day", table_name="map_device_quotas")
    op.drop_table("map_device_quotas")

    op.drop_index("ix_map_regions_status_created", table_name="map_regions")
    op.drop_index("ix_map_regions_last_accessed_at", table_name="map_regions")
    op.drop_index("ix_map_regions_status", table_name="map_regions")
    op.drop_index("ix_map_regions_cell_id", table_name="map_regions")
    op.drop_table("map_regions")
