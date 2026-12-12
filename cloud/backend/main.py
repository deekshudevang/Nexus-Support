"""Nexus Support Gateway Backend — slim FastAPI application entrypoint & middleware assembly."""

from contextlib import asynccontextmanager
import ipaddress
import json
import logging
import math
import os
import time
import uuid
from typing import Any, Dict, List, Optional

from fastapi import FastAPI, Request, Response
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse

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
    STRICT_ENVIRONMENTS,
    TRUSTED_PROXY_IPS,
    _resolve_environment,
    build_csp_policy,
    validate_production_configuration,
    validate_push_configuration,
)
from app.core.legacy_db import get_db, get_migration_head, init_db
from opentelemetry.trace import SpanKind, Status, StatusCode
from app.core.observability import (
    actor_id_var,
    configure_structured_logging,
    configure_tracing,
    extract_trace_context,
    get_tracer,
    inject_trace_context,
    metrics_registry,
    normalize_metrics_path,
    organization_id_var,
    request_id_var,
    sanitize_request_id,
)
from app.core.rbac import should_use_secure_cookie
from app.core.redis_state import check_sliding_window_rate_limit, verify_redis_startup_or_fail_closed
from app.core.security import _ws_tickets, consume_ws_ticket, generate_ws_ticket
from app.api.health import router as health_router
from app.api.legacy_auth import (
    OperatorLoginRequest,
    UserCreateRequest,
    router as legacy_auth_router,
)
from app.api.gateway_sync import router as gateway_sync_router
from app.api.ws_stream import router as ws_stream_router
from app.api.v1.admin import router as admin_v1_router
from app.api.v1.app_version import router as app_version_v1_router
from app.api.v1.auth import router as auth_v1_router
from app.api.v1.devices import router as devices_v1_router
from app.api.v1.dispatch import router as dispatch_v1_router
from app.api.v1.events import router as events_v1_router
from app.api.v1.incidents import router as incidents_v1_router
from app.api.v1.maps import router as maps_v1_router
from app.api.v1.handover import router as handover_v1_router
from app.api.v1.interop import router as interop_v1_router
from app.services.alert_manager import alert_manager
from app.services.push_notification_service import push_fallback_service

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
)
configure_structured_logging()
configure_tracing()
logger = logging.getLogger("meshlink.backend")

if os.getenv("SKIP_IMPORT_INIT_DB", "0").strip() != "1":
    init_db()


@asynccontextmanager
async def lifespan(_app: FastAPI):
    if os.getenv("SKIP_IMPORT_INIT_DB", "0").strip() == "1":
        init_db()
    validate_push_configuration()
    if verify_redis_startup_or_fail_closed():
        alert_manager.start_pubsub()
    try:
        yield
    finally:
        await alert_manager.stop_pubsub()


ALLOWED_CORS_HEADERS = [
    "Authorization",
    "Content-Type",
    "Accept",
    "Origin",
    "X-CSRF-Token",
    "X-Requested-With",
    "X-Request-ID",
    "X-Gateway-Key",
    "X-Organization-Id",
    "X-Device-Id",
    "X-Device-Timestamp",
    "X-Device-Nonce",
    "X-Device-Signature",
    "X-Ack-Assignment-Ids",
    "X-Assignment-Updates",
    "Idempotency-Key",
]

# ── Rate Limiting & Security Headers Middleware ──────────────────────────────
_ip_request_history: Dict[str, List[float]] = {}
_auth_request_history: Dict[str, List[float]] = {}
AUTH_RATE_LIMIT_REQUESTS = int(os.getenv("AUTH_RATE_LIMIT_REQUESTS", "10"))
AUTH_RATE_LIMIT_WINDOW_SEC = int(os.getenv("AUTH_RATE_LIMIT_WINDOW_SEC", "60"))
MAX_REQUEST_BODY_BYTES = int(os.getenv("MAX_REQUEST_BODY_BYTES", str(4 * 1024 * 1024)))
_AUTH_RATE_LIMITED_PATHS = frozenset({
    "/api/v1/auth/login",
    "/api/auth/token",
    "/api/auth/register",
})

CSP_POLICY = build_csp_policy(IS_DEV)


