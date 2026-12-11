from typing import Optional
from sqlalchemy import BigInteger, Boolean, Float, Index, Integer, String
from sqlalchemy.orm import Mapped, mapped_column
from app.core.database import Base


class SosPacketModel(Base):
    __tablename__ = "sos_packets"

    uuid: Mapped[str] = mapped_column(String(128), primary_key=True, index=True)
    senderId: Mapped[str] = mapped_column(String(128), nullable=False, index=True)
    senderName: Mapped[str] = mapped_column(String(128), nullable=False)
    emergencyType: Mapped[str] = mapped_column(String(64), nullable=False, index=True)
    severity: Mapped[int] = mapped_column(Integer, nullable=False, index=True)
    latitude: Mapped[Optional[float]] = mapped_column(Float, nullable=True)
    longitude: Mapped[Optional[float]] = mapped_column(Float, nullable=True)
    gpsFixAvailable: Mapped[Optional[bool]] = mapped_column(Boolean, default=True)
    message: Mapped[str] = mapped_column(String(4096), nullable=False)
    timestamp: Mapped[int] = mapped_column(BigInteger().with_variant(Integer, "sqlite"), nullable=False, index=True)
    status: Mapped[str] = mapped_column(String(32), nullable=False, default="PENDING", index=True)
    hopCount: Mapped[Optional[int]] = mapped_column(Integer, default=0)
    originChannel: Mapped[Optional[str]] = mapped_column(String(32), nullable=True, default="DIRECT_CLOUD")
    gatewayDeviceId: Mapped[Optional[str]] = mapped_column(String(128), nullable=True)
    relayDeviceId: Mapped[Optional[str]] = mapped_column(String(128), nullable=True)
    meshAckAt: Mapped[Optional[int]] = mapped_column(BigInteger().with_variant(Integer, "sqlite"), nullable=True)
    organization_id: Mapped[str] = mapped_column(String(64), nullable=False, default="org-default", server_default="org-default", index=True)

    __table_args__ = (
        Index("idx_sos_packets_timestamp_desc", timestamp.desc()),
        Index("idx_sos_packets_severity_desc", severity.desc()),
    )
