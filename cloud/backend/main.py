import asyncio
from contextlib import contextmanager
import json
import logging
import os
import secrets
import time
import uuid as uuid_lib
from typing import Dict, List, Optional, Set
from urllib.parse import urlparse

from fastapi import Depends, FastAPI, Header, HTTPException, Query, Request, Response, WebSocket, WebSocketDisconnect, status
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel, Field
from app.core.security import (
    hash_password,
    verify_password,
    generate_ws_ticket,
    consume_ws_ticket,
    _ws_tickets,
)
from app.services.push_notification_service import push_fallback_service

# ── Structured Logging Configuration (Never log tokens/secrets) ──────────────
logging.basicConfig(
    level=logging.INFO,
    format='%(asctime)s [%(levelname)s] %(name)s: %(message)s'
)
logger = logging.getLogger("meshlink.backend")

# ── Configuration & Environment ──────────────────────────────────────────────
ENVIRONMENT = os.getenv("ENVIRONMENT") or os.getenv("ENV") or "development"
IS_DEV = ENVIRONMENT.strip().lower() == "development"
DATABASE_PATH = os.getenv("DATABASE_PATH", "meshlink_sync.db")
DATABASE_URL = os.getenv("DATABASE_URL", f"sqlite:///{DATABASE_PATH}")

raw_origins = os.getenv("CORS_ORIGINS", "http://localhost:5173,http://localhost:3000,http://127.0.0.1:5173")
CORS_ORIGINS = [orig.strip() for orig in raw_origins.split(",") if orig.strip()]

# Credentials (comma-separated if multiple; set via env vars in production)
# Dev default allowed only when ENV/ENVIRONMENT == development
raw_gw_keys = os.getenv("GATEWAY_API_KEYS", "meshlink_gw_dev_secret" if IS_DEV else "")
GATEWAY_API_KEYS = {k.strip() for k in raw_gw_keys.split(",") if k.strip()}
if IS_DEV:
    GATEWAY_API_KEYS.add("meshlink_gw_dev_secret")

raw_op_tokens = os.getenv("OPERATOR_TOKENS", "meshlink_op_dev_secret,op_token_valid_1,demo" if IS_DEV else "")
OPERATOR_TOKENS = {k.strip() for k in raw_op_tokens.split(",") if k.strip()}
if IS_DEV:
    OPERATOR_TOKENS.add("meshlink_op_dev_secret")
    OPERATOR_TOKENS.add("op_token_valid_1")

raw_revoked = os.getenv("REVOKED_CREDENTIALS", "")
REVOKED_CREDENTIALS = {k.strip() for k in raw_revoked.split(",") if k.strip()}

if IS_DEV:
    logger.warning("====================================================================")
    logger.warning("SECURITY NOTICE: FastAPI running in DEVELOPMENT mode with dev secrets.")
    logger.warning("Production deployment requires ENVIRONMENT=production and non-dev credentials.")
    logger.warning("====================================================================")


def validate_production_configuration(
    environment: str,
    gateway_keys: Set[str],
    operator_tokens: Set[str],
    allowed_origins: List[str],
    database_url: Optional[str] = None,
) -> None:
    """Fail closed when production would start with development credentials, origins, or SQLite."""
    if environment.strip().lower() != "production":
        return

    development_credentials = {
        "meshlink_gw_dev_secret",
        "meshlink_gateway_dev_secret",
        "meshlink_op_dev_secret",
        "op_token_valid_1",
        "gw_key_valid_1",
        "demo",
    }
    if (
        not gateway_keys
        or not operator_tokens
        or gateway_keys.intersection(development_credentials)
        or operator_tokens.intersection(development_credentials)
    ):
        raise RuntimeError(
            "Unsafe production configuration: set explicit non-development gateway and operator credentials."
        )

    normalized_origins = {origin.strip().rstrip("/") for origin in allowed_origins if origin.strip()}
    unsafe_origin = any(
        urlparse(origin).scheme != "https"
        or urlparse(origin).hostname in {"localhost", "127.0.0.1", "::1"}
        for origin in normalized_origins
    )
    if not normalized_origins or "*" in normalized_origins or unsafe_origin:
        raise RuntimeError(
            "Unsafe production configuration: set an explicit HTTPS CORS origin allow-list without localhost or wildcard origins."
        )

    # Invariant 9: Production must never silently fall back to SQLite
    if database_url is not None:
        db_target = database_url.strip().lower()
        if not db_target or db_target.startswith("sqlite") or ":memory:" in db_target:
            raise RuntimeError(
                "CRITICAL SAFETY INVARIANT 9 VIOLATION: Production environment must never run on SQLite. "
                "A valid PostgreSQL connection URL is mandatory."
            )
        if not (db_target.startswith("postgresql://") or db_target.startswith("postgresql+psycopg2://") or db_target.startswith("postgresql+asyncpg://")):
            raise RuntimeError(
                f"CRITICAL SAFETY INVARIANT 9 VIOLATION: Invalid PostgreSQL database URL scheme for production: {db_target}"
            )


