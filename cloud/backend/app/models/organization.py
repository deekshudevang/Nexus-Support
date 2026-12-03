from sqlalchemy import BigInteger, Column, Integer, String
from app.core.database import Base


class OrganizationModel(Base):
    __tablename__ = "organizations"

    id = Column(String(64), primary_key=True, index=True)
    name = Column(String(128), nullable=False)
    slug = Column(String(64), unique=True, nullable=False, index=True)
    status = Column(String(32), nullable=False, default="active")
    max_ws_connections = Column(Integer, nullable=False, default=25)
    max_devices = Column(Integer, nullable=False, default=500)
    created_at = Column(BigInteger().with_variant(Integer, "sqlite"), nullable=False, default=0)
