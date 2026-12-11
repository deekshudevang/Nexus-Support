from typing import Optional
from sqlalchemy import BigInteger, Float, ForeignKey, Index, Integer, JSON, String
from sqlalchemy.orm import Mapped, mapped_column
from app.core.database import Base


class ResponderModel(Base):
    __tablename__ = "responders"

    id: Mapped[str] = mapped_column(String(128), primary_key=True, index=True)
    user_id: Mapped[Optional[int]] = mapped_column(Integer, ForeignKey("users.id", ondelete="SET NULL"), nullable=True, index=True)
    callsign: Mapped[str] = mapped_column(String(64), nullable=False)
    organization_id: Mapped[str] = mapped_column(String(64), nullable=False, default="org-default", index=True)
    responder_type: Mapped[str] = mapped_column(String(64), nullable=False, default="SAR")
    skills: Mapped[list[str]] = mapped_column(JSON, default=list, nullable=False)
    team_id: Mapped[Optional[str]] = mapped_column(String(128), ForeignKey("teams.id", ondelete="SET NULL"), nullable=True, index=True)
    availability: Mapped[str] = mapped_column(String(32), nullable=False, default="OFFLINE", index=True)
    last_latitude: Mapped[Optional[float]] = mapped_column(Float, nullable=True)
    last_longitude: Mapped[Optional[float]] = mapped_column(Float, nullable=True)
    location_accuracy_m: Mapped[Optional[float]] = mapped_column(Float, nullable=True)
    last_location_at: Mapped[Optional[int]] = mapped_column(BigInteger().with_variant(Integer, "sqlite"), nullable=True)
    device_id: Mapped[Optional[str]] = mapped_column(String(128), nullable=True, index=True)
    created_at: Mapped[int] = mapped_column(BigInteger().with_variant(Integer, "sqlite"), nullable=False)

    __table_args__ = (
        Index("ix_responders_availability_type", availability, responder_type),
    )
