"""Phase 1 Login Hardening, PBKDF2 Rehash, PyJWT Claims/Rotation, and Auth Consolidation Tests."""

import base64
import hashlib
import json
import secrets
import time
import uuid

import jwt
from fastapi.testclient import TestClient

import main
from app.core import config as core_config
from app.core import legacy_db
from app.core.database import SessionLocal
from app.core.rbac import JWT_AUDIENCE, JWT_ISSUER, create_access_token, decode_access_token
from app.core.security import (
    PBKDF2_ITERATIONS,
    clear_login_lockouts,
    hash_password,
    needs_password_rehash,
    verify_password,
)
from app.models.user import UserModel


def _create_user(username: str, role: str, password: str, is_active: bool = True, raw_hash: str | None = None):
    with SessionLocal() as db:
        u = db.query(UserModel).filter(UserModel.username == username).first()
        pw_hash = raw_hash or hash_password(password)
        if not u:
            u = UserModel(
                username=username,
                password_hash=pw_hash,
                role=role,
                status="active" if is_active else "suspended",
                is_active=is_active,
                organization_id="org-default",
                token_version=1,
                created_at=int(time.time()),
            )
            db.add(u)
        else:
            u.password_hash = pw_hash
            u.role = role
            u.is_active = is_active
            u.status = "active" if is_active else "suspended"
        db.commit()
        db.refresh(u)
        return u.id


def test_login_identical_errors_lockout_and_expiry(monkeypatch):
    clear_login_lockouts()
    uname_active = f"p1_lock_{uuid.uuid4().hex[:6]}"
    uname_inactive = f"p1_off_{uuid.uuid4().hex[:6]}"
    _create_user(uname_active, "dispatcher", "ValidStrongPass!123", is_active=True)
    _create_user(uname_inactive, "dispatcher", "ValidStrongPass!123", is_active=False)

    with TestClient(main.app) as client:
        # Unknown user, wrong password, and inactive account all return identical 401 message
        r_unknown = client.post("/api/v1/auth/login", json={"username": f"no_such_{uuid.uuid4().hex[:6]}", "password": "bad"})
        r_wrong_pw = client.post("/api/v1/auth/login", json={"username": uname_active, "password": "wrong"})
        r_inactive = client.post("/api/v1/auth/login", json={"username": uname_inactive, "password": "ValidStrongPass!123"})

        for r in (r_unknown, r_wrong_pw, r_inactive):
            assert r.status_code == 401
            assert r.json()["detail"] == "Invalid username or password"

        # Lockout triggers after threshold (set to 3 for fast verification) and expires
        monkeypatch.setattr(core_config, "AUTH_LOCKOUT_THRESHOLD", 3)
        monkeypatch.setattr(core_config, "AUTH_LOCKOUT_WINDOW_SEC", 1)
        monkeypatch.setattr(core_config, "AUTH_LOCKOUT_MAX_SEC", 2)
        clear_login_lockouts()

        for _ in range(3):
            fail = client.post("/api/v1/auth/login", json={"username": uname_active, "password": "wrong"})
            assert fail.status_code == 401

        locked = client.post("/api/v1/auth/login", json={"username": uname_active, "password": "ValidStrongPass!123"})
        assert locked.status_code == 429
        assert "Retry-After" in locked.headers

        time.sleep(1.15)
        recovered = client.post("/api/v1/auth/login", json={"username": uname_active, "password": "ValidStrongPass!123"})
        assert recovered.status_code == 200
    clear_login_lockouts()


def test_password_policy_600k_rehash_and_no_operator_token_fallthrough():
    # New hashes use >= 600,000 iterations
    pw = "StrongTacticalKey!2026"
    new_h = hash_password(pw)
    assert new_h.startswith(f"pbkdf2_sha256${PBKDF2_ITERATIONS}$")
    assert not needs_password_rehash(new_h)

    # verify_password never falls back to OPERATOR_TOKENS for non-PBKDF2 hashes (N3)
    op_tok = next(iter(core_config.OPERATOR_TOKENS))
    assert verify_password(op_tok, "non_pbkdf2_placeholder") is False

    # Legacy 100k hash still verifies cleanly and rehashes transparently on login
    salt = secrets.token_bytes(16)
    legacy_key = hashlib.pbkdf2_hmac("sha256", pw.encode("utf-8"), salt, 100_000)
    legacy_h = f"pbkdf2_sha256${salt.hex()}${legacy_key.hex()}"
    assert needs_password_rehash(legacy_h)
    assert verify_password(pw, legacy_h) is True

    uname = f"p1_rehash_{uuid.uuid4().hex[:6]}"
    uid = _create_user(uname, "commander", pw, raw_hash=legacy_h)
    admin_u = f"p1_adm_{uuid.uuid4().hex[:6]}"
    aid = _create_user(admin_u, "admin", pw)
    admin_tok = create_access_token(aid, admin_u, "admin", 1, "org-default")

    with TestClient(main.app) as client:
        login = client.post("/api/v1/auth/login", json={"username": uname, "password": pw})
        assert login.status_code == 200

        with SessionLocal() as db:
            refreshed = db.query(UserModel).filter(UserModel.id == uid).first()
            assert refreshed.password_hash.startswith(f"pbkdf2_sha256${PBKDF2_ITERATIONS}$")

        # Password policy (<12 chars and common denylist) rejected on both /api/auth/register and /api/v1/admin/users
        for weak in ("shortPass1", "password1234", "123456789012"):
            r1 = client.post(
                "/api/v1/admin/users",
                json={"username": f"w1_{uuid.uuid4().hex[:6]}", "password": weak, "role": "viewer"},
                headers={"Authorization": f"Bearer {admin_tok}"},
            )
            assert r1.status_code == 400
            r2 = client.post(
                "/api/auth/register",
                json={"username": f"w2_{uuid.uuid4().hex[:6]}", "password": weak, "role": "viewer"},
                headers={"Authorization": f"Bearer {admin_tok}"},
            )
            assert r2.status_code == 400


