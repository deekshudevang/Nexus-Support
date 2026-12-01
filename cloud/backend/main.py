import asyncio
from contextlib import asynccontextmanager, contextmanager
import json
import logging
import os
import secrets
import time
import uuid
from typing import Dict, List, Optional, Set
from urllib.parse import urlparse

from fastapi import Depends, FastAPI, Header, HTTPException, Query, Request, Response, WebSocket, WebSocketDisconnect, status
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel, Field
from app.core.rbac import (
    AuthenticatedActor,
    clear_auth_cookies,
    extract_actor_token,
    set_auth_cookies,
    should_use_secure_cookie,
    validate_cookie_csrf,
    verify_gateway_actor,
)
from app.core.security import (
    hash_password,
    verify_password,
    generate_ws_ticket,
    consume_ws_ticket,
    _ws_tickets,
)
from app.services.alert_manager import alert_manager
from app.services.audit_service import record_audit_log, record_system_error
from app.services.outbox_publisher import process_outbox_batch
from app.services.push_notification_service import push_fallback_service

# ── Structured Logging Configuration (Never log tokens/secrets) ──────────────
logging.basicConfig(
    level=logging.INFO,
    format='%(asctime)s [%(levelname)s] %(name)s: %(message)s'
)
logger = logging.getLogger("meshlink.backend")

from app.core.config import (
    ENVIRONMENT,
    IS_DEV,
    DATABASE_PATH,
    DATABASE_URL,
    CORS_ORIGINS,
    GATEWAY_API_KEYS,
    OPERATOR_TOKENS,
    REVOKED_CREDENTIALS,
    JWT_SECRET,
    RATE_LIMIT_REQUESTS,
    RATE_LIMIT_WINDOW_SEC,
    REDIS_URL,
    validate_production_configuration,
    validate_push_configuration,
)
from app.core.redis_state import (
    check_sliding_window_rate_limit,
    verify_redis_startup_or_fail_closed,
)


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

# CORS configured with explicit allowlist (no wildcard in production)
app.add_middleware(
    CORSMiddleware,
    allow_origins=CORS_ORIGINS,
    allow_credentials=True,
    allow_methods=["GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"],
    allow_headers=["*"],
)

from app.api.v1.auth import router as auth_v1_router
from app.api.v1.devices import router as devices_v1_router
from app.api.v1.incidents import router as incidents_v1_router
from app.api.v1.dispatch import router as dispatch_v1_router
from app.api.v1.events import router as events_v1_router
from app.api.v1.admin import router as admin_v1_router
from app.api.v1.maps import router as maps_v1_router

app.include_router(auth_v1_router, prefix="/api/v1")
app.include_router(devices_v1_router, prefix="/api/v1")
app.include_router(incidents_v1_router, prefix="/api/v1")
app.include_router(dispatch_v1_router, prefix="/api/v1")
app.include_router(events_v1_router, prefix="/api/v1")
app.include_router(admin_v1_router, prefix="/api/v1")
app.include_router(maps_v1_router, prefix="/api/v1")

# ── Rate Limiter ─────────────────────────────────────────────────────────────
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

@app.middleware("http")
async def rate_limit_middleware(request: Request, call_next):
    # Skip health check from rate limiting
    if request.url.path.startswith("/health"):
        return await call_next(request)

    client_ip = request.client.host if request.client else "unknown"
    now = time.time()

    # Stricter rate limit on authentication & registration endpoints against brute force
    if request.url.path in _AUTH_RATE_LIMITED_PATHS and request.method.upper() == "POST":
        auth_key = f"auth:{client_ip}:{request.url.path}"
        auth_allowed, _ = check_sliding_window_rate_limit(
            bucket=auth_key,
            limit=AUTH_RATE_LIMIT_REQUESTS,
            window_sec=AUTH_RATE_LIMIT_WINDOW_SEC,
            in_memory_store=_auth_request_history,
        )
        if not auth_allowed:
            logger.warning("Auth rate limit exceeded for %s on %s", client_ip, request.url.path)
            return Response(
                content=json.dumps({"detail": "Too many authentication attempts. Please retry later."}),
                status_code=429,
                media_type="application/json",
                headers={"Retry-After": str(AUTH_RATE_LIMIT_WINDOW_SEC)},
            )

    ip_allowed, _ = check_sliding_window_rate_limit(
        bucket=f"ip:{client_ip}",
        limit=RATE_LIMIT_REQUESTS,
        window_sec=RATE_LIMIT_WINDOW_SEC,
        in_memory_store=_ip_request_history,
    )
    if not ip_allowed:
        logger.warning("Rate limit exceeded for client %s", client_ip)
        return Response(
            content=json.dumps({"detail": "Rate limit exceeded. Please try again later."}),
            status_code=429,
            media_type="application/json"
        )

    response = await call_next(request)
    return response


CSP_POLICY = (
    "default-src 'self'; "
    "script-src 'self'; "
    "style-src 'self' 'unsafe-inline'; "
    "img-src 'self' data: blob: https://*.tile.openstreetmap.org; "
    "connect-src 'self' https: wss: http://localhost:8000 ws://localhost:8000 http://127.0.0.1:8000 ws://127.0.0.1:8000; "
    "font-src 'self' data:; "
    "object-src 'none'; "
    "base-uri 'self'; "
    "frame-ancestors 'none'"
)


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

# ── Database Models & Unified Session Management ──────────────────────────────
from app.core.database import SessionLocal, get_db_session, engine, Base
from app.models.sos import SosPacketModel
from app.models.node import NodeStatusModel
from app.models.user import UserModel
from app.models.incident import IncidentModel
from app.models.incident_event import IncidentEventModel
from app.models.outbox_event import OutboxEventModel
from app.models.assignment import AssignmentModel
from app.models.responder import ResponderModel
from app.models.location_event import LocationEventModel
from app.models.push_delivery import (
    PushSubscriptionModel,
    PushDeliveryRecordModel,
    PushDeadLetterModel,
)
from app.models.map_region import MapRegionModel, MapDeviceQuotaModel

