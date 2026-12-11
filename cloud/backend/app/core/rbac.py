"""Role-Based Access Control (RBAC) and Capability-Based Authorization for Nexus Support."""

import secrets
import time
import uuid
from dataclasses import dataclass
from enum import Enum
from typing import Callable, Dict, Optional, Set, Tuple

import jwt
from fastapi import Depends, Header, HTTPException, Request, Response, status
from sqlalchemy.orm import Session

from app.core import config as core_config
from app.core.config import (
    GATEWAY_API_KEYS,
    JWT_SECRET,
    OPERATOR_TOKENS,
    REVOKED_CREDENTIALS,
)
from app.core.database import get_db_session
from app.core.observability import actor_id_var, organization_id_var
from app.models.device import DeviceModel
from app.models.user import UserModel


SESSION_COOKIE_NAME = "meshlink_session"
CSRF_COOKIE_NAME = "meshlink_csrf"
CSRF_HEADER_NAME = "x-csrf-token"
_STATE_CHANGING_METHODS = frozenset({"POST", "PUT", "PATCH", "DELETE"})


def should_use_secure_cookie(request: Request) -> bool:
    """Enforce Secure cookies outside local plain-HTTP dev mode."""
    forwarded_proto = (request.headers.get("x-forwarded-proto") or "").strip().lower()
    return (not core_config.IS_DEV) or request.url.scheme == "https" or forwarded_proto == "https"


def set_auth_cookies(response: Response, request: Request, token: str, max_age: int = 86400) -> str:
    """Set HttpOnly + SameSite=Strict (+ Secure in HTTPS/prod) auth cookie plus CSRF cookie."""
    secure_flag = should_use_secure_cookie(request)
    csrf_token = secrets.token_urlsafe(32)
    response.set_cookie(
        key=SESSION_COOKIE_NAME,
        value=token,
        max_age=max_age,
        httponly=True,
        secure=secure_flag,
        samesite="strict",
        path="/",
    )
    response.set_cookie(
        key=CSRF_COOKIE_NAME,
        value=csrf_token,
        max_age=max_age,
        httponly=False,
        secure=secure_flag,
        samesite="strict",
        path="/",
    )
    return csrf_token


def clear_auth_cookies(response: Response, request: Request) -> None:
    """Clear auth and CSRF cookies cleanly on logout."""
    secure_flag = should_use_secure_cookie(request)
    response.delete_cookie(key=SESSION_COOKIE_NAME, path="/", samesite="strict", secure=secure_flag)
    response.delete_cookie(key=CSRF_COOKIE_NAME, path="/", samesite="strict", secure=secure_flag)


def validate_cookie_csrf(request: Request) -> None:
    """Verify double-submit CSRF header matches CSRF cookie on cookie-authenticated mutations."""
    if request.method.upper() not in _STATE_CHANGING_METHODS:
        return
    csrf_cookie = (request.cookies.get(CSRF_COOKIE_NAME) or "").strip()
    csrf_header = (request.headers.get(CSRF_HEADER_NAME) or "").strip()
    if not csrf_cookie or not csrf_header or not secrets.compare_digest(csrf_cookie, csrf_header):
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Missing or invalid CSRF token",
        )


def extract_actor_token(
    request: Request,
    authorization: Optional[str],
    x_operator_token: Optional[str],
) -> Tuple[Optional[str], bool]:
    """Return (token, authenticated_via_cookie)."""
    if authorization:
        parts = authorization.split()
        if len(parts) == 2 and parts[0].lower() == "bearer":
            return parts[1].strip(), False
        return authorization.strip(), False
    if x_operator_token:
        return x_operator_token.strip(), False
    cookie_token = request.cookies.get(SESSION_COOKIE_NAME)
    if cookie_token and cookie_token.strip():
        return cookie_token.strip(), True
    return None, False


class Role(str, Enum):
    ADMIN = "admin"
    COMMANDER = "commander"
    DISPATCHER = "dispatcher"
    RESPONDER = "responder"
    VIEWER = "viewer"
    DEVICE = "device"