validate_production_configuration(
    ENVIRONMENT,
    GATEWAY_API_KEYS,
    OPERATOR_TOKENS,
    CORS_ORIGINS,
    DATABASE_URL
)

# Rate limiting settings (in-memory token bucket)
RATE_LIMIT_REQUESTS = int(os.getenv("RATE_LIMIT_REQUESTS", "10000" if ENVIRONMENT != "production" else "120"))
RATE_LIMIT_WINDOW_SEC = int(os.getenv("RATE_LIMIT_WINDOW_SEC", "60"))

app = FastAPI(
    title="MeshLink Gateway Backend",
    version="1.0.0",
    docs_url="/docs" if ENVIRONMENT != "production" else None,
    redoc_url=None
)

# CORS configured with explicit allowlist (no wildcard in production)
app.add_middleware(
    CORSMiddleware,
    allow_origins=CORS_ORIGINS,
    allow_credentials=True,
    allow_methods=["GET", "POST", "PATCH", "DELETE", "OPTIONS"],
    allow_headers=["*"],
)

from app.api.v1.auth import router as auth_v1_router
from app.api.v1.devices import router as devices_v1_router
from app.api.v1.incidents import router as incidents_v1_router
from app.api.v1.dispatch import router as dispatch_v1_router
from app.api.v1.events import router as events_v1_router
from app.api.v1.tactical import router as tactical_v1_router

app.include_router(auth_v1_router, prefix="/api/v1")
app.include_router(devices_v1_router, prefix="/api/v1")
app.include_router(incidents_v1_router, prefix="/api/v1")
app.include_router(dispatch_v1_router, prefix="/api/v1")
app.include_router(events_v1_router, prefix="/api/v1")
app.include_router(tactical_v1_router, prefix="/api/v1")

# ── Rate Limiter ─────────────────────────────────────────────────────────────
_ip_request_history: Dict[str, List[float]] = {}
_ip_lock = asyncio.Lock() if hasattr(asyncio, "Lock") else None

@app.middleware("http")
async def rate_limit_middleware(request: Request, call_next):
    # Skip health check from rate limiting
    if request.url.path.startswith("/health"):
        return await call_next(request)

    client_ip = request.client.host if request.client else "unknown"
    now = time.time()

    history = _ip_request_history.setdefault(client_ip, [])
    cutoff = now - RATE_LIMIT_WINDOW_SEC
    if _ip_lock:
        async with _ip_lock:
            _ip_request_history[client_ip] = [t for t in history if t > cutoff]
            if len(_ip_request_history[client_ip]) >= RATE_LIMIT_REQUESTS:
                logger.warning("Rate limit exceeded for client %s", client_ip)
                return Response(
                    content=json.dumps({"detail": "Rate limit exceeded. Please try again later."}),
                    status_code=429,
                    media_type="application/json"
                )
            _ip_request_history[client_ip].append(now)
    else:
        _ip_request_history[client_ip] = [t for t in history if t > cutoff]
        if len(_ip_request_history[client_ip]) >= RATE_LIMIT_REQUESTS:
            logger.warning("Rate limit exceeded for client %s", client_ip)
            return Response(
                content=json.dumps({"detail": "Rate limit exceeded. Please try again later."}),
                status_code=429,
                media_type="application/json"
            )
        _ip_request_history[client_ip].append(now)
    response = await call_next(request)
    return response

