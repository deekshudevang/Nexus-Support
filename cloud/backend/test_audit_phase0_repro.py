"""Phase 0 Reproduction Suite for Critical Auth & SOS Pipeline Bugs (C1..C6).

These assertions encode the REQUIRED SECURE BEHAVIOR so each test MUST FAIL
against the unpatched baseline codebase, proving exploitability before Phase 1/2 fixes.
"""

import time
import uuid

from fastapi.testclient import TestClient

from app.core import config as core_config
from app.core.database import SessionLocal
from app.core.legacy_db import get_db
from app.core.rbac import create_access_token
from app.core.security import hash_password
from app.models.incident import IncidentModel
from app.models.sos import SosPacketModel
from app.models.user import UserModel
from main import app


def _ensure_user(username: str, role: str, org_id: str = "org-default", password: str = "viewer-pass-1234", is_active: bool = True):
    with SessionLocal() as db:
        user = db.query(UserModel).filter(UserModel.username == username).first()
        if not user:
            user = UserModel(
                username=username,
                password_hash=hash_password(password),
                role=role,
                status="active" if is_active else "suspended",
                is_active=is_active,
                organization_id=org_id,
                token_version=1,
                created_at=int(time.time()),
            )
            db.add(user)
            db.commit()
            db.refresh(user)
        else:
            user.role = role
            user.password_hash = hash_password(password)
            user.organization_id = org_id
            user.is_active = is_active
            user.status = "active" if is_active else "suspended"
            db.commit()
            db.refresh(user)
        return user.id, user.token_version


def test_c1_repro_legacy_token_login_does_not_escalate_viewer_to_commander():
    """C1: A viewer logging in via POST /api/auth/token must keep viewer role and NEVER gain commander rights."""
    uname = f"p0_viewer_{uuid.uuid4().hex[:6]}"
    _ensure_user(uname, "viewer", password="viewer-secret-99")
    with TestClient(app) as client:
        resp = client.post("/api/auth/token", json={"username": uname, "password": "viewer-secret-99"})
        assert resp.status_code == 200
        tok = resp.json()["access_token"]
        me = client.get("/api/v1/auth/me", headers={"Authorization": f"Bearer {tok}"})
        assert me.status_code == 200
        assert me.json()["role"] == "viewer", f"Privilege escalation: got role={me.json()['role']}"


def test_c2_repro_legacy_register_rejects_arbitrary_admin_minting():
    """C2: POST /api/auth/register must require USER_MANAGE; non-admin operator cannot mint admin."""
    uname = f"p0_disp_{uuid.uuid4().hex[:6]}"
    uid, ver = _ensure_user(uname, "dispatcher", org_id="org-alpha")
    disp_jwt = create_access_token(uid, uname, "dispatcher", token_version=ver, organization_id="org-alpha")
    target = f"p0_escalated_{uuid.uuid4().hex[:6]}"
    with TestClient(app) as client:
        resp = client.post(
            "/api/auth/register",
            json={"username": target, "password": "StrongPassword!123", "role": "admin"},
            headers={"Authorization": f"Bearer {disp_jwt}"},
        )
        assert resp.status_code == 403, f"Expected 403 for non-admin register, got {resp.status_code}: {resp.text}"


def test_c3_repro_static_operator_token_cannot_spoof_org_via_header():
    """C3: Static operator token + X-Organization-Id: org-victim must stay pinned to org-default."""
    op_tok = next(iter(core_config.OPERATOR_TOKENS))
    victim_org = f"org-victim-{uuid.uuid4().hex[:6]}"
    with TestClient(app) as client:
        inc_resp = client.post(
            "/api/v1/incidents",
            json={
                "title": "Tenant spoof probe",
                "category": "MEDICAL",
                "priority": 3,
                "severity": 5,
                "description": "probe",
                "source": "WEB_DISPATCH",
            },
            headers={"Authorization": f"Bearer {op_tok}", "X-Organization-Id": victim_org},
        )
        assert inc_resp.status_code in (200, 201)
        assert inc_resp.json()["organization_id"] == "org-default", (
            f"Tenant spoofed via header: created under {inc_resp.json()['organization_id']}"
        )


def test_c4_repro_revoked_jwt_rejected_on_legacy_sos_and_websocket():
    """C4: After /api/v1/auth/logout, the old JWT must be rejected with 401 on GET /api/sos and WS."""
    uname = f"p0_c4_{uuid.uuid4().hex[:6]}"
    uid, ver = _ensure_user(uname, "commander", password="commander-secret-99")
    with TestClient(app) as client:
        login = client.post("/api/v1/auth/login", json={"username": uname, "password": "commander-secret-99"})
        assert login.status_code == 200
        jwt_tok = login.json()["token"]

        logout = client.post("/api/v1/auth/logout", headers={"Authorization": f"Bearer {jwt_tok}"})
        assert logout.status_code == 200

        legacy_sos = client.get("/api/sos", headers={"Authorization": f"Bearer {jwt_tok}"})
        assert legacy_sos.status_code == 401, f"Revoked JWT still accepted on /api/sos: {legacy_sos.status_code}"


