"""Transactional Outbox Processor & Gapless Stream Event Dispatcher."""

import asyncio
import logging
import time
from typing import List, Optional
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session

from app.models.outbox_event import OutboxEventModel
from app.models.stream_event import StreamEventModel
from app.services.alert_manager import alert_manager

logger = logging.getLogger("rescuemesh.outbox")


def process_outbox_batch(db: Session, limit: int = 50) -> List[dict]:
    """
    Publish a batch of pending outbox events into the gapless monotonic stream_events log.
    Dual-dialect compatible (works across SQLite and PostgreSQL).
    Returns list of published event dictionaries.
    """
    # Query pending outbox entries
    query = (
        db.query(OutboxEventModel)
        .filter(OutboxEventModel.published_at.is_(None))
        .order_by(OutboxEventModel.id.asc())
        .limit(limit)
    )

    # In PostgreSQL we can use with_for_update(skip_locked=True)
    if db.bind and db.bind.dialect.name == "postgresql":
        query = query.with_for_update(skip_locked=True)

    unprocessed = query.all()
    if not unprocessed:
        return []

    now = int(time.time())
    published_events = []

    for item in unprocessed:
        existing_stream = (
            db.query(StreamEventModel)
            .filter(StreamEventModel.event_id == item.event_id)
            .first()
        )
        if existing_stream is not None:
            item.published_at = existing_stream.published_at or now
            continue
        org_id = getattr(item, "organization_id", None) or (item.payload or {}).get("organization_id") or "org-default"
        stream_event = StreamEventModel(
            event_id=item.event_id,
            aggregate_type=item.aggregate_type,
            aggregate_id=item.aggregate_id,
            aggregate_version=item.aggregate_version,
            event_type=item.event_type,
            payload=item.payload,
            occurred_at=item.created_at,
            published_at=now,
            actor_id=item.payload.get("actor_id"),
            organization_id=org_id,
        )
        try:
            with db.begin_nested():
                db.add(stream_event)
                db.flush()  # Allocates monotonic stream_seq
        except IntegrityError:
            item.published_at = now
            continue

        item.published_at = now
        
        event_dict = {
            "type": "event",
            "stream_seq": stream_event.stream_seq,
            "event_id": stream_event.event_id,
            "event_type": stream_event.event_type,
            "aggregate_type": stream_event.aggregate_type,
            "aggregate_id": stream_event.aggregate_id,
            "organization_id": org_id,
            "payload": stream_event.payload,
            "occurred_at": stream_event.occurred_at,
        }
        published_events.append(event_dict)

    db.commit()

    # Schedule thread-safe non-blocking broadcast to WebSocket subscribers
    for evt in published_events:
        try:
            alert_manager.schedule_broadcast_event(evt)
        except Exception as e:
            logger.warning(f"Failed broadcast of event {evt['event_id']}: {e}")

    return published_events