def _ensure_additive_columns_sqlite(target_engine):
    """Idempotently add backward-compatible columns on existing SQLite dev/test databases."""
    if target_engine.dialect.name != "sqlite":
        return
    from sqlalchemy import inspect, text
    inspector = inspect(target_engine)
    additions = {
        "sos_packets": {
            "originChannel": "VARCHAR(32)",
            "gatewayDeviceId": "VARCHAR(128)",
            "relayDeviceId": "VARCHAR(128)",
            "meshAckAt": "BIGINT",
        },
        "incidents": {
            "origin_channel": "VARCHAR(32)",
            "gateway_device_id": "VARCHAR(128)",
            "relay_device_id": "VARCHAR(128)",
            "mesh_ack_at": "BIGINT",
        },
        "audit_logs": {
            "organization_id": "VARCHAR(64) DEFAULT 'org-default'",
        },
    }
    with target_engine.begin() as conn:
        for table_name, cols in additions.items():
            if not inspector.has_table(table_name):
                continue
            existing = {c["name"] for c in inspector.get_columns(table_name)}
            for col_name, col_type in cols.items():
                if col_name not in existing:
                    conn.execute(text(f"ALTER TABLE {table_name} ADD COLUMN {col_name} {col_type}"))

def _get_target_engine(target: Optional[str] = None):
    if DATABASE_URL.startswith("postgresql"):
        return engine
    target_path = target or DATABASE_PATH
    if target_path and target_path != "meshlink_sync.db":
        from sqlalchemy import create_engine
        from sqlalchemy.pool import NullPool
        return create_engine(f"sqlite:///{target_path}", connect_args={"check_same_thread": False}, poolclass=NullPool)
    return engine

def init_db(db_path: Optional[str] = None):
    target_engine = _get_target_engine(db_path)
    Base.metadata.create_all(bind=target_engine)
    _ensure_additive_columns_sqlite(target_engine)
    if IS_DEV:
        from sqlalchemy.orm import sessionmaker
        Session = sessionmaker(bind=target_engine)
        with Session() as s:
            if s.query(UserModel).count() == 0:
                seed_hash = hash_password("op_token_valid_1")
                s.add(UserModel(
                    username="admin",
                    email="admin@rescuemesh.org",
                    password_hash=seed_hash,
                    role="operator",
                    status="active",
                    is_active=True,
                    token_version=1,
                    created_at=int(time.time()),
                    organization_id="org-default",
                ))
                s.commit()

init_db()

@contextmanager
def get_db(db_path: Optional[str] = None):
    target_engine = _get_target_engine(db_path)
    if target_engine is engine:
        session = SessionLocal()
        try:
            yield session
        finally:
            session.close()
    else:
        from sqlalchemy.orm import sessionmaker
        Session = sessionmaker(autocommit=False, autoflush=False, bind=target_engine)
        session = Session()
        try:
            yield session
        finally:
            session.close()

# ── Pydantic Request/Response Models ─────────────────────────────────────────
class SosPacket(BaseModel):
    uuid: str = Field(..., min_length=1, max_length=128)
    senderId: str = Field(..., min_length=1, max_length=128)
    senderName: str = Field("", max_length=128)
    emergencyType: str = Field(..., min_length=1, max_length=64)
    severity: int = Field(..., ge=1, le=10)
    latitude: Optional[float] = Field(None, ge=-90.0, le=90.0)
    longitude: Optional[float] = Field(None, ge=-180.0, le=180.0)
    gpsFixAvailable: Optional[bool] = Field(None)
    message: str = Field(..., max_length=4096)
    timestamp: int
    status: str = Field(..., min_length=1, max_length=32)
    hopCount: Optional[int] = Field(0, ge=0, le=255)
    originChannel: Optional[str] = Field(None, max_length=32)
    gatewayDeviceId: Optional[str] = Field(None, max_length=128)
    relayDeviceId: Optional[str] = Field(None, max_length=128)
    meshAckAt: Optional[int] = None

class NodeStatus(BaseModel):
    deviceId: str = Field(..., min_length=1, max_length=128)
    displayName: str = Field(..., min_length=1, max_length=128)
    role: str = Field(..., min_length=1, max_length=64)
    batteryLevel: int = Field(..., ge=0, le=100)
    needsHelp: bool
    latitude: float = Field(..., ge=-90.0, le=90.0)
    longitude: float = Field(..., ge=-180.0, le=180.0)
    timestamp: int

class LocationEventIn(BaseModel):
    eventId: str = Field(..., min_length=1, max_length=128)
    peerId: str = Field(..., min_length=1, max_length=128)
    latitude: float = Field(..., ge=-90.0, le=90.0)
    longitude: float = Field(..., ge=-180.0, le=180.0)
    accuracy: Optional[float] = Field(0.0)
    timestamp: int
    sequenceNumber: Optional[int] = Field(0)
    signature: Optional[str] = Field("")
    publicKey: Optional[str] = Field("")
    syncStatus: Optional[int] = Field(0)

class OperatorLoginRequest(BaseModel):
    username: str = Field(..., min_length=1, max_length=64)
    password: str = Field(..., min_length=1, max_length=128)

# ── Role-Based Authentication & Authorization ────────────────────────────────
def _extract_credential(auth_header: Optional[str], custom_header: Optional[str]) -> Optional[str]:
    if custom_header:
        return custom_header.strip()
    if auth_header:
        parts = auth_header.split()
        if len(parts) == 2 and parts[0].lower() == "bearer":
            return parts[1].strip()
        return auth_header.strip()
    return None

def verify_gateway_write(
    authorization: Optional[str] = Header(None),
    x_gateway_key: Optional[str] = Header(None)
) -> str:
    cred = _extract_credential(authorization, x_gateway_key)
    if not cred:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Gateway credentials required")

    if cred in REVOKED_CREDENTIALS:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Gateway credential has been revoked")

    for valid_key in GATEWAY_API_KEYS:
        if secrets.compare_digest(cred, valid_key):
            return cred

    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid gateway credentials")

