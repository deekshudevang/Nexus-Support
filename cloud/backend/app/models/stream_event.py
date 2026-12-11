from typing import Any, Optional
from sqlalchemy import BigInteger, Index, Integer, JSON, String
from sqlalchemy.orm import Mapped, mapped_column
from app.core.database import Base


class StreamEventModel(Base):
    __tablename__ = "stream_events"

    stream_seq: Mapped[int] = mapped_column(BigInteger().with_variant(Integer, "sqlite"), primary_key=True, autoincrement=True)
    event_id: Mapped[str] = mapped_column(String(128), unique=True, nullable=False, index=True)
    aggregate_type: Mapped[str] = mapped_column(String(64), nullable=False, index=True)
    aggregate_id: Mapped[str] = mapped_column(String(128), nullable=False, index=True)
    aggregate_version: Mapped[int] = mapped_column(Integer, nullable=False, default=1)
    event_type: Mapped[str] = mapped_column(String(64), nullable=False, index=True)
    payload: Mapped[dict[str, Any]] = mapped_column(JSON, nullable=False)
    occurred_at: Mapped[int] = mapped_column(Integer, nullable=False, index=True)
    published_at: Mapped[int] = mapped_column(Integer, nullable=False, index=True)
    actor_id: Mapped[Optional[str]] = mapped_column(String(128), nullable=True)
    organization_id: Mapped[str] = mapped_column(String(64), nullable=False, default="org-default", server_default="org-default", index=True)

    __table_args__ = (
        Index("ix_stream_events_cursor", stream_seq),
    )
