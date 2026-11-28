"""Database models for offline map region generation cache and per-device quotas."""

from sqlalchemy import BigInteger, Column, Float, Index, Integer, String, Text, UniqueConstraint
from app.core.database import Base

EPOCH_BIGINT = BigInteger().with_variant(Integer, "sqlite")


class MapRegionModel(Base):
    __tablename__ = "map_regions"

    id = Column(String(64), primary_key=True)  # e.g. cell_162_969_r20
    cell_id = Column(String(48), nullable=False, index=True)
    radius_km = Column(Integer, nullable=False)
    status = Column(String(24), nullable=False, default="queued", index=True)  # queued|building|ready|failed

    bbox_min_lat = Column(Float, nullable=False)
    bbox_min_lon = Column(Float, nullable=False)
    bbox_max_lat = Column(Float, nullable=False)
    bbox_max_lon = Column(Float, nullable=False)

    file_rel_path = Column(String(256), nullable=True)
    size_bytes = Column(EPOCH_BIGINT, nullable=False, default=0)
    sha256 = Column(String(64), nullable=True)
    etag = Column(String(128), nullable=True)
    data_version = Column(String(64), nullable=False, default="india-v1")
    error_message = Column(Text, nullable=True)
    attempts = Column(Integer, nullable=False, default=0)
    requested_by_device_id = Column(String(128), nullable=True)

    created_at = Column(EPOCH_BIGINT, nullable=False)
    updated_at = Column(EPOCH_BIGINT, nullable=False)
    last_accessed_at = Column(EPOCH_BIGINT, nullable=False, index=True)
    expires_at = Column(EPOCH_BIGINT, nullable=True)

    __table_args__ = (
        Index("ix_map_regions_status_created", "status", "created_at"),
    )


class MapDeviceQuotaModel(Base):
    __tablename__ = "map_device_quotas"

    id = Column(Integer, primary_key=True, autoincrement=True)
    device_key = Column(String(128), nullable=False)
    day_bucket = Column(String(16), nullable=False)  # YYYY-MM-DD UTC
    request_count = Column(Integer, nullable=False, default=0)
    updated_at = Column(EPOCH_BIGINT, nullable=False)

    __table_args__ = (
        UniqueConstraint("device_key", "day_bucket", name="uq_map_device_quota_day"),
        Index("ix_map_device_quotas_key_day", "device_key", "day_bucket"),
    )