class Permission(str, Enum):
    # Incident domain
    INCIDENT_CREATE = "incident:create"
    INCIDENT_READ = "incident:read"
    INCIDENT_TRIAGE = "incident:triage"
    INCIDENT_CLOSE = "incident:close"

    # Assignment domain
    ASSIGNMENT_DISPATCH = "assignment:dispatch"
    ASSIGNMENT_UPDATE = "assignment:update"
    ASSIGNMENT_UPDATE_SELF = "assignment:update_self"
    ASSIGNMENT_READ = "assignment:read"

    # Responder & Team domain
    RESPONDER_MANAGE = "responder:manage"
    RESPONDER_READ = "responder:read"
    RESPONDER_UPDATE_SELF = "responder:update_self"
    RESPONDER_TELEMETRY = "responder:telemetry"
    TEAM_MANAGE = "team:manage"
    TEAM_READ = "team:read"

    # Device & Mesh domain
    DEVICE_ENROLL = "device:enroll"
    DEVICE_TELEMETRY = "device:telemetry"
    DEVICE_SOS = "device:sos"

    # System & Audit
    AUDIT_READ = "audit:read"
    USER_MANAGE = "user:manage"


# Granular capability mapping per role
ROLE_PERMISSIONS: Dict[str, Set[Permission]] = {
    Role.ADMIN.value: {
        Permission.INCIDENT_CREATE,
        Permission.INCIDENT_READ,
        Permission.INCIDENT_TRIAGE,
        Permission.INCIDENT_CLOSE,
        Permission.ASSIGNMENT_DISPATCH,
        Permission.ASSIGNMENT_UPDATE,
        Permission.ASSIGNMENT_UPDATE_SELF,
        Permission.ASSIGNMENT_READ,
        Permission.RESPONDER_MANAGE,
        Permission.RESPONDER_READ,
        Permission.RESPONDER_UPDATE_SELF,
        Permission.RESPONDER_TELEMETRY,
        Permission.TEAM_MANAGE,
        Permission.TEAM_READ,
        Permission.DEVICE_ENROLL,
        Permission.DEVICE_TELEMETRY,
        Permission.DEVICE_SOS,
        Permission.AUDIT_READ,
        Permission.USER_MANAGE,
    },
    Role.COMMANDER.value: {
        Permission.INCIDENT_CREATE,
        Permission.INCIDENT_READ,
        Permission.INCIDENT_TRIAGE,
        Permission.INCIDENT_CLOSE,
        Permission.ASSIGNMENT_DISPATCH,
        Permission.ASSIGNMENT_UPDATE,
        Permission.ASSIGNMENT_UPDATE_SELF,
        Permission.ASSIGNMENT_READ,
        Permission.RESPONDER_MANAGE,
        Permission.RESPONDER_READ,
        Permission.RESPONDER_UPDATE_SELF,
        Permission.RESPONDER_TELEMETRY,
        Permission.TEAM_MANAGE,
        Permission.TEAM_READ,
        Permission.DEVICE_ENROLL,
        Permission.DEVICE_TELEMETRY,
        Permission.DEVICE_SOS,
        Permission.AUDIT_READ,
    },
    Role.DISPATCHER.value: {
        Permission.INCIDENT_CREATE,
        Permission.INCIDENT_READ,
        Permission.INCIDENT_TRIAGE,
        Permission.ASSIGNMENT_DISPATCH,
        Permission.ASSIGNMENT_UPDATE,
        Permission.ASSIGNMENT_READ,
        Permission.RESPONDER_READ,
        Permission.RESPONDER_TELEMETRY,
        Permission.TEAM_READ,
        Permission.DEVICE_TELEMETRY,
        Permission.DEVICE_SOS,
    },
    Role.RESPONDER.value: {
        Permission.INCIDENT_READ,
        Permission.ASSIGNMENT_READ,
        Permission.ASSIGNMENT_UPDATE_SELF,
        Permission.RESPONDER_UPDATE_SELF,
        Permission.RESPONDER_TELEMETRY,
        Permission.TEAM_READ,
        Permission.DEVICE_TELEMETRY,
        Permission.DEVICE_SOS,
    },
    Role.VIEWER.value: {
        Permission.INCIDENT_READ,
        Permission.ASSIGNMENT_READ,
        Permission.RESPONDER_READ,
        Permission.TEAM_READ,
    },
    Role.DEVICE.value: {
        Permission.DEVICE_ENROLL,
        Permission.DEVICE_TELEMETRY,
        Permission.DEVICE_SOS,
    },
}
# Legacy alias for seeded dev operator rows
ROLE_PERMISSIONS["operator"] = ROLE_PERMISSIONS[Role.COMMANDER.value]

