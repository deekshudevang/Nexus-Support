import hashlib
import secrets
import threading
import time
from typing import Dict, Optional, Tuple
from fastapi import HTTPException, status
from app.core import config as core_config

PBKDF2_ITERATIONS = 600_000
LEGACY_PBKDF2_ITERATIONS = 100_000
MIN_PASSWORD_LENGTH = 12
_COMMON_WEAK_PASSWORDS = frozenset({
    "password1234",
    "password12345",
    "123456789012",
    "qwerty123456",
    "admin1234567",
    "letmein12345",
    "welcome12345",
    "changeme1234",
    "nexus1234567",
})


def hash_password(password: str, iterations: int = PBKDF2_ITERATIONS) -> str:
    """Hash a password using PBKDF2-HMAC-SHA256 (>= 600,000 iterations) with 16-byte random salt."""
    salt = secrets.token_bytes(16)
    key = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt, iterations)
    return f"pbkdf2_sha256${iterations}${salt.hex()}${key.hex()}"


_DUMMY_PASSWORD_HASH = hash_password("dummy-timing-equalizer-secret-value")


def verify_password(plain_password: str, hashed_password: str) -> bool:
    """Verify a password strictly against stored PBKDF2 hashes (supports 600k and legacy 100k format)."""
    if not plain_password or not hashed_password or not hashed_password.startswith("pbkdf2_sha256$"):
        return False
    parts = hashed_password.split("$")
    try:
        if len(parts) == 4:
            iterations = int(parts[1])
            salt = bytes.fromhex(parts[2])
            expected = bytes.fromhex(parts[3])
        elif len(parts) == 3:
            iterations = LEGACY_PBKDF2_ITERATIONS
            salt = bytes.fromhex(parts[1])
            expected = bytes.fromhex(parts[2])
        else:
            return False
    except ValueError:
        return False
    if iterations < 10_000:
        return False
    computed = hashlib.pbkdf2_hmac("sha256", plain_password.encode("utf-8"), salt, iterations)
    return secrets.compare_digest(computed, expected)


def verify_dummy_password(plain_password: str) -> None:
    """Spend equivalent PBKDF2 work when user lookup fails or account is inactive to reduce timing leaks."""
    verify_password(plain_password or "x", _DUMMY_PASSWORD_HASH)


def needs_password_rehash(hashed_password: str) -> bool:
    """Return True if stored hash uses fewer than PBKDF2_ITERATIONS."""
    if not hashed_password or not hashed_password.startswith("pbkdf2_sha256$"):
        return True
    parts = hashed_password.split("$")
    if len(parts) != 4:
        return True
    try:
        return int(parts[1]) < PBKDF2_ITERATIONS
    except ValueError:
        return True


def validate_password_policy(password: str, username: Optional[str] = None) -> None:
    """Enforce minimum password length (12) and denylist checks on account creation."""
    if len(password or "") < MIN_PASSWORD_LENGTH:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail=f"Password must be at least {MIN_PASSWORD_LENGTH} characters long",
        )
    lowered = password.strip().lower()
    if lowered in _COMMON_WEAK_PASSWORDS:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Password is too common and violates security policy",
        )
    if username and username.strip().lower() and username.strip().lower() in lowered and len(password) <= len(username.strip()) + 2:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Password must not match username",
        )


# ── Account Lockout / Exponential Backoff (Redis-backed with in-memory fallback) ──
_lockout_lock = threading.Lock()
_account_failures: Dict[str, Tuple[int, float]] = {}  # username -> (fail_count, locked_until)


def clear_login_lockouts() -> None:
    """Reset in-memory and Redis account lockout tables (used in isolated tests)."""
    with _lockout_lock:
        _account_failures.clear()
    from app.core.redis_state import get_sync_redis

    try:
        client = get_sync_redis()
    except Exception:
        client = None
    if client is not None:
        try:
            for pattern in ("auth:fails:*", "auth:lock:*"):
                keys = list(client.scan_iter(match=pattern, count=200))
                if keys:
                    client.delete(*keys)
        except Exception:
            pass


def check_login_lockout(username: str) -> None:
    """Raise HTTP 429 if the target account is currently in a failed-login backoff window."""
    key = (username or "").strip().lower()
    if not key:
        return
    now = time.time()
    from app.core.redis_state import get_sync_redis

    client = None
    try:
        client = get_sync_redis()
    except Exception:
        client = None
    if client is not None:
        try:
            ttl = client.ttl(f"auth:lock:{key}")
            if ttl and ttl > 0:
                raise HTTPException(
                    status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                    detail="Account temporarily locked due to repeated failed login attempts. Retry later.",
                    headers={"Retry-After": str(ttl)},
                )
        except HTTPException:
            raise
        except Exception:
            pass

    with _lockout_lock:
        entry = _account_failures.get(key)
        if entry and entry[1] > now:
            retry_after = max(1, int(entry[1] - now))
            raise HTTPException(
                status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                detail="Account temporarily locked due to repeated failed login attempts. Retry later.",
                headers={"Retry-After": str(retry_after)},
            )