def _is_trusted_proxy(host: str) -> bool:
    if not host or not TRUSTED_PROXY_IPS:
        return False
    if host in TRUSTED_PROXY_IPS:
        return True
    try:
        ip_obj = ipaddress.ip_address(host)
    except ValueError:
        return False
    for entry in TRUSTED_PROXY_IPS:
        try:
            if "/" in entry:
                if ip_obj in ipaddress.ip_network(entry, strict=False):
                    return True
            elif ip_obj == ipaddress.ip_address(entry):
                return True
        except ValueError:
            continue
    return False


def _resolve_client_ip(request: Request) -> str:
    peer_host = request.client.host if request.client and request.client.host else "unknown"
    if not _is_trusted_proxy(peer_host):
        return peer_host
    xff = request.headers.get("x-forwarded-for", "").strip()
    if not xff:
        return peer_host
    hops = [h.strip() for h in xff.split(",") if h.strip()]
    for hop in reversed(hops):
        if not _is_trusted_proxy(hop):
            return hop
    return hops[0]


def _attach_correlation_headers(resp: Response, req_id: str) -> Response:
    resp.headers["X-Request-ID"] = req_id
    carrier: Dict[str, str] = {}
    inject_trace_context(carrier)
    if "traceparent" in carrier:
        resp.headers["traceparent"] = carrier["traceparent"]
    return resp


async def rate_limit_middleware(request: Request, call_next):
    req_id = sanitize_request_id(request.headers.get("x-request-id")) or uuid.uuid4().hex[:16]
    req_token = request_id_var.set(req_id)
    actor_token = actor_id_var.set("-")
    org_token = organization_id_var.set("-")
    started = time.perf_counter()
    path = request.url.path
    norm_path = normalize_metrics_path(path)
    parent_ctx = extract_trace_context(request.headers)
    tracer = get_tracer("meshlink.backend")
    with tracer.start_as_current_span(
        f"HTTP {request.method.upper()} {norm_path}",
        context=parent_ctx,
        kind=SpanKind.SERVER,
        attributes={
            "http.request.method": request.method.upper(),
            "url.path": norm_path,
            "meshlink.request_id": req_id,
        },
    ) as span:
        try:
            if path.startswith("/health") or path in ("/healthz", "/readyz", "/metrics"):
                resp = await call_next(request)
            else:
                raw_content_length = request.headers.get("content-length")
                if raw_content_length is not None:
                    try:
                        if int(raw_content_length) > MAX_REQUEST_BODY_BYTES:
                            resp = Response(
                                content=json.dumps({"detail": "Request payload exceeds maximum allowed size"}),
                                status_code=413,
                                media_type="application/json",
                            )
                            span.set_attribute("http.response.status_code", 413)
                            return _attach_correlation_headers(resp, req_id)
                    except ValueError:
                        resp = Response(
                            content=json.dumps({"detail": "Invalid Content-Length header"}),
                            status_code=400,
                            media_type="application/json",
                        )
                        span.set_attribute("http.response.status_code", 400)
                        return _attach_correlation_headers(resp, req_id)
                client_ip = _resolve_client_ip(request)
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
                        span.set_attribute("http.response.status_code", 429)
                        return _attach_correlation_headers(resp, req_id)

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
                    span.set_attribute("http.response.status_code", 429)
                    return _attach_correlation_headers(resp, req_id)

                resp = await call_next(request)

            elapsed = time.perf_counter() - started
            metrics_registry.record_request(request.method, path, resp.status_code, elapsed)
            span.set_attribute("http.response.status_code", resp.status_code)
            if resp.status_code >= 500:
                span.set_status(Status(StatusCode.ERROR, f"HTTP {resp.status_code}"))
            _attach_correlation_headers(resp, req_id)
            logger.info(
                "http_request",
                extra={
                    "request_id": req_id,
                    "actor_id": getattr(request.state, "actor_id", None) or actor_id_var.get("-"),
                    "organization_id": getattr(request.state, "organization_id", None) or organization_id_var.get("-"),
                    "method": request.method,
                    "path": path,
                    "status_code": resp.status_code,
                    "duration_ms": round(elapsed * 1000.0, 2),
                },
            )
            return resp
        except Exception as exc:
            span.record_exception(exc)
            span.set_status(Status(StatusCode.ERROR, str(exc)))
            raise
        finally:
            request_id_var.reset(req_token)
            actor_id_var.reset(actor_token)
            organization_id_var.reset(org_token)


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