ROLE_HIERARCHY: Dict[str, int] = {
    Role.VIEWER.value: 1,
    Role.RESPONDER.value: 2,
    Role.DISPATCHER.value: 3,
    "operator": 4,
    Role.COMMANDER.value: 4,
    Role.ADMIN.value: 5,
}

JWT_ISSUER = "meshlink-gateway"
JWT_AUDIENCE = "meshlink-clients"

# Secret key for JWT signing imported from single-source config (app.core.config.JWT_SECRET)


@dataclass
class AuthenticatedActor:
    actor_id: str
    username: str
    role: str
    permissions: Set[Permission]
    organization_id: str = "org-default"
    user_id: Optional[int] = None
    device_id: Optional[str] = None
    responder_id: Optional[str] = None
    token_version: Optional[int] = None

    def has_permission(self, permission: Permission) -> bool:
        return permission in self.permissions


def _bind_actor_context(actor: AuthenticatedActor, request: Optional[Request] = None) -> AuthenticatedActor:
    actor_id_var.set(actor.actor_id)
    organization_id_var.set(actor.organization_id)
    if request is not None:
        request.state.actor_id = actor.actor_id
        request.state.organization_id = actor.organization_id
    return actor


def create_access_token(
    user_id: int,
    username: str,
    role: str,
    token_version: int,
    organization_id: str = "org-default",
    expires_in_sec: int = 86400,
) -> str:
    """Create a PyJWT HS256 access token with pinned iss/aud/jti/iat/exp claims."""
    now = int(time.time())
    secret = (getattr(core_config, "JWT_SECRET", "") or JWT_SECRET).strip()
    payload = {
        "sub": str(user_id),
        "username": username,
        "role": role,
        "org_id": organization_id,
        "ver": token_version,
        "iat": now,
        "exp": now + expires_in_sec,
        "iss": JWT_ISSUER,
        "aud": JWT_AUDIENCE,
        "jti": uuid.uuid4().hex,
    }
    return jwt.encode(payload, secret, algorithm="HS256")


def decode_access_token(token: str) -> dict:
    """Verify and decode HS256 JWT using PyJWT, enforcing pinned alg/claims and secret rotation."""
    secrets_to_try = []
    primary = (getattr(core_config, "JWT_SECRET", "") or JWT_SECRET).strip()
    if primary:
        secrets_to_try.append(primary)
    previous = (getattr(core_config, "JWT_SECRET_PREVIOUS", "") or "").strip()
    if previous and previous not in secrets_to_try:
        secrets_to_try.append(previous)

    for secret in secrets_to_try:
        try:
            return jwt.decode(
                token,
                secret,
                algorithms=["HS256"],
                audience=JWT_AUDIENCE,
                issuer=JWT_ISSUER,
                options={"require": ["exp", "iat", "sub", "iss", "aud", "jti"]},
            )
        except jwt.ExpiredSignatureError as exc:
            raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Token has expired") from exc
        except jwt.PyJWTError:
            pass

    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid authorization token")