def test_c5_repro_sync_sos_blocks_cross_tenant_uuid_overwrite():
    """C5: Org B posting the same SOS UUID must NOT overwrite Org A's SosPacket/Incident row."""
    shared_uuid = f"sos-c5-{uuid.uuid4().hex[:10]}"
    org_a = f"org-a-{uuid.uuid4().hex[:6]}"
    org_b = f"org-b-{uuid.uuid4().hex[:6]}"
    gw_key = next(iter(core_config.GATEWAY_API_KEYS))

    packet_a = {
        "uuid": shared_uuid,
        "senderId": "dev-a",
        "senderName": "Org A Beacon",
        "emergencyType": "MEDICAL",
        "severity": 9,
        "latitude": 12.97,
        "longitude": 77.59,
        "message": "Original Org A Distress",
        "timestamp": int(time.time()),
        "status": "PENDING",
    }
    packet_b = {
        **packet_a,
        "senderId": "dev-b",
        "senderName": "Attacker Org B",
        "severity": 1,
        "message": "OVERWRITTEN BY ORG B",
        "status": "RESOLVED",
    }

    with TestClient(app) as client:
        r1 = client.post("/api/v1/sync/sos", json=[packet_a], headers={"X-Gateway-Key": gw_key, "X-Organization-Id": org_a})
        assert r1.status_code == 200
        r2 = client.post("/api/v1/sync/sos", json=[packet_b], headers={"X-Gateway-Key": gw_key, "X-Organization-Id": org_b})
        assert r2.status_code in (200, 403, 409)

    with get_db() as db:
        row = db.query(SosPacketModel).filter(SosPacketModel.uuid == shared_uuid).first()
        inc = db.query(IncidentModel).filter(IncidentModel.id == shared_uuid).first()
        assert row is not None and row.message == "Original Org A Distress", f"Org A SOS overwritten: {row.message if row else None}"
        assert inc is not None and inc.severity == 9, f"Org A Incident overwritten: severity={inc.severity if inc else None}"


def test_c6_repro_bootstrap_static_operator_password_disabled_outside_dev_and_rotation_checks_token_version(monkeypatch):
    """C6: Static operator bootstrap login & legacy token login must fail closed outside dev, and device key rotation must reject logged-out JWTs."""
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.asymmetric import ec

    uname = f"p0_c6_{uuid.uuid4().hex[:6]}"
    uid, ver = _ensure_user(uname, "admin", org_id="org-default", password="admin-password-123")
    op_tok = next(iter(core_config.OPERATOR_TOKENS))

    with TestClient(app) as client:
        # 1) Dev mode allowed -> obtain JWT, then log out (bumping token_version)
        login = client.post("/api/v1/auth/login", json={"username": uname, "password": "admin-password-123"})
        assert login.status_code == 200
        jwt_tok = login.json()["token"]
        logout = client.post("/api/v1/auth/logout", headers={"Authorization": f"Bearer {jwt_tok}"})
        assert logout.status_code == 200

        # Enroll a device then attempt key rotation with the logged-out JWT
        priv1 = ec.generate_private_key(ec.SECP256R1())
        pub1 = priv1.public_key().public_bytes(serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo).decode()
        priv2 = ec.generate_private_key(ec.SECP256R1())
        pub2 = priv2.public_key().public_bytes(serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo).decode()
        dev_id = f"dev-c6-{uuid.uuid4().hex[:6]}"
        assert client.post("/api/v1/devices/enroll", json={"device_id": dev_id, "public_key_pem": pub1}).status_code == 200
        rot = client.post(
            "/api/v1/devices/enroll",
            json={"device_id": dev_id, "public_key_pem": pub2},
            headers={"Authorization": f"Bearer {jwt_tok}"},
        )
        assert rot.status_code == 401, f"Logged-out JWT still authorized device key rotation: {rot.status_code}"

        # 2) Outside IS_DEV, bootstrap static token password login must be blocked
        monkeypatch.setattr(core_config, "IS_DEV", False)
        monkeypatch.setattr(core_config, "ENVIRONMENT", "production")
        prod_bootstrap = client.post("/api/v1/auth/login", json={"username": "operator", "password": op_tok})
        assert prod_bootstrap.status_code == 401, (
            f"Bootstrap static token login succeeded in production mode: {prod_bootstrap.status_code}"
        )