# ── Database Models & Unified Session Management ──────────────────────────────
from app.core.database import SessionLocal, get_db_session, engine, Base
from app.models.sos import SosPacketModel
from app.models.node import NodeStatusModel
from app.models.user import UserModel
from app.models.incident import IncidentModel
from app.models.assignment import AssignmentModel
from app.models.responder import ResponderModel
from app.models.location_event import LocationEventModel
from app.models.incident_event import IncidentEventModel
from app.models.outbox_event import OutboxEventModel
from app.models.stream_event import StreamEventModel
from app.models.tactical_admin import CustomRoleModel, TacticalSectorModel
from app.services.alert_manager import alert_manager

def _ensure_sos_schema_columns(target_engine):
    if not str(target_engine.url).startswith("sqlite"):
        return
    from sqlalchemy import text
    expected = {
        "signature_status": "TEXT NOT NULL DEFAULT 'UNVERIFIED'",
        "suspected_flood": "INTEGER NOT NULL DEFAULT 0",
        "relay_count": "INTEGER NOT NULL DEFAULT 1",
        "ack_status": "TEXT",
        "acknowledged_by": "TEXT",
        "acknowledged_at": "INTEGER",
    }
    with target_engine.begin() as conn:
        cols = {row[1] for row in conn.execute(text("PRAGMA table_info(sos_packets)")).fetchall()}
        for col_name, col_def in expected.items():
            if col_name not in cols:
                conn.execute(text(f"ALTER TABLE sos_packets ADD COLUMN {col_name} {col_def}"))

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
    _ensure_sos_schema_columns(target_engine)
    from sqlalchemy.orm import sessionmaker
    Session = sessionmaker(bind=target_engine)
    with Session() as s:
        if IS_DEV and s.query(UserModel).count() == 0:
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
    senderName: str = Field(..., min_length=1, max_length=128)
    emergencyType: str = Field(..., min_length=1, max_length=64)
    severity: int = Field(..., ge=1, le=10)
    latitude: Optional[float] = Field(None, ge=-90.0, le=90.0)
    longitude: Optional[float] = Field(None, ge=-180.0, le=180.0)
    gpsFixAvailable: Optional[bool] = Field(None)
    message: str = Field(..., max_length=4096)
    timestamp: int
    status: str = Field(..., min_length=1, max_length=32)
    hopCount: Optional[int] = Field(0, ge=0, le=255)
    signature: Optional[str] = Field(None, max_length=512)
    publicKey: Optional[str] = Field(None, max_length=1024)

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
    authorization: Optional[str] = Header(None),
    x_operator_token: Optional[str] = Header(None)
) -> str:
    cred = _extract_credential(authorization, x_operator_token)
    if not cred:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Operator authentication required")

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

# ── Unified WebSocket Connection Manager (shared with outbox_publisher) ──────
# Uses app.services.alert_manager.alert_manager imported above.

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

_login_attempts: Dict[str, dict] = {}


def _check_login_rate_limit(client_key: str) -> None:
    rec = _login_attempts.get(client_key)
    if rec and rec.get("locked_until", 0) > time.time():
        rem = max(1, int(rec["locked_until"] - time.time()))
        raise HTTPException(
            status_code=status.HTTP_429_TOO_MANY_REQUESTS,
            detail={"message": f"Too many failed login attempts. Try again in {rem}s.", "retry_after_seconds": rem},
            headers={"Retry-After": str(rem)},
        )


def _record_login_failure(client_key: str) -> None:
    now = time.time()
    rec = _login_attempts.setdefault(client_key, {"fails": 0, "locked_until": 0})
    rec["fails"] += 1
    if rec["fails"] >= 5:
        tier_sec = 30 if rec["fails"] < 10 else 60 if rec["fails"] < 15 else 300
        rec["locked_until"] = now + tier_sec


def _clear_login_failures(client_key: str) -> None:
    _login_attempts.pop(client_key, None)


@app.post("/api/auth/token")
def operator_token_login(req: OperatorLoginRequest, request: Request):
    client_key = request.client.host if request.client else "unknown"
    _check_login_rate_limit(client_key)

    # 1. First check against persistent users database
    with get_db() as db:
        user = db.query(UserModel).filter(UserModel.username == req.username, UserModel.is_active == True).first()
        if user and verify_password(req.password, user.password_hash):
            _clear_login_failures(client_key)
            token = next(iter(OPERATOR_TOKENS))
            return {
                "access_token": token,
                "token_type": "bearer",
                "role": user.role
            }

    # 2. Fallback check against configured bootstrap operator tokens
    if any(secrets.compare_digest(req.password, op_token) for op_token in OPERATOR_TOKENS):
        _clear_login_failures(client_key)
        token = next(iter(OPERATOR_TOKENS))
        return {
            "access_token": token,
            "token_type": "bearer",
            "role": "operator"
        }

    _record_login_failure(client_key)
    _check_login_rate_limit(client_key)
    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid credentials")

