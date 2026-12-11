"""Database models for offline map region generation cache and per-device quotas."""

from typing import Optional
from sqlalchemy import BigInteger, Float, Index, Integer, String, Text, UniqueConstraint
from sqlalchemy.orm import Mapped, mapped_column
from app.core.database import Base

EPOCH_BIGINT = BigInteger().with_variant(Integer, "sqlite")


class MapRegionModel(Base):
    __tablename__ = "map_regions"

    id: Mapped[str] = mapped_column(String(64), primary_key=True)  # e.g. cell_162_969_r20
    cell_id: Mapped[str] = mapped_column(String(48), nullable=False, index=True)
    radius_km: Mapped[int] = mapped_column(Integer, nullable=False)
    status: Mapped[str] = mapped_column(String(24), nullable=False, default="queued", index=True)  # queued|building|ready|failed

    bbox_min_lat: Mapped[float] = mapped_column(Float, nullable=False)
    bbox_min_lon: Mapped[float] = mapped_column(Float, nullable=False)
    bbox_max_lat: Mapped[float] = mapped_column(Float, nullable=False)
    bbox_max_lon: Mapped[float] = mapped_column(Float, nullable=False)

    file_rel_path: Mapped[Optional[str]] = mapped_column(String(256), nullable=True)
    size_bytes: Mapped[int] = mapped_column(EPOCH_BIGINT, nullable=False, default=0)
    sha256: Mapped[Optional[str]] = mapped_column(String(64), nullable=True)
    etag: Mapped[Optional[str]] = mapped_column(String(128), nullable=True)
    data_version: Mapped[str] = mapped_column(String(64), nullable=False, default="india-v1")
    error_message: Mapped[Optional[str]] = mapped_column(Text, nullable=True)
    attempts: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    requested_by_device_id: Mapped[Optional[str]] = mapped_column(String(128), nullable=True)

    created_at: Mapped[int] = mapped_column(EPOCH_BIGINT, nullable=False)
    updated_at: Mapped[int] = mapped_column(EPOCH_BIGINT, nullable=False)
    last_accessed_at: Mapped[int] = mapped_column(EPOCH_BIGINT, nullable=False, index=True)
    expires_at: Mapped[Optional[int]] = mapped_column(EPOCH_BIGINT, nullable=True)

    __table_args__ = (
        Index("ix_map_regions_status_created", "status", "created_at"),
    )


class MapDeviceQuotaModel(Base):
    __tablename__ = "map_device_quotas"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    device_key: Mapped[str] = mapped_column(String(128), nullable=False)
    day_bucket: Mapped[str] = mapped_column(String(16), nullable=False)  # YYYY-MM-DD UTC
    request_count: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    updated_at: Mapped[int] = mapped_column(EPOCH_BIGINT, nullable=False)

    __table_args__ = (
        UniqueConstraint("device_key", "day_bucket", name="uq_map_device_quota_day"),
        Index("ix_map_device_quotas_key_day", "device_key", "day_bucket"),
    )
