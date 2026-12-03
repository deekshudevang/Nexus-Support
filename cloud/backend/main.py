"""MeshLink Gateway Backend — slim FastAPI application entrypoint & middleware assembly."""

import asyncio
from contextlib import asynccontextmanager
import json
import logging
import os
import time
import uuid
from typing import Dict, List

from fastapi import FastAPI, Request, Response
from fastapi.middleware.cors import CORSMiddleware

from app.core.config import (
    CORS_ORIGINS,
    DATABASE_PATH,
    DATABASE_URL,
    ENVIRONMENT,
    GATEWAY_API_KEYS,
    IS_DEV,
    JWT_SECRET,
    OPERATOR_TOKENS,
    RATE_LIMIT_REQUESTS,
    RATE_LIMIT_WINDOW_SEC,
    REDIS_URL,
    REVOKED_CREDENTIALS,
    validate_production_configuration,
    validate_push_configuration,
)
from app.core.legacy_db import get_db, get_migration_head, init_db
from app.core.observability import (
    configure_structured_logging,
    metrics_registry,
    request_id_var,
    sanitize_request_id,
)
from app.core.rbac import should_use_secure_cookie
from app.core.redis_state import check_sliding_window_rate_limit, verify_redis_startup_or_fail_closed
from app.core.security import _ws_tickets, consume_ws_ticket, generate_ws_ticket
from app.services.alert_manager import alert_manager
from app.services.push_notification_service import push_fallback_service

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
)
configure_structured_logging()
logger = logging.getLogger("meshlink.backend")

init_db()


@asynccontextmanager
async def lifespan(_app: FastAPI):
    validate_push_configuration()
    if verify_redis_startup_or_fail_closed():
        alert_manager.start_pubsub()
    try:
        yield
    finally:
        await alert_manager.stop_pubsub()


app = FastAPI(
    title="MeshLink Gateway Backend",
    version="1.0.0",
    docs_url="/docs" if ENVIRONMENT != "production" else None,
    redoc_url=None,
    lifespan=lifespan,
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=CORS_ORIGINS,
    allow_credentials=True,
    allow_methods=["GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"],
    allow_headers=["*"],
)

# ── Rate Limiting & Security Headers Middleware ──────────────────────────────
_ip_request_history: Dict[str, List[float]] = {}
_auth_request_history: Dict[str, List[float]] = {}
_ip_lock = asyncio.Lock() if hasattr(asyncio, "Lock") else None
AUTH_RATE_LIMIT_REQUESTS = int(os.getenv("AUTH_RATE_LIMIT_REQUESTS", "10"))
AUTH_RATE_LIMIT_WINDOW_SEC = int(os.getenv("AUTH_RATE_LIMIT_WINDOW_SEC", "60"))
_AUTH_RATE_LIMITED_PATHS = frozenset({
    "/api/v1/auth/login",
    "/api/auth/token",
    "/api/auth/register",
})

_CSP_CONNECT_SRC = (
    "'self' https: wss: http://localhost:8000 ws://localhost:8000 http://127.0.0.1:8000 ws://127.0.0.1:8000"
    if IS_DEV
    else "'self' https: wss:"
)

CSP_POLICY = (
    "default-src 'self'; "
    "script-src 'self'; "
    "style-src 'self' 'unsafe-inline'; "
    "img-src 'self' data: blob: https://*.tile.openstreetmap.org https://*.tile.opentopomap.org https://server.arcgisonline.com; "
    f"connect-src {_CSP_CONNECT_SRC}; "
    "font-src 'self' data:; "
    "object-src 'none'; "
    "base-uri 'self'; "
    "frame-ancestors 'none'"
)


