from sqlalchemy import Column, BigInteger, String, Integer, Float, Boolean, Index
from app.core.database import Base

class NodeStatusModel(Base):
    __tablename__ = "node_status"

    deviceId = Column(String(128), primary_key=True, index=True)
    displayName = Column(String(128), nullable=False)
    role = Column(String(64), nullable=False)
    batteryLevel = Column(Integer, nullable=False)
    needsHelp = Column(Boolean, nullable=False, default=False)
    latitude = Column(Float, nullable=True)
    longitude = Column(Float, nullable=True)
    timestamp = Column(BigInteger().with_variant(Integer, "sqlite"), nullable=False, index=True)
    organization_id = Column(String(64), nullable=False, default="org-default", server_default="org-default", index=True)

    __table_args__ = (
        Index("idx_node_status_timestamp_desc", timestamp.desc()),
    )