def resolve_jwt_actor(token: str, db: Session) -> AuthenticatedActor:
    """Decode JWT and enforce live UserModel active status and token_version across all routes."""
    payload = decode_access_token(token)
    try:
        user_id = int(payload["sub"])
    except (TypeError, ValueError) as exc:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Malformed token subject") from exc

    user = db.query(UserModel).filter(UserModel.id == user_id).first()
    if not user or not user.is_active or user.status != "active":
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="User account is inactive or disabled")
    if user.token_version != payload.get("ver"):
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Token has been invalidated by newer session")

    role_val = (user.role or "").lower().strip()
    perms = ROLE_PERMISSIONS.get(role_val, set())
    org_id = payload.get("org_id") or getattr(user, "organization_id", "org-default") or "org-default"
    return _bind_actor_context(
        AuthenticatedActor(
            actor_id=f"user:{user.id}",
            username=user.username,
            role=role_val,
            permissions=perms,
            organization_id=org_id,
            user_id=user.id,
            token_version=user.token_version,
        )
    )


def _extract_gateway_candidate(
    authorization: Optional[str],
    x_gateway_key: Optional[str],
) -> Optional[str]:
    if x_gateway_key and x_gateway_key.strip():
        return x_gateway_key.strip()
    if authorization and authorization.lower().startswith("bearer "):
        token = authorization.split(" ", 1)[1].strip()
        if token:
            return token
    return None


def _should_allow_dev_gateway_fallback(
    db: Session,
    device_id: Optional[str],
    authorization: Optional[str],
    x_gateway_key: Optional[str],
) -> bool:
    """Allow unenrolled/empty-key dev devices sending ECDSA headers to fall back to dev X-Gateway-Key."""
    if not core_config.IS_DEV:
        return False
    gw_candidate = _extract_gateway_candidate(authorization, x_gateway_key)
    if not gw_candidate:
        return False
    if gw_candidate in REVOKED_CREDENTIALS or gw_candidate in core_config.REVOKED_CREDENTIALS:
        return False
    valid_gw = any(
        isinstance(k, str) and secrets.compare_digest(gw_candidate, k)
        for keys in (GATEWAY_API_KEYS, core_config.GATEWAY_API_KEYS)
        if keys
        for k in keys
    )
    if not valid_gw:
        return False
    if not device_id:
        return False
    device = db.query(DeviceModel).filter(DeviceModel.device_id == device_id).first()
    if device is None:
        return True
    status_val = (device.status or "ACTIVE").strip().upper()
    has_enrolled_key = bool((device.public_key_pem or "").strip())
    return status_val == "ACTIVE" and not has_enrolled_key