def record_login_failure(username: str) -> None:
    """Increment account failure count and apply exponential lockout once threshold is reached."""
    key = (username or "").strip().lower()
    if not key:
        return
    threshold = max(1, getattr(core_config, "AUTH_LOCKOUT_THRESHOLD", 5))
    base_win = max(1, getattr(core_config, "AUTH_LOCKOUT_WINDOW_SEC", 60))
    max_win = max(base_win, getattr(core_config, "AUTH_LOCKOUT_MAX_SEC", 900))
    now = time.time()

    with _lockout_lock:
        if len(_account_failures) > 2048:
            stale_keys = [
                k for k, (c, lu) in _account_failures.items()
                if (lu > 0 and now > lu + max_win) or (lu == 0.0 and c < threshold)
            ]
            for sk in stale_keys[:1024]:
                _account_failures.pop(sk, None)
        count, locked_until = _account_failures.get(key, (0, 0.0))
        if locked_until > 0 and now > locked_until + max_win:
            count = 0
        count += 1
        next_locked = 0.0
        if count >= threshold:
            exponent = min(6, count - threshold)
            duration = min(max_win, base_win * (2 ** exponent))
            next_locked = now + duration
        _account_failures[key] = (count, next_locked)

    from app.core.redis_state import get_sync_redis

    try:
        client = get_sync_redis()
    except Exception:
        client = None
    if client is not None:
        try:
            fails = client.incr(f"auth:fails:{key}")
            client.expire(f"auth:fails:{key}", max_win)
            if fails >= threshold:
                exponent = min(6, fails - threshold)
                duration = min(max_win, base_win * (2 ** exponent))
                client.setex(f"auth:lock:{key}", int(duration), "1")
        except Exception:
            pass


def clear_login_failures(username: str) -> None:
    """Clear failed login backoff after successful authentication."""
    key = (username or "").strip().lower()
    if not key:
        return
    with _lockout_lock:
        _account_failures.pop(key, None)
    from app.core.redis_state import get_sync_redis

    try:
        client = get_sync_redis()
    except Exception:
        client = None
    if client is not None:
        try:
            client.delete(f"auth:fails:{key}", f"auth:lock:{key}")
        except Exception:
            pass

# ── WebSocket Single-Use Ticket Store ─────────────────────────────────────────
_ws_tickets: Dict[str, tuple[float, str, Optional[int], Optional[int]]] = {}
_ws_ticket_lock = threading.Lock()


def _allow_in_memory_ws_ticket_fallback() -> bool:
    return core_config.effective_environment() in core_config.DEV_TEST_ENVIRONMENTS


def generate_ws_ticket(
    organization_id: str = "org-default",
    user_id: Optional[int] = None,
    token_version: Optional[int] = None,
) -> str:
    from app.core.redis_state import store_ws_ticket

    org_id = (organization_id or "org-default").strip() or "org-default"
    ticket = secrets.token_urlsafe(32)
    stored = store_ws_ticket(
        ticket,
        ttl_sec=30,
        organization_id=org_id,
        user_id=user_id,
        token_version=token_version,
    )
    if not stored:
        if not _allow_in_memory_ws_ticket_fallback():
            raise HTTPException(
                status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                detail="WebSocket ticket store unavailable",
            )
        with _ws_ticket_lock:
            _ws_tickets[ticket] = (time.time() + 30.0, org_id, user_id, token_version)
    return ticket


def consume_ws_ticket_context(ticket: str) -> Optional[dict]:
    if not ticket:
        return None
    from app.core.redis_state import consume_ws_ticket_context_redis, delete_ws_ticket_redis

    if _allow_in_memory_ws_ticket_fallback():
        now = time.time()
        with _ws_ticket_lock:
            expired = [t for t, entry in _ws_tickets.items() if (entry[0] if isinstance(entry, tuple) else entry) < now]
            for t in expired:
                _ws_tickets.pop(t, None)

            if ticket in _ws_tickets:
                entry = _ws_tickets.pop(ticket)
                delete_ws_ticket_redis(ticket)
                if isinstance(entry, tuple):
                    if len(entry) == 4:
                        exp, org_id, uid, tver = entry
                        return {"organization_id": org_id, "user_id": uid, "token_version": tver} if exp >= now else None
                    exp, org_id = entry
                    return {"organization_id": org_id, "user_id": None, "token_version": None} if exp >= now else None
                return {"organization_id": "org-default", "user_id": None, "token_version": None} if entry >= now else None

    redis_ok, ctx = consume_ws_ticket_context_redis(ticket)
    if redis_ok is True:
        return ctx
    return None


def consume_ws_ticket_with_org(ticket: str) -> Optional[str]:
    ctx = consume_ws_ticket_context(ticket)
    return ctx["organization_id"] if ctx is not None else None


def consume_ws_ticket(ticket: str) -> bool:
    return consume_ws_ticket_with_org(ticket) is not None