@app.post("/api/auth/ws-ticket")
def issue_ws_ticket(_: str = Depends(verify_operator_read)):
    ticket = generate_ws_ticket()
    return {"ticket": ticket, "expires_in": 30}

# ── Gateway Ingestion Endpoints (WRITE ONLY) ─────────────────────────────────
@app.post("/api/sync/sos")
@app.post("/api/v1/sync/sos")
async def sync_sos(
    packets: List[SosPacket],
    _: str = Depends(verify_gateway_write),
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

    caller_org = x_organization_id or organization_id or "org-default"
    dev_id = x_device_id or device_id or "unspecified"

    now = int(time.time())
    with get_db() as db:
        from app.core.device_auth import verify_sos_packet_signature

        count = 0
        receipts = []
        broadcast_payloads = []
        flood_window_start = now - 60
        batch_unflushed_by_sender = {}

        try:
            for p in packets:
                has_fix = bool(p.gpsFixAvailable if p.gpsFixAvailable is not None else (p.latitude is not None and p.longitude is not None))
                p_status = p.status.upper().strip()
                p_hop = p.hopCount or 0

                # Non-destructive flood tagging (>10 SOS from same sender within 60s)
                recent_db_count = (
                    db.query(SosPacketModel)
                    .filter(
                        SosPacketModel.senderId == p.senderId,
                        SosPacketModel.timestamp >= flood_window_start,
                        SosPacketModel.uuid != p.uuid,
                    )
                    .count()
                )
                prior_unflushed = batch_unflushed_by_sender.get(p.senderId, 0)
                is_flood = (recent_db_count + prior_unflushed) >= 10
                batch_unflushed_by_sender[p.senderId] = prior_unflushed + 1

                sig_status = verify_sos_packet_signature(
                    sender_id=p.senderId,
                    packet_uuid=p.uuid,
                    timestamp=p.timestamp,
                    emergency_type=p.emergencyType,
                    severity=p.severity,
                    signature=p.signature,
                    public_key_str=p.publicKey,
                    db=db,
                )

                sos_entry = db.query(SosPacketModel).filter(SosPacketModel.uuid == p.uuid).first()
                if not sos_entry:
                    sos_entry = SosPacketModel(
                        uuid=p.uuid,
                        senderId=p.senderId,
                        senderName=p.senderName,
                        emergencyType=p.emergencyType,
                        severity=p.severity,
                        latitude=p.latitude,
                        longitude=p.longitude,
                        gpsFixAvailable=has_fix,
                        message=p.message,
                        timestamp=p.timestamp,
                        status=p_status,
                        hopCount=p_hop,
                        signature_status=sig_status,
                        suspected_flood=is_flood,
                        relay_count=1,
                    )
                    db.add(sos_entry)
                else:
                    sos_entry.relay_count = (sos_entry.relay_count or 1) + 1
                    existing_hop = sos_entry.hopCount if sos_entry.hopCount is not None else p_hop
                    sos_entry.hopCount = min(existing_hop, p_hop)
                    sos_entry.suspected_flood = bool(sos_entry.suspected_flood or is_flood)
                    if sig_status == "INVALID" or (sos_entry.signature_status != "VERIFIED" and sig_status == "VERIFIED"):
                        sos_entry.signature_status = sig_status

                    if p_status == "CANCELLED":
                        sos_entry.status = "CANCELLED"
                        sos_entry.timestamp = max(sos_entry.timestamp, p.timestamp)
                    elif sos_entry.status != "CANCELLED" and p.timestamp >= sos_entry.timestamp:
                        sos_entry.senderId = p.senderId
                        sos_entry.senderName = p.senderName
                        sos_entry.emergencyType = p.emergencyType
                        sos_entry.severity = p.severity
                        sos_entry.message = p.message
                        sos_entry.timestamp = p.timestamp
                        sos_entry.status = p_status

                    if has_fix and (not sos_entry.gpsFixAvailable or p.timestamp >= sos_entry.timestamp):
                        sos_entry.latitude = p.latitude
                        sos_entry.longitude = p.longitude
                        sos_entry.gpsFixAvailable = True

                # Mirror into IncidentModel + emit StreamEventModel for WS replay
                prio = max(1, min(5, (p.severity + 1) // 2)) if p.severity else 3
                inc = db.query(IncidentModel).filter(IncidentModel.id == p.uuid).first()
                stream_seq_val = None
                has_coords = p.latitude is not None and p.longitude is not None and (p.latitude != 0.0 or p.longitude != 0.0)
                if not inc:
                    init_inc_status = "CANCELLED" if p_status == "CANCELLED" else ("REPORTED" if p_status in ["PENDING", "ACTIVE", "SENT", "RELAYED"] else p_status)
                    inc = IncidentModel(
                        id=p.uuid,
                        title=f"SOS: {p.emergencyType} from {p.senderName}",
                        description=p.message,
                        category=p.emergencyType.upper(),
                        priority=prio,
                        severity=p.severity,
                        status=init_inc_status,
                        organization_id=caller_org,
                        source="MESH_SOS",
                        reporter_name=p.senderName,
                        reporter_contact=p.senderId,
                        latitude=p.latitude if has_coords else None,
                        longitude=p.longitude if has_coords else None,
                        version=1,
                        created_at=p.timestamp,
                        updated_at=now,
                    )
                    db.add(inc)
                    db.add(
                        IncidentEventModel(
                            incident_id=p.uuid,
                            event_type="SOS_INGESTED",
                            from_status=None,
                            to_status=init_inc_status,
                            actor_id=p.senderId,
                            reason="CANCELLED by sender" if p_status == "CANCELLED" else f"Mesh SOS ingested ({p_hop} hops)",
                            payload={"hop_count": p_hop, "signature_status": sos_entry.signature_status, "suspected_flood": sos_entry.suspected_flood},
                            created_at=now,
                        )
                    )
                    se = StreamEventModel(
                        event_id=f"sos_{uuid_lib.uuid4().hex[:16]}",
                        aggregate_type="INCIDENT",
                        aggregate_id=p.uuid,
                        aggregate_version=1,
                        event_type="sos.cancelled" if p_status == "CANCELLED" else "sos.received",
                        payload={
                            "uuid": p.uuid,
                            "senderId": p.senderId,
                            "senderName": p.senderName,
                            "emergencyType": p.emergencyType,
                            "severity": p.severity,
                            "status": init_inc_status,
                            "hopCount": sos_entry.hopCount,
                            "signature_status": sos_entry.signature_status,
                            "suspected_flood": sos_entry.suspected_flood,
                        },
                        occurred_at=p.timestamp,
                        published_at=now,
                        actor_id=p.senderId,
                    )
                    db.add(se)
                    db.flush()
                    batch_unflushed_by_sender.clear()
                    stream_seq_val = se.stream_seq
                else:
                    inc.updated_at = now
                    if p_status == "CANCELLED" and inc.status != "CANCELLED":
                        prev_inc_status = inc.status
                        inc.status = "CANCELLED"
                        inc.version = (inc.version or 1) + 1
                        cancel_note = "CANCELLED by sender"
                        inc.description = f"{inc.description}\n[{cancel_note}]" if inc.description and cancel_note not in inc.description else (inc.description or cancel_note)
                        db.add(
                            IncidentEventModel(
                                incident_id=inc.id,
                                event_type="STATUS_CHANGED",
                                from_status=prev_inc_status,
                                to_status="CANCELLED",
                                actor_id=p.senderId,
                                reason="CANCELLED by sender",
                                payload={"reason": "CANCELLED by sender", "source": "sender_cancel"},
                                created_at=now,
                            )
                        )
                        se = StreamEventModel(
                            event_id=f"sos_cancel_{uuid_lib.uuid4().hex[:16]}",
                            aggregate_type="INCIDENT",
                            aggregate_id=inc.id,
                            aggregate_version=inc.version,
                            event_type="sos.cancelled",
                            payload={"uuid": inc.id, "status": "CANCELLED", "reason": "CANCELLED by sender", "senderId": p.senderId},
                            occurred_at=p.timestamp,
                            published_at=now,
                            actor_id=p.senderId,
                        )
                        db.add(se)
                        db.flush()
                        batch_unflushed_by_sender.clear()
                        stream_seq_val = se.stream_seq
                    else:
                        inc.severity = max(inc.severity or 0, p.severity)
                        if has_coords and (inc.latitude is None or p.timestamp >= sos_entry.timestamp):
                            inc.latitude = p.latitude
                            inc.longitude = p.longitude

                pkt_dict = p.model_dump()
                pkt_dict.update({
                    "status": sos_entry.status,
                    "incident_status": inc.status,
                    "hopCount": sos_entry.hopCount,
                    "signature_status": sos_entry.signature_status,
                    "suspected_flood": sos_entry.suspected_flood,
                    "relay_count": sos_entry.relay_count,
                    "ack_status": sos_entry.ack_status,
                    "stream_seq": stream_seq_val,
                })
                broadcast_payloads.append(pkt_dict)

                count += 1
                logger.info("SOS ingested from %s (UUID: %s, type: %s, sev: %s, sig: %s, flood: %s)", p.senderId, p.uuid, p.emergencyType, p.severity, sos_entry.signature_status, sos_entry.suspected_flood)
                receipts.append({
                    "uuid": p.uuid,
                    "status": "RECEIVED_BY_COMMAND",
                    "synced": True,
                    "signature_status": sos_entry.signature_status,
                    "suspected_flood": sos_entry.suspected_flood,
                    "ack_status": sos_entry.ack_status,
                })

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

            sos_acks_list = []
            if relevant_ids:
                acked_rows = (
                    db.query(SosPacketModel)
                    .filter(
                        SosPacketModel.senderId.in_(relevant_ids),
                        SosPacketModel.ack_status.isnot(None),
                    )
                    .order_by(SosPacketModel.acknowledged_at.desc())
                    .limit(50)
                    .all()
                )
                for row in acked_rows:
                    sos_acks_list.append({
                        "uuid": row.uuid,
                        "sender_id": row.senderId,
                        "ack_status": row.ack_status,
                        "acknowledged_by": row.acknowledged_by,
                        "acknowledged_at": row.acknowledged_at,
                    })

            db.commit()
        except Exception as e:
            db.rollback()
            logger.error("Failed to sync SOS packets: %s", str(e))
            raise HTTPException(status_code=500, detail="Database insertion error")

    # Broadcast enriched packets to authenticated WebSocket dashboard clients in real-time
    ws_subscribers = len(alert_manager.active_connections)
    for pkt_payload in broadcast_payloads:
        await alert_manager.broadcast_sos(pkt_payload)
        if ws_subscribers == 0 or (pkt_payload.get("severity") and pkt_payload["severity"] >= 4):
            await push_fallback_service.dispatch_push_fallback(pkt_payload)

    return {
        "status": "success",
        "synced_count": count,
        "receipts": receipts,
        "downlinks": downlink_list,
        "sos_acks": sos_acks_list,
    }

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
    _: str = Depends(verify_gateway_write)
):
    with get_db() as db:
        asgn = db.query(AssignmentModel).filter(AssignmentModel.id == assignment_id).first()
        if not asgn:
            raise HTTPException(status_code=404, detail="Assignment not found")

        caller_org = x_organization_id or "org-default"
        if asgn.organization_id != caller_org:
            raise HTTPException(status_code=404, detail="Assignment not found")

        # Device scoping check: verify device is authorized for this assignment
        dev_id = x_device_id or (req.device_id if req else None)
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
def sync_nodes(nodes: List[NodeStatus], _: str = Depends(verify_gateway_write)):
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
    _: str = Depends(verify_sync_write)
):
    if len(events) > 5000:
        raise HTTPException(status_code=400, detail="Batch exceeds maximum allowed size of 5000 location events")

    caller_org = x_organization_id or "org-default"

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
    _: str = Depends(verify_sync_write)
):
    caller_org = x_organization_id or "org-default"
    with get_db() as db:
        query = db.query(LocationEventModel).filter(LocationEventModel.organization_id == caller_org)
        if sinceTimestamp and sinceTimestamp > 0:
            query = query.filter(LocationEventModel.timestamp > sinceTimestamp)
        records = query.order_by(LocationEventModel.timestamp.asc()).limit(limit).all()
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
                "signature_status": r.signature_status or "UNVERIFIED",
                "suspected_flood": bool(r.suspected_flood),
                "relay_count": r.relay_count or 1,
                "ack_status": r.ack_status,
                "acknowledged_by": r.acknowledged_by,
                "acknowledged_at": r.acknowledged_at,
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