async def get_current_actor(
    request: Request,
    authorization: Optional[str] = Header(None),
    x_operator_token: Optional[str] = Header(None),
    x_gateway_key: Optional[str] = Header(None),
    x_organization_id: Optional[str] = Header(None),
    x_device_id: Optional[str] = Header(None),
    x_device_timestamp: Optional[str] = Header(None),
    x_device_signature: Optional[str] = Header(None),
    x_device_nonce: Optional[str] = Header(None),
    db: Session = Depends(get_db_session),
) -> AuthenticatedActor:
    """
    Authenticate incoming request across supported actor channels:
    1. Signed JWT User Session (Header Authorization: Bearer <jwt>)
    2. ECDSA Challenge-Response Device Authentication (X-Device-Id, X-Device-Timestamp, X-Device-Signature)
    3. Legacy Operator Token (Authorization: Bearer <op_token> or X-Operator-Token)
    4. Legacy Gateway Key (Authorization: Bearer <gw_key> or X-Gateway-Key)
    """
    # ── Channel 1 & 3: Explicit Bearer/Custom Header, or Cookie fallback ────────
    has_explicit_device_or_gateway = bool(
        x_gateway_key or (x_device_id and x_device_timestamp and x_device_signature)
    )
    if authorization or x_operator_token:
        token, used_cookie = extract_actor_token(request, authorization, x_operator_token)
    elif has_explicit_device_or_gateway:
        token, used_cookie = None, False
    else:
        token, used_cookie = extract_actor_token(request, None, None)

    if token:
        if used_cookie:
            validate_cookie_csrf(request)
        if token in REVOKED_CREDENTIALS:
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Token credential has been revoked")

        # Case A: Signed JWT
        if token.count(".") == 2:
            return _bind_actor_context(resolve_jwt_actor(token, db), request)

        # Case B: Legacy Operator Token (pinned to OPERATOR_TOKEN_ORG; ignores X-Organization-Id)
        for valid_token in OPERATOR_TOKENS:
            if secrets.compare_digest(token, valid_token):
                role_val = Role.COMMANDER.value
                org_id = getattr(core_config, "OPERATOR_TOKEN_ORG", "org-default") or "org-default"
                return _bind_actor_context(
                    AuthenticatedActor(
                        actor_id=f"operator:{token[:8]}",
                        username="operator",
                        role=role_val,
                        permissions=ROLE_PERMISSIONS[role_val],
                        organization_id=org_id,
                    ),
                    request,
                )

    # ── Channel 2: ECDSA Device Signature Authentication ────────────────────────
    if (
        x_device_id
        and x_device_timestamp
        and x_device_signature
        and not _should_allow_dev_gateway_fallback(db, x_device_id, authorization, x_gateway_key)
    ):
        from app.core.device_auth import verify_device_signature
        body_bytes = await request.body()
        device = verify_device_signature(
            device_id=x_device_id,
            timestamp_str=x_device_timestamp,
            signature_b64=x_device_signature,
            method=request.method,
            path=request.url.path,
            body_bytes=body_bytes,
            db=db,
            nonce=x_device_nonce,
            claimed_organization_id=x_organization_id,
        )
        perms = ROLE_PERMISSIONS[Role.DEVICE.value]
        org_id = getattr(device, "organization_id", "org-default") or "org-default"
        return _bind_actor_context(
            AuthenticatedActor(
                actor_id=f"device:{device.device_id}",
                username=f"node_{device.device_id[:8]}",
                role=Role.DEVICE.value,
                permissions=perms,
                organization_id=org_id,
                device_id=device.device_id,
            ),
            request,
        )

    # ── Channel 4: Legacy Gateway API Key (Strictly disabled outside development) ──
    gw_key = x_gateway_key or token
    if gw_key:
        if gw_key in REVOKED_CREDENTIALS:
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Gateway credential has been revoked")

        for valid_gw in GATEWAY_API_KEYS:
            if secrets.compare_digest(gw_key, valid_gw):
                if not core_config.IS_DEV:
                    raise HTTPException(
                        status_code=status.HTTP_403_FORBIDDEN,
                        detail="Legacy static gateway key is disabled outside development; per-device ECDSA signature required",
                    )
                org_id = "org-default"
                if x_device_id:
                    enrolled = db.query(DeviceModel).filter(DeviceModel.device_id == x_device_id).first()
                    if enrolled:
                        enrolled_org = getattr(enrolled, "organization_id", "org-default") or "org-default"
                        if x_organization_id and x_organization_id.strip() != enrolled_org:
                            raise HTTPException(
                                status_code=status.HTTP_403_FORBIDDEN,
                                detail="Cross-tenant X-Organization-Id header mismatch rejected",
                            )
                        org_id = enrolled_org
                    elif x_organization_id:
                        org_id = x_organization_id.strip()
                elif x_organization_id:
                    org_id = x_organization_id.strip()
                return _bind_actor_context(
                    AuthenticatedActor(
                        actor_id="gateway:legacy",
                        username="mesh_gateway",
                        role=Role.DEVICE.value,
                        permissions=ROLE_PERMISSIONS[Role.DEVICE.value],
                        organization_id=org_id,
                        device_id=x_device_id,
                    ),
                    request,
                )

    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Authentication credentials required")