@app.middleware("http")
async def rate_limit_middleware(request: Request, call_next):
    req_id = sanitize_request_id(request.headers.get("x-request-id")) or uuid.uuid4().hex[:16]
    token = request_id_var.set(req_id)
    started = time.perf_counter()
    try:
        path = request.url.path
        if path.startswith("/health") or path in ("/healthz", "/readyz", "/metrics"):
            resp = await call_next(request)
        else:
            client_ip = request.client.host if request.client else "unknown"
            if path in _AUTH_RATE_LIMITED_PATHS and request.method.upper() == "POST":
                auth_key = f"auth:{client_ip}:{path}"
                auth_allowed, _ = check_sliding_window_rate_limit(
                    bucket=auth_key,
                    limit=AUTH_RATE_LIMIT_REQUESTS,
                    window_sec=AUTH_RATE_LIMIT_WINDOW_SEC,
                    in_memory_store=_auth_request_history,
                )
                if not auth_allowed:
                    logger.warning("Auth rate limit exceeded for %s on %s", client_ip, path)
                    resp = Response(
                        content=json.dumps({"detail": "Too many authentication attempts. Please retry later."}),
                        status_code=429,
                        media_type="application/json",
                        headers={"Retry-After": str(AUTH_RATE_LIMIT_WINDOW_SEC)},
                    )
                    resp.headers["X-Request-ID"] = req_id
                    return resp

            ip_allowed, _ = check_sliding_window_rate_limit(
                bucket=f"ip:{client_ip}",
                limit=RATE_LIMIT_REQUESTS,
                window_sec=RATE_LIMIT_WINDOW_SEC,
                in_memory_store=_ip_request_history,
            )
            if not ip_allowed:
                logger.warning("Rate limit exceeded for client %s", client_ip)
                resp = Response(
                    content=json.dumps({"detail": "Rate limit exceeded. Please try again later."}),
                    status_code=429,
                    media_type="application/json",
                )
                resp.headers["X-Request-ID"] = req_id
                return resp

            resp = await call_next(request)

        elapsed = time.perf_counter() - started
        metrics_registry.record_request(request.method, path, resp.status_code, elapsed)
        resp.headers["X-Request-ID"] = req_id
        logger.info(
            "http_request",
            extra={
                "request_id": req_id,
                "method": request.method,
                "path": path,
                "status_code": resp.status_code,
                "duration_ms": round(elapsed * 1000.0, 2),
            },
        )
        return resp
    finally:
        request_id_var.reset(token)


@app.middleware("http")
async def security_headers_middleware(request: Request, call_next):
    response = await call_next(request)
    response.headers.setdefault("Content-Security-Policy", CSP_POLICY)
    response.headers.setdefault("X-Content-Type-Options", "nosniff")
    response.headers.setdefault("X-Frame-Options", "DENY")
    response.headers.setdefault("Referrer-Policy", "strict-origin-when-cross-origin")
    response.headers.setdefault("Permissions-Policy", "geolocation=(self), camera=(), microphone=(), payment=()")
    response.headers.setdefault("Cross-Origin-Opener-Policy", "same-origin")
    if should_use_secure_cookie(request):
        response.headers.setdefault("Strict-Transport-Security", "max-age=31536000; includeSubDomains")
    return response


# ── Mount Focused Routers (v1 + legacy + WebSocket) ──────────────────────────
from app.api.health import router as health_router
from app.api.legacy_auth import (
    OperatorLoginRequest,
    UserCreateRequest,
    router as legacy_auth_router,
    verify_gateway_write,
    verify_operator_read,
    verify_sync_write,
)
from app.api.gateway_sync import router as gateway_sync_router
from app.api.ws_stream import router as ws_stream_router
from app.api.v1.admin import router as admin_v1_router
from app.api.v1.auth import router as auth_v1_router
from app.api.v1.devices import router as devices_v1_router
from app.api.v1.dispatch import router as dispatch_v1_router
from app.api.v1.events import router as events_v1_router
from app.api.v1.incidents import router as incidents_v1_router
from app.api.v1.maps import router as maps_v1_router
from app.api.v1.handover import router as handover_v1_router

def _mount_root_router(target_app: FastAPI, router) -> None:
    for route in router.routes:
        if hasattr(route, "dependency_overrides_provider"):
            route.dependency_overrides_provider = target_app
        target_app.router.routes.append(route)


_mount_root_router(app, health_router)
_mount_root_router(app, legacy_auth_router)
_mount_root_router(app, gateway_sync_router)
_mount_root_router(app, ws_stream_router)
app.include_router(auth_v1_router, prefix="/api/v1")
app.include_router(devices_v1_router, prefix="/api/v1")
app.include_router(incidents_v1_router, prefix="/api/v1")
app.include_router(dispatch_v1_router, prefix="/api/v1")
app.include_router(events_v1_router, prefix="/api/v1")
app.include_router(admin_v1_router, prefix="/api/v1")
app.include_router(maps_v1_router, prefix="/api/v1")
app.include_router(handover_v1_router, prefix="/api/v1")

__all__ = [
    "app",
    "init_db",
    "get_db",
    "get_migration_head",
    "generate_ws_ticket",
    "consume_ws_ticket",
    "_ws_tickets",
    "validate_production_configuration",
    "verify_operator_read",
    "verify_gateway_write",
    "verify_sync_write",
    "_ip_request_history",
    "_auth_request_history",
    "AUTH_RATE_LIMIT_REQUESTS",
    "push_fallback_service",
    "OperatorLoginRequest",
    "UserCreateRequest",
]

if __name__ == "__main__":
    import uvicorn

    uvicorn.run("main:app", host="0.0.0.0", port=8000, reload=True)
