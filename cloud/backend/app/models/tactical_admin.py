"""Models for custom dispatch roles and persisted tactical map sectors."""

from sqlalchemy import Boolean, Column, Integer, JSON, String, UniqueConstraint
from app.core.database import Base


class CustomRoleModel(Base):
    __tablename__ = "custom_roles"

    id = Column(String(128), primary_key=True, index=True)
    name = Column(String(32), nullable=False)
    description = Column(String(256), nullable=False, default="")
    organization_id = Column(String(64), nullable=False, default="org-default", index=True)
    is_archived = Column(Boolean, nullable=False, default=False)
    created_by = Column(String(128), nullable=False)
    created_at = Column(Integer, nullable=False)
    updated_at = Column(Integer, nullable=False)

    __table_args__ = (
        UniqueConstraint("organization_id", "name", name="uq_custom_roles_org_name"),
    )


class TacticalSectorModel(Base):
    __tablename__ = "tactical_sectors"

    id = Column(String(128), primary_key=True, index=True)
    label = Column(String(64), nullable=False)
    sector_type = Column(String(32), nullable=False)  # EVACUATION | EXCLUSION | LZ | TRIAGE
    geometry = Column(JSON, nullable=False)
    organization_id = Column(String(64), nullable=False, default="org-default", index=True)
    author = Column(String(128), nullable=False)
    created_at = Column(Integer, nullable=False)
