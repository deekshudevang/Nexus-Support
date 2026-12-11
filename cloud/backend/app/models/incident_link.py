from typing import Optional
from sqlalchemy import ForeignKey, Index, Integer, String
from sqlalchemy.orm import Mapped, mapped_column
from app.core.database import Base


class IncidentLinkModel(Base):
    __tablename__ = "incident_links"

    id: Mapped[str] = mapped_column(String(128), primary_key=True, index=True)
    incident_id: Mapped[str] = mapped_column(String(128), ForeignKey("incidents.id", ondelete="CASCADE"), nullable=False, index=True)
    target_incident_id: Mapped[str] = mapped_column(String(128), ForeignKey("incidents.id", ondelete="CASCADE"), nullable=False, index=True)
    link_type: Mapped[str] = mapped_column(String(32), nullable=False, default="SUGGESTED_DUPLICATE")
    reason: Mapped[str] = mapped_column(String(512), nullable=False, default="")
    reviewer_id: Mapped[Optional[str]] = mapped_column(String(128), nullable=True)
    created_at: Mapped[int] = mapped_column(Integer, nullable=False)

    __table_args__ = (
        Index("ix_incident_links_pair", incident_id, target_incident_id),
    )
