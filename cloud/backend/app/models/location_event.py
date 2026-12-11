from typing import Optional
from sqlalchemy import BigInteger, Float, Index, Integer, String
from sqlalchemy.orm import Mapped, mapped_column
from app.core.database import Base


class LocationEventModel(Base):
    __tablename__ = "location_events"

    event_id: Mapped[str] = mapped_column(String(128), primary_key=True, index=True)
    peer_id: Mapped[str] = mapped_column(String(128), nullable=False, index=True)
    latitude: Mapped[float] = mapped_column(Float, nullable=False)
    longitude: Mapped[float] = mapped_column(Float, nullable=False)
    accuracy: Mapped[float] = mapped_column(Float, nullable=False, default=0.0)
    timestamp: Mapped[int] = mapped_column(BigInteger().with_variant(Integer, "sqlite"), nullable=False, index=True)
    sequence_number: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    signature: Mapped[Optional[str]] = mapped_column(String(512), nullable=True, default="")
    public_key: Mapped[Optional[str]] = mapped_column(String(512), nullable=True, default="")
    sync_status: Mapped[int] = mapped_column(Integer, nullable=False, default=1)
    organization_id: Mapped[str] = mapped_column(String(64), nullable=False, default="org-default", index=True)

    __table_args__ = (
        Index("ix_location_events_peer_timestamp", peer_id, timestamp),
    )
