"""Health & readiness endpoints."""

import json
import logging
import os
import secrets
import time
from typing import Optional

from fastapi import APIRouter, Header, HTTPException, Response, status
from sqlalchemy import text

from app.core import config as core_config
from app.core.config import ENVIRONMENT, REDIS_URL, STRICT_ENVIRONMENTS
from app.core.legacy_db import get_migration_head
from app.core.observability import metrics_registry
from app.core.redis_state import get_sync_redis
from app.services.alert_manager import alert_manager

logger = logging.getLogger("meshlink.backend")
router = APIRouter(tags=["Health & Observability"])


@router.get("/health")
@router.get("/healthz")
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
        "service": "Nexus Support Gateway Backend",
    }


@router.get("/health/ready")
@router.get("/readyz")
def health_ready():
    """Readiness probe verifying DB, Redis (when configured/prod), and outbox publishing lag."""
    from app.core.database import SessionLocal, engine
    from app.models.outbox_event import OutboxEventModel

    db_status = "UNKNOWN"
    redis_status = "DISABLED"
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

    if REDIS_URL or core_config.effective_environment() in STRICT_ENVIRONMENTS:
        try:
            client = get_sync_redis()
            if client is not None and client.ping():
                redis_status = "OK"
            else:
                redis_status = "ERROR"
                errors.append("Redis ping unavailable")
        except Exception as re_err:
            redis_status = "ERROR"
            errors.append(f"Redis ping failed: {re_err}")

    if db_status != "OK" or (core_config.effective_environment() in STRICT_ENVIRONMENTS and redis_status != "OK"):
        return Response(
            content=json.dumps({
                "status": "NOT_READY",
                "database": db_status,
                "redis": redis_status,
                "database_engine": getattr(engine, "name", "unknown"),
                "outbox_lag": None,
                "errors": errors,
                "environment": ENVIRONMENT,
                "timestamp": int(time.time()),
                "service": "Nexus Support Gateway Backend",
            }),
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            media_type="application/json",
        )

    return {
        "status": "READY",
        "database": "OK",
        "redis": redis_status,
        "database_engine": getattr(engine, "name", "unknown"),
        "outbox_lag": outbox_lag,
        "environment": ENVIRONMENT,
        "timestamp": int(time.time()),
        "service": "Nexus Support Gateway Backend",
    }


@router.get("/metrics")
def prometheus_metrics(authorization: Optional[str] = Header(None)):
    """Prometheus exposition metrics without PII, coordinates, or secrets."""
    configured_token = (os.getenv("METRICS_BEARER_TOKEN") or core_config.METRICS_BEARER_TOKEN or "").strip()
    token = ""
    if authorization and authorization.lower().startswith("bearer "):
        token = authorization[7:].strip()

    if configured_token:
        if not token or not secrets.compare_digest(token, configured_token):
            raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Metrics authentication required")
    elif core_config.effective_environment() in STRICT_ENVIRONMENTS:
        from app.core.database import SessionLocal
        from app.core.rbac import Permission, resolve_jwt_actor

        if not token or token.count(".") != 2:
            raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Metrics authentication required in production")
        with SessionLocal() as auth_db:
            actor = resolve_jwt_actor(token, auth_db)
            if not actor.has_permission(Permission.AUDIT_READ):
                raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Insufficient permissions for metrics")

    from app.core.database import SessionLocal
    from app.models.map_region import MapRegionModel
    from app.models.outbox_event import OutboxEventModel
    from app.models.push_delivery import PushDeadLetterModel

    db_up = False
    redis_up = False
    dlq_pending = 0
    outbox_unpublished = 0
    map_counts = {"queued": 0, "building": 0, "ready": 0, "failed": 0}

    try:
        with SessionLocal() as db:
            db.execute(text("SELECT 1"))
            db_up = True
            dlq_pending = db.query(PushDeadLetterModel).filter(PushDeadLetterModel.replayed_at.is_(None)).count()
            outbox_unpublished = db.query(OutboxEventModel).filter(OutboxEventModel.published_at.is_(None)).count()
            for st in ("queued", "building", "ready", "failed"):
                map_counts[st] = db.query(MapRegionModel).filter(MapRegionModel.status == st).count()
    except Exception:
        db_up = False

    try:
        r_client = get_sync_redis()
        redis_up = bool(r_client is not None and r_client.ping())
    except Exception:
        redis_up = False

    body = metrics_registry.render_prometheus(
        db_up=db_up,
        redis_up=redis_up,
        ws_connections=len(alert_manager.active_connections),
        dlq_pending=dlq_pending,
        outbox_unpublished=outbox_unpublished,
        map_counts=map_counts,
    )
    return Response(content=body, media_type="text/plain; version=0.0.4; charset=utf-8")
