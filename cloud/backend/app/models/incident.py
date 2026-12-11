from typing import Optional
from sqlalchemy import BigInteger, CheckConstraint, Float, Index, Integer, Sequence, String, Text
from sqlalchemy.orm import Mapped, mapped_column
from app.core.database import Base

incident_number_seq = Sequence("incident_number_seq", start=1001)


class IncidentModel(Base):
    __tablename__ = "incidents"

    id: Mapped[str] = mapped_column(String(128), primary_key=True, index=True)
    incident_number: Mapped[Optional[int]] = mapped_column(Integer, incident_number_seq, unique=True, nullable=True)
    title: Mapped[str] = mapped_column(String(256), nullable=False)
    description: Mapped[str] = mapped_column(Text, nullable=False, default="")
    category: Mapped[str] = mapped_column(String(64), nullable=False, default="OTHER", index=True)
    priority: Mapped[int] = mapped_column(Integer, nullable=False, default=3, index=True)
    severity: Mapped[int] = mapped_column(Integer, nullable=False, default=3, index=True)
    status: Mapped[str] = mapped_column(String(32), nullable=False, default="REPORTED", index=True)
    organization_id: Mapped[str] = mapped_column(String(64), nullable=False, default="org-default", index=True)
    source: Mapped[str] = mapped_column(String(64), nullable=False, default="OPERATOR", index=True)
    origin_channel: Mapped[Optional[str]] = mapped_column(String(32), nullable=True, default="MANUAL")
    gateway_device_id: Mapped[Optional[str]] = mapped_column(String(128), nullable=True)
    relay_device_id: Mapped[Optional[str]] = mapped_column(String(128), nullable=True)
    mesh_ack_at: Mapped[Optional[int]] = mapped_column(BigInteger().with_variant(Integer, "sqlite"), nullable=True)
    reporter_name: Mapped[Optional[str]] = mapped_column(String(128), nullable=True)
    reporter_contact: Mapped[Optional[str]] = mapped_column(String(128), nullable=True)
    latitude: Mapped[Optional[float]] = mapped_column(Float, nullable=True)
    longitude: Mapped[Optional[float]] = mapped_column(Float, nullable=True)
    location_accuracy_m: Mapped[Optional[float]] = mapped_column(Float, nullable=True)
    location_description: Mapped[Optional[str]] = mapped_column(String(512), nullable=True)
    commander_id: Mapped[Optional[str]] = mapped_column(String(128), nullable=True, index=True)
    version: Mapped[int] = mapped_column(Integer, nullable=False, default=1)
    created_at: Mapped[int] = mapped_column(BigInteger().with_variant(Integer, "sqlite"), nullable=False, index=True)
    updated_at: Mapped[int] = mapped_column(BigInteger().with_variant(Integer, "sqlite"), nullable=False)
    resolved_at: Mapped[Optional[int]] = mapped_column(BigInteger().with_variant(Integer, "sqlite"), nullable=True)

    __table_args__ = (
        CheckConstraint(
            "(latitude IS NULL AND longitude IS NULL) OR (latitude >= -90.0 AND latitude <= 90.0 AND longitude >= -180.0 AND longitude <= 180.0)",
            name="ck_incidents_coordinates_valid",
        ),
        Index("ix_incidents_status_priority_created", status, priority, created_at.desc()),
    )