async def verify_gateway_actor(
    request: Request,
    authorization: Optional[str] = Header(None),
    x_gateway_key: Optional[str] = Header(None),
    x_organization_id: Optional[str] = Header(None),
    x_device_id: Optional[str] = Header(None),
    x_device_timestamp: Optional[str] = Header(None),
    x_device_signature: Optional[str] = Header(None),
    x_device_nonce: Optional[str] = Header(None),
    db: Session = Depends(get_db_session),
) -> AuthenticatedActor:
    """
    Gateway/device sync authenticator:
    - Always accepts enrolled per-device ECDSA P-256 signature bound to DB organization_id.
    - Rejects operator tokens on gateway write routes (role separation).
    - Hard-disables legacy static X-Gateway-Key outside development (ENVIRONMENT=production/staging).
    """
    if (x_device_timestamp or x_device_signature) and not (
        x_device_id and x_device_timestamp and x_device_signature
    ):
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Incomplete ECDSA device authentication headers",
        )
    if (
        x_device_id
        and x_device_timestamp
        and x_device_signature
        and not _should_allow_dev_gateway_fallback(db, x_device_id, authorization, x_gateway_key)
    ):
        from app.core.device_auth import verify_device_signature
        body_bytes = await request.body()
        device = verify_device_signature(
            device_id=x_device_id,
            timestamp_str=x_device_timestamp,
            signature_b64=x_device_signature,
            method=request.method,
            path=request.url.path,
            body_bytes=body_bytes,
            db=db,
            nonce=x_device_nonce,
            claimed_organization_id=x_organization_id,
        )
        org_id = getattr(device, "organization_id", "org-default") or "org-default"
        return _bind_actor_context(
            AuthenticatedActor(
                actor_id=f"device:{device.device_id}",
                username=f"node_{device.device_id[:8]}",
                role=Role.DEVICE.value,
                permissions=ROLE_PERMISSIONS[Role.DEVICE.value],
                organization_id=org_id,
                device_id=device.device_id,
            ),
            request,
        )

    cred: Optional[str] = None
    if x_gateway_key:
        cred = x_gateway_key.strip()
    elif authorization:
        parts = authorization.split()
        cred = parts[1].strip() if len(parts) == 2 and parts[0].lower() == "bearer" else authorization.strip()

    if not cred:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Gateway credentials required")

    if cred in REVOKED_CREDENTIALS:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Gateway credential has been revoked")

    for valid_gw in GATEWAY_API_KEYS:
        if secrets.compare_digest(cred, valid_gw):
            if not core_config.IS_DEV:
                raise HTTPException(
                    status_code=status.HTTP_403_FORBIDDEN,
                    detail="Legacy static gateway key is disabled outside development; per-device ECDSA signature required",
                )
            org_id = "org-default"
            if x_device_id:
                enrolled = db.query(DeviceModel).filter(DeviceModel.device_id == x_device_id).first()
                if enrolled:
                    enrolled_org = getattr(enrolled, "organization_id", "org-default") or "org-default"
                    if x_organization_id and x_organization_id.strip() != enrolled_org:
                        raise HTTPException(
                            status_code=status.HTTP_403_FORBIDDEN,
                            detail="Cross-tenant X-Organization-Id header mismatch rejected",
                        )
                    org_id = enrolled_org
                elif x_organization_id:
                    org_id = x_organization_id.strip()
            elif x_organization_id:
                org_id = x_organization_id.strip()
            return _bind_actor_context(
                AuthenticatedActor(
                    actor_id="gateway:legacy",
                    username="mesh_gateway",
                    role=Role.DEVICE.value,
                    permissions=ROLE_PERMISSIONS[Role.DEVICE.value],
                    organization_id=org_id,
                    device_id=x_device_id,
                ),
                request,
            )

    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid gateway credentials")


def require_permission(permission: Permission) -> Callable:
    """Dependency factory checking that the authenticated actor possesses a specific capability."""
    def _dependency(actor: AuthenticatedActor = Depends(get_current_actor)) -> AuthenticatedActor:
        if not actor.has_permission(permission):
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail=f"Insufficient permissions: '{permission.value}' required for role '{actor.role}'",
            )
        return actor
    return _dependency
