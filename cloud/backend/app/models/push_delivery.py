"""Persistent push subscriptions, delivery tracking records, and dead-letter queue tables."""

from typing import Optional
from sqlalchemy import BigInteger, Boolean, Integer, String, Text
from sqlalchemy.orm import Mapped, mapped_column

from app.core.database import Base

EPOCH_BIGINT = BigInteger().with_variant(Integer, "sqlite")


class PushSubscriptionModel(Base):
    __tablename__ = "push_subscriptions"

    id: Mapped[str] = mapped_column(String(64), primary_key=True, index=True)
    organization_id: Mapped[str] = mapped_column(String(64), nullable=False, default="org-default", index=True)
    actor_id: Mapped[str] = mapped_column(String(128), nullable=False, index=True)
    channel: Mapped[str] = mapped_column(String(24), nullable=False, index=True)  # "fcm" | "webpush"
    token_or_endpoint: Mapped[str] = mapped_column(Text, nullable=False, unique=True)
    p256dh: Mapped[Optional[str]] = mapped_column(Text, nullable=True)
    auth_secret: Mapped[Optional[str]] = mapped_column(Text, nullable=True)
    active: Mapped[bool] = mapped_column(Boolean, nullable=False, default=True)
    created_at: Mapped[int] = mapped_column(EPOCH_BIGINT, nullable=False)
    updated_at: Mapped[int] = mapped_column(EPOCH_BIGINT, nullable=False)


class PushDeliveryRecordModel(Base):
    __tablename__ = "push_delivery_records"

    id: Mapped[str] = mapped_column(String(128), primary_key=True, index=True)
    message_id: Mapped[str] = mapped_column(String(128), nullable=False, index=True)
    recipient: Mapped[str] = mapped_column(String(128), nullable=False, index=True)
    channel: Mapped[str] = mapped_column(String(24), nullable=False)  # "fcm" | "webpush" | "push"
    status: Mapped[str] = mapped_column(String(32), nullable=False, index=True)  # PENDING_ACK | ACKNOWLEDGED | EXPIRED | FAILED_DLQ
    attempt_count: Mapped[int] = mapped_column(Integer, nullable=False, default=0)
    last_error: Mapped[Optional[str]] = mapped_column(Text, nullable=True)
    payload_json: Mapped[str] = mapped_column(Text, nullable=False, default="{}")
    ack_signature: Mapped[Optional[str]] = mapped_column(Text, nullable=True)
    ack_fingerprint: Mapped[Optional[str]] = mapped_column(String(64), nullable=True, index=True)
    organization_id: Mapped[str] = mapped_column(String(64), nullable=False, default="org-default", index=True)
    created_at: Mapped[int] = mapped_column(EPOCH_BIGINT, nullable=False)
    updated_at: Mapped[int] = mapped_column(EPOCH_BIGINT, nullable=False)
    acknowledged_at: Mapped[Optional[int]] = mapped_column(EPOCH_BIGINT, nullable=True)


class PushDeadLetterModel(Base):
    __tablename__ = "push_dead_letter_queue"

    id: Mapped[str] = mapped_column(String(64), primary_key=True, index=True)
    delivery_id: Mapped[str] = mapped_column(String(128), nullable=False, index=True)
    message_id: Mapped[str] = mapped_column(String(128), nullable=False, index=True)
    recipient: Mapped[str] = mapped_column(String(128), nullable=False)
    channel: Mapped[str] = mapped_column(String(24), nullable=False)
    payload_json: Mapped[str] = mapped_column(Text, nullable=False)
    attempts: Mapped[int] = mapped_column(Integer, nullable=False, default=1)
    reason: Mapped[str] = mapped_column(Text, nullable=False)
    organization_id: Mapped[str] = mapped_column(String(64), nullable=False, default="org-default", index=True)
    failed_at: Mapped[int] = mapped_column(EPOCH_BIGINT, nullable=False)
    replayed_at: Mapped[Optional[int]] = mapped_column(EPOCH_BIGINT, nullable=True)
    replayed_by: Mapped[Optional[str]] = mapped_column(String(128), nullable=True)
