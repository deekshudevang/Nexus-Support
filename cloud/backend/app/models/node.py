from typing import Optional
from sqlalchemy import BigInteger, Boolean, Float, Index, Integer, String
from sqlalchemy.orm import Mapped, mapped_column
from app.core.database import Base


class NodeStatusModel(Base):
    __tablename__ = "node_status"

    deviceId: Mapped[str] = mapped_column(String(128), primary_key=True, index=True)
    displayName: Mapped[str] = mapped_column(String(128), nullable=False)
    role: Mapped[str] = mapped_column(String(64), nullable=False)
    batteryLevel: Mapped[int] = mapped_column(Integer, nullable=False)
    needsHelp: Mapped[bool] = mapped_column(Boolean, nullable=False, default=False)
    latitude: Mapped[Optional[float]] = mapped_column(Float, nullable=True)
    longitude: Mapped[Optional[float]] = mapped_column(Float, nullable=True)
    timestamp: Mapped[int] = mapped_column(BigInteger().with_variant(Integer, "sqlite"), nullable=False, index=True)
    organization_id: Mapped[str] = mapped_column(String(64), nullable=False, default="org-default", server_default="org-default", index=True)

    __table_args__ = (
        Index("idx_node_status_timestamp_desc", timestamp.desc()),
    )
