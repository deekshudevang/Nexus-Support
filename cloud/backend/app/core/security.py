import hashlib
import hmac
import os
import secrets
import time
from typing import Dict, Optional
from fastapi import HTTPException, Header, Request, status
from app.core.config import GATEWAY_API_KEYS, OPERATOR_TOKENS, REVOKED_CREDENTIALS

def hash_password(password: str) -> str:
    """Hash a password using PBKDF2-HMAC-SHA256 with a random 16-byte salt."""
    salt = secrets.token_bytes(16)
    key = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt, 100_000)
    return f"pbkdf2_sha256${salt.hex()}${key.hex()}"

def verify_password(plain_password: str, hashed_password: str) -> bool:
    """Verify a password against a stored PBKDF2 hash or configured operator token."""
    # Check against stored hash
    if hashed_password.startswith("pbkdf2_sha256$"):
        parts = hashed_password.split("$")
        if len(parts) == 3:
            salt = bytes.fromhex(parts[1])
            expected = bytes.fromhex(parts[2])
            computed = hashlib.pbkdf2_hmac("sha256", plain_password.encode("utf-8"), salt, 100_000)
            return secrets.compare_digest(computed, expected)
    
    # Fallback to direct constant-time token comparison for operator bootstrap tokens
    return any(secrets.compare_digest(plain_password, token) for token in OPERATOR_TOKENS)

def extract_credential(auth_header: Optional[str], custom_header: Optional[str]) -> Optional[str]:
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
    from app.core import config as core_config

    cred = extract_credential(authorization, x_gateway_key)
    if not cred:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Gateway credentials required")

    if cred in REVOKED_CREDENTIALS:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Gateway credential has been revoked")

    for valid_key in GATEWAY_API_KEYS:
        if secrets.compare_digest(cred, valid_key):
            if not core_config.IS_DEV:
                raise HTTPException(
                    status_code=status.HTTP_403_FORBIDDEN,
                    detail="Legacy static gateway key is disabled outside development; per-device ECDSA signature required",
                )
            return cred

    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid gateway API key")

def verify_operator_read(
    request: Request,
    authorization: Optional[str] = Header(None),
    x_operator_token: Optional[str] = Header(None)
) -> str:
    from app.core.rbac import extract_actor_token, validate_cookie_csrf

    cred, used_cookie = extract_actor_token(request, authorization, x_operator_token)
    if not cred:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Operator token required")
    if used_cookie:
        validate_cookie_csrf(request)

    if cred in REVOKED_CREDENTIALS:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Operator token has been revoked")

    for valid_token in OPERATOR_TOKENS:
        if secrets.compare_digest(cred, valid_token):
            return cred

    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid operator token")

# ── WebSocket Single-Use Ticket Store ─────────────────────────────────────────
_ws_tickets: Dict[str, tuple[float, str]] = {}

def generate_ws_ticket(organization_id: str = "org-default") -> str:
    from app.core.redis_state import store_ws_ticket

    org_id = (organization_id or "org-default").strip() or "org-default"
    ticket = secrets.token_urlsafe(32)
    if not store_ws_ticket(ticket, ttl_sec=30, organization_id=org_id):
        _ws_tickets[ticket] = (time.time() + 30.0, org_id)
    return ticket


def consume_ws_ticket_with_org(ticket: str) -> Optional[str]:
    if not ticket:
        return None
    from app.core.redis_state import consume_ws_ticket_with_org_redis, delete_ws_ticket_redis

    now = time.time()
    expired = [t for t, entry in _ws_tickets.items() if (entry[0] if isinstance(entry, tuple) else entry) < now]
    for t in expired:
        _ws_tickets.pop(t, None)

    if ticket in _ws_tickets:
        entry = _ws_tickets.pop(ticket)
        delete_ws_ticket_redis(ticket)
        if isinstance(entry, tuple):
            exp, org_id = entry
            return org_id if exp >= now else None
        return "org-default" if entry >= now else None

    redis_ok, redis_org = consume_ws_ticket_with_org_redis(ticket)
    if redis_ok is True:
        return redis_org
    return None


def consume_ws_ticket(ticket: str) -> bool:
    return consume_ws_ticket_with_org(ticket) is not None