def verify_sync_write(
    authorization: Optional[str] = Header(None),
    x_gateway_key: Optional[str] = Header(None),
    x_operator_token: Optional[str] = Header(None),
) -> str:
    cred = _extract_credential(authorization, x_gateway_key or x_operator_token)
    if not cred:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Credentials required")

    if cred in REVOKED_CREDENTIALS:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Credential has been revoked")

    for valid_key in GATEWAY_API_KEYS:
        if secrets.compare_digest(cred, valid_key):
            return cred

    for valid_token in OPERATOR_TOKENS:
        if secrets.compare_digest(cred, valid_token):
            return cred

    # Allow signed JWT user sessions
    if cred and cred.count(".") == 2:
        try:
            from app.core.rbac import decode_access_token
            payload = decode_access_token(cred)
            return payload.get("username", "jwt_user")
        except Exception:
            pass

    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid credentials")

def verify_operator_read(
    request: Request,
    authorization: Optional[str] = Header(None),
    x_operator_token: Optional[str] = Header(None)
) -> str:
    cred, used_cookie = extract_actor_token(request, authorization, x_operator_token)
    if not cred:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Operator authentication required")
    if used_cookie:
        validate_cookie_csrf(request)

    if cred in REVOKED_CREDENTIALS:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Operator token has been revoked")

    for valid_token in OPERATOR_TOKENS:
        if secrets.compare_digest(cred, valid_token):
            return cred

    # Allow signed JWT user sessions
    if cred and cred.count(".") == 2:
        try:
            from app.core.rbac import decode_access_token
            payload = decode_access_token(cred)
            return payload.get("username", "jwt_operator")
        except Exception:
            pass

    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid operator token")

# Shared WebSocket alert connection manager imported from app.services.alert_manager

# ── Health & Diagnostic Endpoints ────────────────────────────────────────────
_cached_migration_head = None

def get_migration_head() -> str:
    global _cached_migration_head
    if _cached_migration_head is None:
        try:
            from alembic.config import Config
            from alembic.script import ScriptDirectory
            ini_path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "alembic.ini")
            if os.path.exists(ini_path):
                cfg = Config(ini_path)
                script = ScriptDirectory.from_config(cfg)
                _cached_migration_head = script.get_current_head()
        except Exception:
            _cached_migration_head = "unknown"
    return _cached_migration_head or "unknown"

@app.get("/health")
def health():
    db_connected = False
    try:
        from app.core.database import SessionLocal
        from sqlalchemy import text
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
        "service": "MeshLink Gateway Backend"
    }

@app.get("/health/ready")
def health_ready():
    """
    Readiness probe for container orchestrators (Kubernetes / ECS).
    Verifies database connectivity and measures outbox publishing lag.
    Returns HTTP 200 when ready, HTTP 503 when degraded or disconnected.
    """
    from app.core.database import SessionLocal, engine
    from sqlalchemy import text
    from app.models.outbox_event import OutboxEventModel

    db_status = "UNKNOWN"
    outbox_lag = 0
    errors = []

    session = None
    try:
        session = SessionLocal()
        # 1. Probe database connectivity
        session.execute(text("SELECT 1"))
        db_status = "OK"

        # 2. Check outbox lag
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
                "service": "MeshLink Gateway Backend"
            }),
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            media_type="application/json"
        )

    return {
        "status": "READY",
        "database": "OK",
        "database_engine": getattr(engine, "name", "unknown"),
        "outbox_lag": outbox_lag,
        "environment": ENVIRONMENT,
        "timestamp": int(time.time()),
        "service": "MeshLink Gateway Backend"
    }

# ── Operator Authentication & Ticket Issuance ────────────────────────────────
class UserCreateRequest(BaseModel):
    username: str = Field(..., min_length=3, max_length=64)
    password: str = Field(..., min_length=6, max_length=128)
    role: str = Field("operator", max_length=32)

@app.post("/api/auth/register")
def register_user(req: UserCreateRequest, _: str = Depends(verify_operator_read)):
    with get_db() as db:
        existing = db.query(UserModel).filter(UserModel.username == req.username).first()
        if existing:
            raise HTTPException(status_code=400, detail="Username already exists")
        hashed = hash_password(req.password)
        user = UserModel(
            username=req.username,
            password_hash=hashed,
            role=req.role,
            is_active=True,
            created_at=int(time.time()),
            organization_id="org-default",
        )
        db.add(user)
        db.commit()
    return {"status": "success", "username": req.username, "role": req.role}

@app.post("/api/auth/token")
def operator_token_login(req: OperatorLoginRequest, request: Request, response: Response):
    # 1. First check against persistent users database
    with get_db() as db:
        user = db.query(UserModel).filter(UserModel.username == req.username, UserModel.is_active == True).first()
        if user and verify_password(req.password, user.password_hash):
            token = next(iter(OPERATOR_TOKENS))
            csrf_token = set_auth_cookies(response, request, token, max_age=86400)
            return {
                "access_token": token,
                "token_type": "bearer",
                "role": user.role,
                "username": user.username,
                "csrf_token": csrf_token,
            }

    # 2. Fallback check against configured bootstrap operator tokens
    if any(secrets.compare_digest(req.password, op_token) for op_token in OPERATOR_TOKENS):
        token = next(iter(OPERATOR_TOKENS))
        csrf_token = set_auth_cookies(response, request, token, max_age=86400)
        return {
            "access_token": token,
            "token_type": "bearer",
            "role": "operator",
            "username": req.username or "operator",
            "csrf_token": csrf_token,
        }

    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid username or password")


@app.post("/api/auth/logout")
def operator_logout(request: Request, response: Response):
    clear_auth_cookies(response, request)
    return {"status": "SUCCESS", "message": "Session cookies cleared"}

@app.post("/api/auth/ws-ticket")
def issue_ws_ticket(_: str = Depends(verify_operator_read)):
    ticket = generate_ws_ticket()
    return {"ticket": ticket, "expires_in": 30}