def _mount_root_router(target_app: FastAPI, router) -> None:
    for route in router.routes:
        if hasattr(route, "dependency_overrides_provider"):
            route.dependency_overrides_provider = target_app
        target_app.router.routes.append(route)


def _sanitize_validation_detail(value: Any) -> Any:
    """Recursively scrub non-JSON floats (NaN/Inf) and raw bytes from validation errors."""
    if isinstance(value, float):
        return str(value) if (math.isnan(value) or math.isinf(value)) else value
    if isinstance(value, bytes):
        return value.decode("utf-8", errors="replace")
    if isinstance(value, dict):
        return {k: _sanitize_validation_detail(v) for k, v in value.items()}
    if isinstance(value, (list, tuple)):
        return [_sanitize_validation_detail(v) for v in value]
    if isinstance(value, BaseException):
        return str(value)
    return value


def create_app(environment: Optional[str] = None) -> FastAPI:
    env = _resolve_environment(environment) if environment is not None else _resolve_environment(ENVIRONMENT)
    target = FastAPI(
        title="Nexus Support Gateway Backend",
        version="1.0.0",
        docs_url="/docs" if env not in STRICT_ENVIRONMENTS else None,
        openapi_url="/openapi.json" if env not in STRICT_ENVIRONMENTS else None,
        redoc_url=None,
        lifespan=lifespan,
    )

    @target.exception_handler(RequestValidationError)
    async def validation_exception_handler(_request: Request, exc: RequestValidationError):
        return JSONResponse(
            status_code=422,
            content={"detail": _sanitize_validation_detail(exc.errors())},
        )
    target.add_middleware(
        CORSMiddleware,
        allow_origins=CORS_ORIGINS,
        allow_credentials=True,
        allow_methods=["GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"],
        allow_headers=ALLOWED_CORS_HEADERS,
    )
    target.middleware("http")(rate_limit_middleware)
    target.middleware("http")(security_headers_middleware)
    _mount_root_router(target, health_router)
    _mount_root_router(target, legacy_auth_router)
    _mount_root_router(target, gateway_sync_router)
    _mount_root_router(target, ws_stream_router)
    target.include_router(auth_v1_router, prefix="/api/v1")
    target.include_router(devices_v1_router, prefix="/api/v1")
    target.include_router(incidents_v1_router, prefix="/api/v1")
    target.include_router(dispatch_v1_router, prefix="/api/v1")
    target.include_router(events_v1_router, prefix="/api/v1")
    target.include_router(admin_v1_router, prefix="/api/v1")
    target.include_router(maps_v1_router, prefix="/api/v1")
    target.include_router(handover_v1_router, prefix="/api/v1")
    target.include_router(interop_v1_router, prefix="/api/v1")
    target.include_router(app_version_v1_router, prefix="/api/v1")
    return target


app = create_app(ENVIRONMENT)

__all__ = [
    "app",
    "alert_manager",
    "DATABASE_PATH",
    "DATABASE_URL",
    "GATEWAY_API_KEYS",
    "JWT_SECRET",
    "OPERATOR_TOKENS",
    "REDIS_URL",
    "REVOKED_CREDENTIALS",
    "init_db",
    "get_db",
    "get_migration_head",
    "generate_ws_ticket",
    "consume_ws_ticket",
    "_ws_tickets",
    "validate_production_configuration",
    "_ip_request_history",
    "_auth_request_history",
    "AUTH_RATE_LIMIT_REQUESTS",
    "push_fallback_service",
    "OperatorLoginRequest",
    "UserCreateRequest",
]

if __name__ == "__main__":
    import uvicorn

    uvicorn.run(
        "main:app",
        host="0.0.0.0",
        port=8000,
        reload=os.getenv("UVICORN_RELOAD", "0").strip() == "1",
    )
