"""add persistent push delivery, subscriptions, and DLQ tables

Revision ID: e8b2c4d6f8a0
Revises: d4f1a2b3c4e5
Create Date: 2026-12-01 20:00:00.000000

"""
from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa


revision: str = "e8b2c4d6f8a0"
down_revision: Union[str, Sequence[str], None] = "d4f1a2b3c4e5"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None

EPOCH_BIGINT = sa.BigInteger().with_variant(sa.Integer, "sqlite")


def upgrade() -> None:
    op.create_table(
        "push_subscriptions",
        sa.Column("id", sa.String(length=64), primary_key=True),
        sa.Column("organization_id", sa.String(length=64), nullable=False, server_default="org-default"),
        sa.Column("actor_id", sa.String(length=128), nullable=False),
        sa.Column("channel", sa.String(length=24), nullable=False),
        sa.Column("token_or_endpoint", sa.Text(), nullable=False, unique=True),
        sa.Column("p256dh", sa.Text(), nullable=True),
        sa.Column("auth_secret", sa.Text(), nullable=True),
        sa.Column("active", sa.Boolean(), nullable=False, server_default=sa.text("true")),
        sa.Column("created_at", EPOCH_BIGINT, nullable=False),
        sa.Column("updated_at", EPOCH_BIGINT, nullable=False),
    )
    op.create_index("ix_push_subscriptions_org", "push_subscriptions", ["organization_id"])
    op.create_index("ix_push_subscriptions_actor", "push_subscriptions", ["actor_id"])
    op.create_index("ix_push_subscriptions_channel", "push_subscriptions", ["channel"])

    op.create_table(
        "push_delivery_records",
        sa.Column("id", sa.String(length=128), primary_key=True),
        sa.Column("message_id", sa.String(length=128), nullable=False),
        sa.Column("recipient", sa.String(length=128), nullable=False),
        sa.Column("channel", sa.String(length=24), nullable=False),
        sa.Column("status", sa.String(length=32), nullable=False),
        sa.Column("attempt_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("last_error", sa.Text(), nullable=True),
        sa.Column("payload_json", sa.Text(), nullable=False, server_default="{}"),
        sa.Column("ack_signature", sa.Text(), nullable=True),
        sa.Column("ack_fingerprint", sa.String(length=64), nullable=True),
        sa.Column("organization_id", sa.String(length=64), nullable=False, server_default="org-default"),
        sa.Column("created_at", EPOCH_BIGINT, nullable=False),
        sa.Column("updated_at", EPOCH_BIGINT, nullable=False),
        sa.Column("acknowledged_at", EPOCH_BIGINT, nullable=True),
    )
    op.create_index("ix_push_delivery_records_message_id", "push_delivery_records", ["message_id"])
    op.create_index("ix_push_delivery_records_status", "push_delivery_records", ["status"])
    op.create_index("ix_push_delivery_records_org", "push_delivery_records", ["organization_id"])

    op.create_index(
        "ix_push_delivery_records_ack_fp",
        "push_delivery_records",
        ["ack_fingerprint"],
    )

    op.create_table(
        "push_dead_letter_queue",
        sa.Column("id", sa.String(length=64), primary_key=True),
        sa.Column("delivery_id", sa.String(length=128), nullable=False),
        sa.Column("message_id", sa.String(length=128), nullable=False),
        sa.Column("recipient", sa.String(length=128), nullable=False),
        sa.Column("channel", sa.String(length=24), nullable=False),
        sa.Column("payload_json", sa.Text(), nullable=False),
        sa.Column("attempts", sa.Integer(), nullable=False, server_default="1"),
        sa.Column("reason", sa.Text(), nullable=False),
        sa.Column("organization_id", sa.String(length=64), nullable=False, server_default="org-default"),
        sa.Column("failed_at", EPOCH_BIGINT, nullable=False),
        sa.Column("replayed_at", EPOCH_BIGINT, nullable=True),
        sa.Column("replayed_by", sa.String(length=128), nullable=True),
    )
    op.create_index("ix_push_dlq_message_id", "push_dead_letter_queue", ["message_id"])
    op.create_index("ix_push_dlq_org", "push_dead_letter_queue", ["organization_id"])


def downgrade() -> None:
    op.drop_index("ix_push_dlq_org", table_name="push_dead_letter_queue")
    op.drop_index("ix_push_dlq_message_id", table_name="push_dead_letter_queue")
    op.drop_table("push_dead_letter_queue")

    op.drop_index("ix_push_delivery_records_ack_fp", table_name="push_delivery_records")
    op.drop_index("ix_push_delivery_records_org", table_name="push_delivery_records")
    op.drop_index("ix_push_delivery_records_status", table_name="push_delivery_records")
    op.drop_index("ix_push_delivery_records_message_id", table_name="push_delivery_records")
    op.drop_table("push_delivery_records")

    op.drop_index("ix_push_subscriptions_channel", table_name="push_subscriptions")
    op.drop_index("ix_push_subscriptions_actor", table_name="push_subscriptions")
    op.drop_index("ix_push_subscriptions_org", table_name="push_subscriptions")
    op.drop_table("push_subscriptions")