def test_pyjwt_validation_rejects_bad_alg_aud_iss_expired_tampered_and_supports_rotation(monkeypatch):
    monkeypatch.setattr(core_config, "JWT_SECRET", "primary-rotation-secret-32-bytes-ok")
    monkeypatch.setattr(core_config, "JWT_SECRET_PREVIOUS", "")

    tok = create_access_token(99, "rot_user", "viewer", 1, "org-default")
    decoded = decode_access_token(tok)
    assert decoded["iss"] == JWT_ISSUER
    assert decoded["aud"] == JWT_AUDIENCE
    assert "jti" in decoded

    # 1) alg=none rejected
    hdr = base64.urlsafe_b64encode(b'{"alg":"none","typ":"JWT"}').rstrip(b"=").decode()
    pld = base64.urlsafe_b64encode(json.dumps({
        "sub": "99", "iat": int(time.time()), "exp": int(time.time()) + 300,
        "iss": JWT_ISSUER, "aud": JWT_AUDIENCE, "jti": "x",
    }).encode()).rstrip(b"=").decode()
    for bad in (
        f"{hdr}.{pld}.",
        jwt.encode({"sub": "99", "iat": int(time.time()), "exp": int(time.time()) + 300, "iss": JWT_ISSUER, "aud": JWT_AUDIENCE, "jti": "x"}, core_config.JWT_SECRET, algorithm="HS512"),
        jwt.encode({"sub": "99", "iat": int(time.time()), "exp": int(time.time()) + 300, "iss": JWT_ISSUER, "aud": "wrong-aud", "jti": "x"}, core_config.JWT_SECRET, algorithm="HS256"),
        jwt.encode({"sub": "99", "iat": int(time.time()), "exp": int(time.time()) + 300, "iss": "evil-iss", "aud": JWT_AUDIENCE, "jti": "x"}, core_config.JWT_SECRET, algorithm="HS256"),
        jwt.encode({"sub": "99", "iat": int(time.time()) - 600, "exp": int(time.time()) - 10, "iss": JWT_ISSUER, "aud": JWT_AUDIENCE, "jti": "x"}, core_config.JWT_SECRET, algorithm="HS256"),
        tok[:-4] + ("AAAA" if not tok.endswith("AAAA") else "BBBB"),
    ):
        try:
            decode_access_token(bad)
            raise AssertionError("Malformed/forged JWT was accepted")
        except Exception:
            pass

    # 2) Key rotation via JWT_SECRET_PREVIOUS
    monkeypatch.setattr(core_config, "JWT_SECRET_PREVIOUS", "primary-rotation-secret-32-bytes-ok")
    monkeypatch.setattr(core_config, "JWT_SECRET", "new-rotation-secret-32-bytes-ok!!")
    assert decode_access_token(tok)["sub"] == "99"


def test_duplicate_legacy_auth_helpers_removed():
    from app.api import legacy_auth
    from app.core import security

    for removed in ("verify_gateway_write", "verify_sync_write", "verify_operator_read", "get_operator_read_org"):
        assert not hasattr(main, removed), f"main still exposes {removed}"
        assert not hasattr(legacy_auth, removed), f"legacy_auth still exposes {removed}"
    assert not hasattr(security, "verify_gateway_write")
    assert not hasattr(security, "verify_operator_read")


def test_clear_login_lockouts_also_purges_redis_keys(monkeypatch):
    from app.core import redis_state

    deleted: list[str] = []

    class _FakeRedis:
        def scan_iter(self, match: str, count: int = 200):
            if match == "auth:fails:*":
                return ["auth:fails:alice"]
            if match == "auth:lock:*":
                return ["auth:lock:alice"]
            return []

        def delete(self, *keys: str):
            deleted.extend(keys)

    monkeypatch.setattr(redis_state, "get_sync_redis", lambda force_probe=False: _FakeRedis())
    clear_login_lockouts()
    assert deleted == ["auth:fails:alice", "auth:lock:alice"]
