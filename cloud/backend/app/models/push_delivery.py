"""Persistent push subscriptions, delivery tracking records, and dead-letter queue tables."""

from sqlalchemy import BigInteger, Boolean, Column, Integer, String, Text

from app.core.database import Base

EPOCH_BIGINT = BigInteger().with_variant(Integer, "sqlite")


class PushSubscriptionModel(Base):
    __tablename__ = "push_subscriptions"

    id = Column(String(64), primary_key=True, index=True)
    organization_id = Column(String(64), nullable=False, default="org-default", index=True)
    actor_id = Column(String(128), nullable=False, index=True)
    channel = Column(String(24), nullable=False, index=True)  # "fcm" | "webpush"
    token_or_endpoint = Column(Text, nullable=False, unique=True)
    p256dh = Column(Text, nullable=True)
    auth_secret = Column(Text, nullable=True)
    active = Column(Boolean, nullable=False, default=True)
    created_at = Column(EPOCH_BIGINT, nullable=False)
    updated_at = Column(EPOCH_BIGINT, nullable=False)


class PushDeliveryRecordModel(Base):
    __tablename__ = "push_delivery_records"

    id = Column(String(128), primary_key=True, index=True)
    message_id = Column(String(128), nullable=False, index=True)
    recipient = Column(String(128), nullable=False, index=True)
    channel = Column(String(24), nullable=False)  # "fcm" | "webpush" | "push"
    status = Column(String(32), nullable=False, index=True)  # PENDING_ACK | ACKNOWLEDGED | EXPIRED | FAILED_DLQ
    attempt_count = Column(Integer, nullable=False, default=0)
    last_error = Column(Text, nullable=True)
    payload_json = Column(Text, nullable=False, default="{}")
    ack_signature = Column(Text, nullable=True)
    ack_fingerprint = Column(String(64), nullable=True, index=True)
    organization_id = Column(String(64), nullable=False, default="org-default", index=True)
    created_at = Column(EPOCH_BIGINT, nullable=False)
    updated_at = Column(EPOCH_BIGINT, nullable=False)
    acknowledged_at = Column(EPOCH_BIGINT, nullable=True)


class PushDeadLetterModel(Base):
    __tablename__ = "push_dead_letter_queue"

    id = Column(String(64), primary_key=True, index=True)
    delivery_id = Column(String(128), nullable=False, index=True)
    message_id = Column(String(128), nullable=False, index=True)
    recipient = Column(String(128), nullable=False)
    channel = Column(String(24), nullable=False)
    payload_json = Column(Text, nullable=False)
    attempts = Column(Integer, nullable=False, default=1)
    reason = Column(Text, nullable=False)
    organization_id = Column(String(64), nullable=False, default="org-default", index=True)
    failed_at = Column(EPOCH_BIGINT, nullable=False)
    replayed_at = Column(EPOCH_BIGINT, nullable=True)
    replayed_by = Column(String(128), nullable=True)