# ── Gateway Ingestion Endpoints (WRITE ONLY) ─────────────────────────────────
@app.post("/api/sync/sos")
@app.post("/api/v1/sync/sos")
async def sync_sos(
    packets: List[SosPacket],
    actor: AuthenticatedActor = Depends(verify_gateway_actor),
    x_device_id: Optional[str] = Header(None),
    x_organization_id: Optional[str] = Header(None),
    x_ack_assignment_ids: Optional[str] = Header(None),
    x_assignment_updates: Optional[str] = Header(None),
    device_id: Optional[str] = Query(None),
    organization_id: Optional[str] = Query(None),
    ack_assignment_ids: Optional[str] = Query(None),
    assignment_updates: Optional[str] = Query(None),
):
    if len(packets) > 500:
        raise HTTPException(status_code=400, detail="Batch exceeds maximum allowed size of 500 packets")

    caller_org = actor.organization_id
    if organization_id and organization_id.strip() != caller_org and actor.device_id:
        raise HTTPException(status_code=403, detail="Cross-tenant organization query spoofing rejected")
    dev_id = actor.device_id or x_device_id or device_id or "unspecified"

    with get_db() as db:
        count = 0
        receipts = []
        try:
            enriched_packets = []
            for p in packets:
                has_fix = bool(p.gpsFixAvailable if p.gpsFixAvailable is not None else (p.latitude is not None and p.longitude is not None))
                normalized_sender_name = (p.senderName or "").strip() or p.senderId or "Unknown Node"
                gw_id = p.gatewayDeviceId or (None if dev_id == "unspecified" else dev_id)
                relay_id = p.relayDeviceId or (gw_id if (p.hopCount or 0) > 0 and gw_id != p.senderId else None)
                origin_channel = p.originChannel or (
                    "MESH_RELAY"
                    if ((p.hopCount or 0) > 0 or relay_id is not None or (gw_id and gw_id != p.senderId))
                    else "DIRECT_CLOUD"
                )
                now_sec = int(time.time())
                mesh_ack_ts = p.meshAckAt or (now_sec if p.status.upper() in ("ACKNOWLEDGED", "DELIVERED") else None)

                sos_entry = db.query(SosPacketModel).filter(SosPacketModel.uuid == p.uuid).first()
                if not sos_entry:
                    sos_entry = SosPacketModel(
                        uuid=p.uuid,
                        senderId=p.senderId,
                        senderName=normalized_sender_name,
                        emergencyType=p.emergencyType,
                        severity=p.severity,
                        latitude=p.latitude,
                        longitude=p.longitude,
                        gpsFixAvailable=has_fix,
                        message=p.message,
                        timestamp=p.timestamp,
                        status=p.status,
                        hopCount=p.hopCount or 0,
                        originChannel=origin_channel,
                        gatewayDeviceId=gw_id,
                        relayDeviceId=relay_id,
                        meshAckAt=mesh_ack_ts,
                    )
                    db.add(sos_entry)
                else:
                    sos_entry.senderId = p.senderId
                    sos_entry.senderName = normalized_sender_name
                    sos_entry.emergencyType = p.emergencyType
                    sos_entry.severity = p.severity
                    sos_entry.latitude = p.latitude
                    sos_entry.longitude = p.longitude
                    sos_entry.gpsFixAvailable = has_fix
                    sos_entry.message = p.message
                    sos_entry.timestamp = p.timestamp
                    sos_entry.status = p.status
                    sos_entry.hopCount = p.hopCount or 0
                    sos_entry.originChannel = origin_channel
                    sos_entry.gatewayDeviceId = gw_id or sos_entry.gatewayDeviceId
                    sos_entry.relayDeviceId = relay_id or sos_entry.relayDeviceId
                    if mesh_ack_ts and not sos_entry.meshAckAt:
                        sos_entry.meshAckAt = mesh_ack_ts

                # Also mirror into IncidentModel so it appears in v1 incidents API
                prio = max(1, min(5, (p.severity + 1) // 2)) if p.severity else 3
                inc = db.query(IncidentModel).filter(IncidentModel.id == p.uuid).first()
                is_new_inc = inc is None
                if not inc:
                    inc = IncidentModel(
                        id=p.uuid,
                        title=f"SOS: {p.emergencyType} from {normalized_sender_name}",
                        description=p.message,
                        category=p.emergencyType.upper(),
                        priority=prio,
                        severity=p.severity,
                        status="REPORTED" if p.status in ["PENDING", "ACTIVE", "ACKNOWLEDGED", "DELIVERED", "SENT"] else p.status,
                        organization_id=caller_org,
                        source="MESH_SOS",
                        origin_channel=origin_channel,
                        gateway_device_id=gw_id,
                        relay_device_id=relay_id,
                        mesh_ack_at=mesh_ack_ts,
                        reporter_name=normalized_sender_name,
                        reporter_contact=p.senderId,
                        latitude=p.latitude if (p.latitude != 0.0 or p.longitude != 0.0) else None,
                        longitude=p.longitude if (p.latitude != 0.0 or p.longitude != 0.0) else None,
                        version=1,
                        created_at=p.timestamp,
                        updated_at=now_sec,
                    )
                    db.add(inc)
                    db.add(
                        IncidentEventModel(
                            incident_id=p.uuid,
                            event_type="CLOUD_RECEIVED",
                            from_status=None,
                            to_status=inc.status,
                            actor_id=gw_id or p.senderId,
                            reason=f"Synced via {origin_channel}",
                            payload={"origin_channel": origin_channel, "gateway_device_id": gw_id, "relay_device_id": relay_id, "hop_count": p.hopCount or 0},
                            created_at=now_sec,
                        )
                    )
                    if mesh_ack_ts:
                        db.add(
                            IncidentEventModel(
                                incident_id=p.uuid,
                                event_type="MESH_ACK",
                                from_status="SENT",
                                to_status="MESH_ACK",
                                actor_id=relay_id or gw_id or p.senderId,
                                reason="Authenticated peer mesh ACK recorded",
                                payload={"mesh_ack_at": mesh_ack_ts},
                                created_at=mesh_ack_ts,
                            )
                        )
                    db.add(
                        OutboxEventModel(
                            event_id=f"evt_{uuid.uuid4().hex[:16]}",
                            aggregate_type="SOS",
                            aggregate_id=p.uuid,
                            aggregate_version=1,
                            event_type="sos.received",
                            payload={
                                "uuid": p.uuid,
                                "senderId": p.senderId,
                                "senderName": normalized_sender_name,
                                "emergencyType": p.emergencyType,
                                "severity": p.severity,
                                "originChannel": origin_channel,
                                "gatewayDeviceId": gw_id,
                                "relayDeviceId": relay_id,
                                "hopCount": p.hopCount or 0,
                                "actor_id": gw_id or p.senderId,
                            },
                            created_at=now_sec,
                        )
                    )
                    record_audit_log(
                        db=db,
                        event_type="SOS_RECEIVED",
                        actor_id=gw_id or p.senderId,
                        organization_id=caller_org,
                        target_type="incident",
                        target_id=p.uuid,
                        details={"origin_channel": origin_channel, "severity": p.severity, "hop_count": p.hopCount or 0},
                    )
                else:
                    inc.updated_at = now_sec
                    inc.severity = p.severity
                    if origin_channel:
                        inc.origin_channel = origin_channel
                    if gw_id:
                        inc.gateway_device_id = gw_id
                    if relay_id:
                        inc.relay_device_id = relay_id
                    if mesh_ack_ts and not inc.mesh_ack_at:
                        inc.mesh_ack_at = mesh_ack_ts
                    if p.latitude and (p.latitude != 0.0 or p.longitude != 0.0):
                        inc.latitude = p.latitude
                        inc.longitude = p.longitude

                dumped = p.model_dump()
                dumped["originChannel"] = origin_channel
                dumped["gatewayDeviceId"] = gw_id
                dumped["relayDeviceId"] = relay_id
                dumped["meshAckAt"] = mesh_ack_ts
                enriched_packets.append(dumped)

                count += 1
                logger.info("DEMO FLOW: SOS ingested from sender %s (UUID: %s, type: %s, severity: %s)", p.senderId, p.uuid, p.emergencyType, p.severity)
                receipts.append({"uuid": p.uuid, "status": "ACKNOWLEDGED", "synced": True})

            # Process any assignment status updates or ACKs piggybacked on sync
            raw_updates = x_assignment_updates or assignment_updates or x_ack_assignment_ids or ack_assignment_ids
            if raw_updates:
                update_items = [i.strip() for i in raw_updates.split(",") if i.strip()]
                now = int(time.time())
                for item in update_items:
                    if ":" in item:
                        ack_id, target_status = item.split(":", 1)
                        target_status = target_status.upper().strip()
                    else:
                        ack_id, target_status = item, "ACCEPTED"

                    asgn = db.query(AssignmentModel).filter(
                        AssignmentModel.id == ack_id,
                        AssignmentModel.organization_id == caller_org
                    ).first()
                    if asgn:
                        asgn.status = target_status
                        if target_status in ("ACCEPTED", "DECLINED"):
                            asgn.responded_at = now
                        if target_status in ("COMPLETED", "CANCELLED"):
                            asgn.completed_at = now

                        # Update responder availability in tandem
                        resp = db.query(ResponderModel).filter(
                            ResponderModel.id == asgn.responder_id,
                            ResponderModel.organization_id == caller_org
                        ).first()
                        if resp:
                            if target_status in ("ACCEPTED", "EN_ROUTE"):
                                resp.availability = "ASSIGNED"
                            elif target_status == "ON_SCENE":
                                resp.availability = "ACTIVE"
                            elif target_status in ("COMPLETED", "DECLINED", "CANCELLED"):
                                resp.availability = "AVAILABLE"

            # Query pending downlink assignments for syncing devices/responders
            relevant_ids = set()
            if x_device_id:
                relevant_ids.add(x_device_id)
            if device_id:
                relevant_ids.add(device_id)
            for p in packets:
                if p.senderId:
                    relevant_ids.add(p.senderId)

            # Downlink Scoping: NEVER deliver downlinks to anonymous/unidentified syncing clients
            downlink_list = []
            if relevant_ids:
                responders = db.query(ResponderModel).filter(
                    ResponderModel.organization_id == caller_org,
                    (ResponderModel.device_id.in_(relevant_ids)) | (ResponderModel.id.in_(relevant_ids))
                ).all()
                target_resp_ids = {r.id for r in responders}.union(relevant_ids)
                pending_asgns = (
                    db.query(AssignmentModel)
                    .filter(
                        AssignmentModel.organization_id == caller_org,
                        AssignmentModel.status == "DISPATCHED",
                        AssignmentModel.responder_id.in_(target_resp_ids)
                    )
                    .order_by(AssignmentModel.offered_at.desc())
                    .limit(50)
                    .all()
                )
                for a in pending_asgns:
                    inc = db.query(IncidentModel).filter(
                        IncidentModel.id == a.incident_id,
                        IncidentModel.organization_id == caller_org
                    ).first()
                    downlink_list.append({
                        "id": a.id,
                        "incident_id": a.incident_id,
                        "responder_id": a.responder_id,
                        "status": a.status,
                        "role": "LEAD",
                        "notes": inc.title if inc else "Emergency Dispatch",
                        "description": inc.description if inc else "",
                        "latitude": inc.latitude if inc else None,
                        "longitude": inc.longitude if inc else None,
                        "severity": inc.severity if inc else 5,
                        "priority": inc.priority if inc else 3,
                        "offered_at": a.offered_at,
                    })

                if downlink_list:
                    logger.info("DEMO FLOW: Downlink delivered to device %s: %s active assignment(s)", dev_id, len(downlink_list))

            db.commit()
        except Exception as e:
            db.rollback()
            record_system_error("sync_sos", str(e))
            logger.error("Failed to sync SOS packets: %s", str(e))
            raise HTTPException(status_code=500, detail="Database insertion error")

    # Broadcast immediate SOS alert payloads before scheduling outbox domain events
    # so WebSocket /ws/alerts subscribers always receive "sos_alert" ahead of generic "event" notices.
    ws_subscribers = len(alert_manager.active_connections)
    for ep in enriched_packets:
        await alert_manager.broadcast_sos(ep)
        # Resilient fallback: If no active WebSocket connections or high-priority, trigger push fallback
        if ws_subscribers == 0 or (ep.get("severity") and ep["severity"] >= 4):
            await push_fallback_service.dispatch_push_fallback(ep)

    with get_db() as outbox_db:
        process_outbox_batch(outbox_db)

    return {"status": "success", "synced_count": count, "receipts": receipts, "downlinks": downlink_list}

class AssignmentAckRequest(BaseModel):
    assignment_id: Optional[str] = None
    status: str = "ACCEPTED"
    notes: Optional[str] = None
    device_id: Optional[str] = None
    responder_id: Optional[str] = None

@app.post("/api/v1/sync/assignments/{assignment_id}/ack")
@app.post("/api/sync/assignments/{assignment_id}/ack")
@app.post("/api/v1/sync/assignments/{assignment_id}/status")
@app.post("/api/sync/assignments/{assignment_id}/status")
def ack_downlink_assignment(
    assignment_id: str,
    req: Optional[AssignmentAckRequest] = None,
    x_device_id: Optional[str] = Header(None),
    x_organization_id: Optional[str] = Header(None),
    actor: AuthenticatedActor = Depends(verify_gateway_actor),
):
    with get_db() as db:
        asgn = db.query(AssignmentModel).filter(AssignmentModel.id == assignment_id).first()
        if not asgn:
            raise HTTPException(status_code=404, detail="Assignment not found")

        caller_org = actor.organization_id
        if asgn.organization_id != caller_org:
            raise HTTPException(status_code=404, detail="Assignment not found")

        # Device scoping check: verify device is authorized for this assignment
        dev_id = actor.device_id or x_device_id or (req.device_id if req else None)
        if dev_id:
            responder = db.query(ResponderModel).filter(
                (ResponderModel.device_id == dev_id) | (ResponderModel.id == dev_id),
                ResponderModel.organization_id == caller_org
            ).first()
            if responder and responder.id != asgn.responder_id:
                raise HTTPException(status_code=403, detail="Device not authorized for this assignment")

        current_status = asgn.status.upper().strip()
        new_status = req.status.upper().strip() if req and req.status else "ACCEPTED"
        allowed_statuses = {"DISPATCHED", "ACCEPTED", "DECLINED", "EN_ROUTE", "ON_SCENE", "COMPLETED", "CANCELLED"}
        if new_status not in allowed_statuses:
            raise HTTPException(status_code=400, detail=f"Invalid assignment status: {new_status}")

        if new_status != current_status:
            from app.services.dispatch_service import ALLOWED_ASSIGNMENT_TRANSITIONS
            valid_targets = ALLOWED_ASSIGNMENT_TRANSITIONS.get(current_status, set())
            if new_status not in valid_targets:
                raise HTTPException(
                    status_code=status.HTTP_409_CONFLICT,
                    detail=f"Illegal assignment transition from '{current_status}' to '{new_status}'"
                )

        now = int(time.time())
        asgn.status = new_status
        if new_status in ("ACCEPTED", "DECLINED"):
            asgn.responded_at = now
        if new_status in ("COMPLETED", "CANCELLED"):
            asgn.completed_at = now

        # Update responder availability
        resp = db.query(ResponderModel).filter(
            ResponderModel.id == asgn.responder_id,
            ResponderModel.organization_id == caller_org
        ).first()
        if resp:
            if new_status in ("ACCEPTED", "EN_ROUTE"):
                resp.availability = "ASSIGNED"
            elif new_status == "ON_SCENE":
                resp.availability = "ACTIVE"
            elif new_status in ("COMPLETED", "DECLINED", "CANCELLED"):
                resp.availability = "AVAILABLE"

        db.commit()
        logger.info("DEMO FLOW: Assignment %s status updated to %s by device %s", asgn.id, asgn.status, dev_id)
        return {
            "status": "success",
            "assignment_id": asgn.id,
            "assignment_status": asgn.status,
            "responder_availability": resp.availability if resp else None
        }

@app.post("/api/sync/nodes")
def sync_nodes(nodes: List[NodeStatus], _: AuthenticatedActor = Depends(verify_gateway_actor)):
    if len(nodes) > 1000:
        raise HTTPException(status_code=400, detail="Batch exceeds maximum allowed size of 1000 nodes")

    with get_db() as db:
        count = 0
        try:
            for n in nodes:
                node_entry = db.query(NodeStatusModel).filter(NodeStatusModel.deviceId == n.deviceId).first()
                if not node_entry:
                    node_entry = NodeStatusModel(
                        deviceId=n.deviceId,
                        displayName=n.displayName,
                        role=n.role,
                        batteryLevel=n.batteryLevel,
                        needsHelp=n.needsHelp,
                        latitude=n.latitude,
                        longitude=n.longitude,
                        timestamp=n.timestamp,
                    )
                    db.add(node_entry)
                else:
                    node_entry.displayName = n.displayName
                    node_entry.role = n.role
                    node_entry.batteryLevel = n.batteryLevel
                    node_entry.needsHelp = n.needsHelp
                    node_entry.latitude = n.latitude
                    node_entry.longitude = n.longitude
                    node_entry.timestamp = n.timestamp
                count += 1
            db.commit()
        except Exception as e:
            db.rollback()
            logger.error("Failed to sync nodes: %s", str(e))
            raise HTTPException(status_code=500, detail="Database insertion error")

    return {"status": "success", "synced_count": count}

# ── Location Synchronization Endpoints ───────────────────────────────────────
@app.post("/api/v1/sync/location")
@app.post("/api/sync/location")
def sync_location_events(
    events: List[LocationEventIn],
    x_organization_id: Optional[str] = Header(None),
    actor: AuthenticatedActor = Depends(verify_gateway_actor),
):
    if len(events) > 5000:
        raise HTTPException(status_code=400, detail="Batch exceeds maximum allowed size of 5000 location events")

    caller_org = actor.organization_id

    with get_db() as db:
        count = 0
        try:
            for ev in events:
                existing = db.query(LocationEventModel).filter(LocationEventModel.event_id == ev.eventId).first()
                if not existing:
                    loc_record = LocationEventModel(
                        event_id=ev.eventId,
                        peer_id=ev.peerId,
                        latitude=ev.latitude,
                        longitude=ev.longitude,
                        accuracy=ev.accuracy or 0.0,
                        timestamp=ev.timestamp,
                        sequence_number=ev.sequenceNumber or 0,
                        signature=ev.signature or "",
                        public_key=ev.publicKey or "",
                        sync_status=1,
                        organization_id=caller_org,
                    )
                    db.add(loc_record)
                else:
                    existing.latitude = ev.latitude
                    existing.longitude = ev.longitude
                    existing.accuracy = ev.accuracy or 0.0
                    existing.timestamp = ev.timestamp

                # Telemetry convergence: update matching responder coordinates within same organization
                responder = db.query(ResponderModel).filter(
                    ResponderModel.organization_id == caller_org,
                    (ResponderModel.device_id == ev.peerId) | (ResponderModel.id == ev.peerId)
                ).first()
                if responder:
                    responder.last_latitude = ev.latitude
                    responder.last_longitude = ev.longitude
                    responder.location_accuracy_m = ev.accuracy or 0.0
                    responder.last_location_at = ev.timestamp

                count += 1
            db.commit()
        except Exception as e:
            db.rollback()
            logger.error("Failed to sync location events: %s", str(e))
            raise HTTPException(status_code=500, detail="Database insertion error")

    return {"success": True, "uploadedCount": count}

@app.get("/api/v1/sync/location")
@app.get("/api/sync/location")
def fetch_location_events(
    sinceTimestamp: Optional[int] = Query(0),
    limit: int = Query(500, ge=1, le=5000),
    x_organization_id: Optional[str] = Header(None),
    actor: AuthenticatedActor = Depends(verify_gateway_actor),
):
    caller_org = actor.organization_id
    with get_db() as db:
        query = db.query(LocationEventModel).filter(LocationEventModel.organization_id == caller_org)
        if sinceTimestamp and sinceTimestamp > 0:
            query = query.filter(LocationEventModel.timestamp > sinceTimestamp)
        records = query.order_by(LocationEventModel.timestamp.asc()).limit(limit).all()
        return [
            {
                "eventId": r.event_id,
                "peerId": r.peer_id,
                "latitude": r.latitude,
                "longitude": r.longitude,
                "accuracy": r.accuracy,
                "timestamp": r.timestamp,
                "sequenceNumber": r.sequence_number,
                "signature": r.signature,
                "publicKey": r.public_key,
                "syncStatus": 1,
            }
            for r in records
        ]

# ── Operator Query Endpoints (READ ONLY) ─────────────────────────────────────
@app.get("/api/sos")
def get_sos(
    limit: int = Query(100, ge=1, le=1000),
    severity_min: Optional[int] = Query(None, ge=1, le=10),
    _: str = Depends(verify_operator_read)
):
    with get_db() as db:
        query = db.query(SosPacketModel)
        if severity_min is not None:
            query = query.filter(SosPacketModel.severity >= severity_min)
        rows = query.order_by(SosPacketModel.timestamp.desc()).limit(limit).all()
        return [
            {
                "uuid": r.uuid,
                "senderId": r.senderId,
                "senderName": r.senderName,
                "emergencyType": r.emergencyType,
                "severity": r.severity,
                "latitude": r.latitude,
                "longitude": r.longitude,
                "gpsFixAvailable": bool(r.gpsFixAvailable) if r.gpsFixAvailable is not None else True,
                "message": r.message,
                "timestamp": r.timestamp,
                "status": r.status,
                "hopCount": r.hopCount or 0,
                "originChannel": r.originChannel or ("MESH_RELAY" if (r.hopCount or 0) > 0 else "DIRECT_CLOUD"),
                "gatewayDeviceId": r.gatewayDeviceId,
                "relayDeviceId": r.relayDeviceId,
                "meshAckAt": r.meshAckAt,
            }
            for r in rows
        ]

@app.get("/api/nodes")
def get_nodes(
    limit: int = Query(200, ge=1, le=1000),
    _: str = Depends(verify_operator_read)
):
    with get_db() as db:
        rows = db.query(NodeStatusModel).order_by(NodeStatusModel.timestamp.desc()).limit(limit).all()
        return [
            {
                "deviceId": r.deviceId,
                "displayName": r.displayName,
                "role": r.role,
                "batteryLevel": r.batteryLevel,
                "needsHelp": bool(r.needsHelp),
                "latitude": r.latitude,
                "longitude": r.longitude,
                "timestamp": r.timestamp,
            }
            for r in rows
        ]

# ── SOS Delivery Status & Authenticated Acknowledgment Endpoints ─────────────
class SosAckRequest(BaseModel):
    recipient: str = Field(..., min_length=2, max_length=128)
    signature: str = Field(..., min_length=16)

@app.post("/api/v1/sos/{sos_id}/ack")
def acknowledge_sos_delivery(
    sos_id: str,
    req: SosAckRequest,
    _: str = Depends(verify_operator_read),
):
    try:
        record = push_fallback_service.process_authenticated_ack(
            message_id=sos_id,
            recipient=req.recipient,
            ack_signature=req.signature,
        )
    except ValueError as e:
        raise HTTPException(status_code=400, detail=str(e))

    return {
        "status": "success",
        "message_id": sos_id,
        "delivery_status": record.status if record else "NOT_FOUND",
        "delivered": push_fallback_service.is_delivered(sos_id),
    }

class PushSubscribeRequest(BaseModel):
    channel: str = Field(..., pattern="^(fcm|webpush)$")
    token_or_endpoint: str = Field(..., min_length=8, max_length=2048)
    p256dh: Optional[str] = Field(None, max_length=512)
    auth_secret: Optional[str] = Field(None, max_length=256)


@app.post("/api/v1/push/subscribe")
def subscribe_push_notifications(
    req: PushSubscribeRequest,
    actor: AuthenticatedActor = Depends(verify_gateway_actor),
):
    with get_db() as db:
        sub = push_fallback_service.subscribe_target(
            db=db,
            actor_id=actor.actor_id,
            organization_id=actor.organization_id,
            channel=req.channel,
            token_or_endpoint=req.token_or_endpoint,
            p256dh=req.p256dh,
            auth_secret=req.auth_secret,
        )
        return {"status": "subscribed", "id": sub.id, "channel": sub.channel}


@app.post("/api/v1/push/web-subscribe")
def subscribe_web_push_operator(
    req: PushSubscribeRequest,
    actor_token: str = Depends(verify_operator_read),
):
    with get_db() as db:
        sub = push_fallback_service.subscribe_target(
            db=db,
            actor_id=f"operator:{actor_token[:8]}",
            organization_id="org-default",
            channel=req.channel,
            token_or_endpoint=req.token_or_endpoint,
            p256dh=req.p256dh,
            auth_secret=req.auth_secret,
        )
        return {"status": "subscribed", "id": sub.id, "channel": sub.channel}


@app.get("/api/v1/sos/{sos_id}/delivery-status")
def get_sos_delivery_status(
    sos_id: str,
    _: str = Depends(verify_operator_read),
):
    record = push_fallback_service.delivery_records.get(sos_id)
    if not record:
        raise HTTPException(status_code=404, detail="SOS delivery record not found")
    return {
        "message_id": sos_id,
        "channel": record.channel,
        "status": record.status,
        "delivered": push_fallback_service.is_delivered(sos_id),
        "acknowledged_at": record.acknowledged_at,
        "attempts": record.attempt_count,
    }

# ── WebSocket Live Alert & Event Stream ─────────────────────────────────────────
@app.websocket("/ws/alerts")
@app.websocket("/ws/events")
async def websocket_alerts(
    websocket: WebSocket,
    ticket: Optional[str] = Query(None),
    since_seq: Optional[int] = Query(None),
):
    # 1. Origin validation against allowed CORS origins
    origin = websocket.headers.get("origin")
    if origin and CORS_ORIGINS != ["*"]:
        normalized_origin = origin.rstrip("/")
        allowed = any(normalized_origin == o.rstrip("/") for o in CORS_ORIGINS)
        if not allowed:
            logger.warning("Rejected WebSocket connection from unauthorized origin: %s", origin)
            await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            return

    # 2. Production TLS/WSS check
    if ENVIRONMENT == "production":
        forwarded_proto = websocket.headers.get("x-forwarded-proto", "")
        if websocket.url.scheme != "wss" and forwarded_proto != "https":
            logger.warning("Rejected non-TLS WebSocket connection in production environment")
            await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            return

    # 3. Connection cap check
    if len(alert_manager.active_connections) >= 50:
        logger.warning("Rejected WebSocket connection: active connection limit reached")
        await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
        return

    authenticated = False

    # Check 1: single-use ticket in query param
    if ticket:
        if not consume_ws_ticket(ticket):
            logger.warning("WebSocket rejected: invalid or expired ticket in query param")
            await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            return
        authenticated = True

    # Check 2: subprotocol ticket (Sec-WebSocket-Protocol)
    if not authenticated:
        sec_protocol = websocket.headers.get("sec-websocket-protocol", "")
        if "ticket-" in sec_protocol:
            sub_ticket = None
            for part in sec_protocol.split(","):
                p = part.strip()
                if p.startswith("ticket-"):
                    sub_ticket = p[7:]
                    break
            if sub_ticket:
                if not consume_ws_ticket(sub_ticket):
                    logger.warning("WebSocket rejected: invalid or expired subprotocol ticket")
                    await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
                    return
                authenticated = True

    # Accept connection to conduct communications
    await websocket.accept()

    # Check 3: If not authenticated via ticket, enforce strictly time-limited initial authentication message (5.0s window)
    if not authenticated:
        try:
            auth_msg_raw = await asyncio.wait_for(websocket.receive_text(), timeout=5.0)
            auth_msg = json.loads(auth_msg_raw)
            if auth_msg.get("type") == "auth":
                provided_ticket = auth_msg.get("ticket")
                provided_token = auth_msg.get("token")
                if provided_ticket and consume_ws_ticket(provided_ticket):
                    authenticated = True
                elif provided_token:
                    if (provided_token not in REVOKED_CREDENTIALS and
                        any(secrets.compare_digest(provided_token, op) for op in OPERATOR_TOKENS)):
                        authenticated = True
        except (asyncio.TimeoutError, json.JSONDecodeError, Exception):
            authenticated = False

        if not authenticated:
            logger.warning("WebSocket client failed timed authentication message or timed out")
            try:
                await websocket.send_text(json.dumps({"type": "error", "message": "Authentication required"}))
                await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            except Exception:
                pass
            return

    # Client successfully authenticated: register with alert manager
    await alert_manager.connect(websocket)
    try:
        await websocket.send_text(json.dumps({
            "type": "authenticated",
            "message": "Connected to authenticated live SOS alert stream"
        }))

        # Replay backlog if requested via since_seq
        if since_seq is not None and since_seq >= 0:
            from app.models.stream_event import StreamEventModel
            with get_db() as db:
                historical = (
                    db.query(StreamEventModel)
                    .filter(StreamEventModel.stream_seq > since_seq)
                    .order_by(StreamEventModel.stream_seq.asc())
                    .limit(5000)
                    .all()
                )
                max_s = since_seq
                for he in historical:
                    max_s = he.stream_seq
                    await websocket.send_text(json.dumps({
                        "type": "replay_event",
                        "stream_seq": he.stream_seq,
                        "event_id": he.event_id,
                        "event_type": he.event_type,
                        "aggregate_type": he.aggregate_type,
                        "aggregate_id": he.aggregate_id,
                        "payload": he.payload,
                        "occurred_at": he.occurred_at,
                    }))
                await websocket.send_text(json.dumps({
                    "type": "replay_complete",
                    "last_seq": max_s,
                    "count": len(historical),
                }))

        # Keepalive loop: listen for client pings or heartbeats
        while True:
            data = await websocket.receive_text()
            try:
                parsed = json.loads(data)
                if parsed.get("type") == "ping":
                    await websocket.send_text(json.dumps({"type": "pong", "timestamp": int(time.time())}))
            except Exception:
                pass
    except (WebSocketDisconnect, Exception):
        pass
    finally:
        await alert_manager.disconnect(websocket)

if __name__ == "__main__":
    import uvicorn
    uvicorn.run("main:app", host="0.0.0.0", port=8000, reload=True)
