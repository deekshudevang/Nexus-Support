"""Shift handover logbook ORM model."""

from typing import Optional
from sqlalchemy import BigInteger, Index, Integer, String, Text
from sqlalchemy.orm import Mapped, mapped_column

from app.core.database import Base

EPOCH_BIGINT = BigInteger().with_variant(Integer, "sqlite")


class ShiftHandoverModel(Base):
    __tablename__ = "shift_handovers"

    id: Mapped[str] = mapped_column(String(64), primary_key=True, index=True)
    organization_id: Mapped[str] = mapped_column(String(64), nullable=False, default="org-default", index=True)
    author_actor_id: Mapped[str] = mapped_column(String(128), nullable=False)
    author_username: Mapped[str] = mapped_column(String(128), nullable=False)
    shift_label: Mapped[str] = mapped_column(String(64), nullable=False)
    summary: Mapped[str] = mapped_column(Text, nullable=False)
    critical_notes: Mapped[Optional[str]] = mapped_column(Text, nullable=True)
    open_incidents_count: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    active_responders_count: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    created_at: Mapped[int] = mapped_column(EPOCH_BIGINT, nullable=False, index=True)

    __table_args__ = (
        Index("ix_shift_handovers_org_created", organization_id, created_at.desc()),
    )
