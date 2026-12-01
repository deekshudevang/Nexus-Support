"""Shift handover logbook ORM model."""

from sqlalchemy import BigInteger, Column, Index, Integer, String, Text

from app.core.database import Base

EPOCH_BIGINT = BigInteger().with_variant(Integer, "sqlite")


class ShiftHandoverModel(Base):
    __tablename__ = "shift_handovers"

    id = Column(String(64), primary_key=True, index=True)
    organization_id = Column(String(64), nullable=False, default="org-default", index=True)
    author_actor_id = Column(String(128), nullable=False)
    author_username = Column(String(128), nullable=False)
    shift_label = Column(String(64), nullable=False)
    summary = Column(Text, nullable=False)
    critical_notes = Column(Text, nullable=True)
    open_incidents_count = Column(Integer, nullable=False, default=0)
    active_responders_count = Column(Integer, nullable=False, default=0)
    created_at = Column(EPOCH_BIGINT, nullable=False, index=True)

    __table_args__ = (
        Index("ix_shift_handovers_org_created", organization_id, created_at.desc()),
    )
