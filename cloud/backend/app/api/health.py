"""Health & readiness endpoints."""

import json
import logging
import time

from fastapi import APIRouter, Response, status
from sqlalchemy import text

from app.core.config import ENVIRONMENT
from app.core.legacy_db import get_migration_head

logger = logging.getLogger("meshlink.backend")
router = APIRouter(tags=["Health"])


@router.get("/health")
def health():
    db_connected = False
    try:
        from app.core.database import SessionLocal

        with SessionLocal() as session:
            session.execute(text("SELECT 1"))
            db_connected = True
    except Exception:
        db_connected = False

    return {
        "status": "ok" if db_connected else "degraded",
        "version": "1.0.0",
        "environment": ENVIRONMENT,
        "database_connected": db_connected,
        "migration_head": get_migration_head(),
        "timestamp": int(time.time()),
        "service": "MeshLink Gateway Backend",
    }


@router.get("/health/ready")
def health_ready():
    """Readiness probe verifying database connectivity and measuring outbox publishing lag."""
    from app.core.database import SessionLocal, engine
    from app.models.outbox_event import OutboxEventModel

    db_status = "UNKNOWN"
    outbox_lag = 0
    errors = []

    session = None
    try:
        session = SessionLocal()
        session.execute(text("SELECT 1"))
        db_status = "OK"
        try:
            outbox_lag = session.query(OutboxEventModel).filter(OutboxEventModel.published_at.is_(None)).count()
        except Exception as oe:
            logger.warning("Could not query outbox lag: %s", str(oe))
            outbox_lag = 0
    except Exception as e:
        logger.error("Readiness check failed: %s", str(e))
        db_status = "ERROR"
        errors.append(str(e))
    finally:
        if session:
            session.close()

    if db_status != "OK":
        return Response(
            content=json.dumps({
                "status": "NOT_READY",
                "database": db_status,
                "database_engine": getattr(engine, "name", "unknown"),
                "outbox_lag": None,
                "errors": errors,
                "environment": ENVIRONMENT,
                "timestamp": int(time.time()),
                "service": "MeshLink Gateway Backend",
            }),
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            media_type="application/json",
        )

    return {
        "status": "READY",
        "database": "OK",
        "database_engine": getattr(engine, "name", "unknown"),
        "outbox_lag": outbox_lag,
        "environment": ENVIRONMENT,
        "timestamp": int(time.time()),
        "service": "MeshLink Gateway Backend",
    }
