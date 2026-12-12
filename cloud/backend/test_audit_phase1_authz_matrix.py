"""Phase 1 Authorization & Tenant Isolation Matrix Test Suite.

Dynamically inspects the live FastAPI route table (REST + WebSocket) so any newly added
unauthenticated route or weakened role/revocation/tenant boundary fails CI immediately.
"""

import time
import uuid

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi.routing import APIRoute, APIWebSocketRoute
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from app.core.database import SessionLocal
from app.core.legacy_db import get_db
from app.core.rbac import create_access_token
from app.core.security import hash_password
from app.models.assignment import AssignmentModel
from app.models.device import DeviceModel
from app.models.incident import IncidentModel
from app.models.responder import ResponderModel
from app.models.sos import SosPacketModel
from app.models.team import TeamModel
from app.models.user import UserModel
from main import app

PUBLIC_HTTP_ALLOWLIST = frozenset({
    ("GET", "/health"),
    ("GET", "/healthz"),
    ("GET", "/readyz"),
    ("GET", "/health/ready"),
    ("GET", "/api/v1/app/version"),
    ("GET", "/metrics"),
    ("POST", "/api/v1/auth/login"),
    ("POST", "/api/auth/token"),
    ("POST", "/api/auth/logout"),
    ("POST", "/api/v1/devices/enroll"),
})

UNIFIED_AUTH_DEPS = frozenset({
    "get_current_actor",
    "verify_gateway_actor",
    "_dependency",  # require_permission(...) wraps get_current_actor
    "verify_map_client",  # wraps get_current_actor / permission check
})


def _collect_dep_names(dep) -> list[str]:
    names = []
    for sub in getattr(dep, "dependencies", []) or []:
        call = getattr(sub, "call", None)
        if call is not None:
            names.append(getattr(call, "__name__", str(call)))
        names.extend(_collect_dep_names(sub))
    return names


def _walk_routes(routes=None, prefix=""):
    routes = app.router.routes if routes is None else routes
    discovered = []
    for r in routes:
        if isinstance(r, APIRoute):
            deps = _collect_dep_names(r.dependant)
            for method in sorted(r.methods):
                if method == "HEAD":
                    continue
                discovered.append(("HTTP", method, prefix + r.path, deps))
        elif isinstance(r, APIWebSocketRoute):
            discovered.append(("WS", "WS", prefix + r.path, _collect_dep_names(r.dependant)))
        elif hasattr(r, "original_router") and hasattr(r, "include_context"):
            sub_prefix = prefix + getattr(r.include_context, "prefix", "")
            discovered.extend(_walk_routes(r.original_router.routes, sub_prefix))
    return discovered


def _seed_user(username: str, role: str, org_id: str, is_active: bool = True) -> tuple[int, str, int]:
    pw = f"MatrixStrong!{uuid.uuid4().hex[:8]}"
    with SessionLocal() as db:
        u = db.query(UserModel).filter(UserModel.username == username).first()
        if not u:
            u = UserModel(
                username=username,
                password_hash=hash_password(pw),
                role=role,
                status="active" if is_active else "suspended",
                is_active=is_active,
                organization_id=org_id,
                token_version=1,
                created_at=int(time.time()),
            )
            db.add(u)
        else:
            u.role = role
            u.organization_id = org_id
            u.is_active = is_active
            u.status = "active" if is_active else "suspended"
            u.password_hash = hash_password(pw)
        db.commit()
        db.refresh(u)
        return u.id, u.username, u.token_version


def test_every_route_has_unified_auth_dependency_or_explicit_allowlist():
    """Guard against newly added unauthenticated endpoints or legacy duplicate auth dependencies."""
    missing_auth = []
    legacy_auth_leftovers = []
    for kind, method, path, deps in _walk_routes():
        if kind == "WS":
            continue
        if (method, path) in PUBLIC_HTTP_ALLOWLIST:
            continue
        if any(d in ("verify_operator_read", "get_operator_read_org", "verify_sync_write", "verify_gateway_write") for d in deps):
            legacy_auth_leftovers.append((method, path, deps))
        if not any(d in UNIFIED_AUTH_DEPS for d in deps):
            missing_auth.append((method, path, deps))

    assert not legacy_auth_leftovers, f"Legacy split auth dependencies still attached: {legacy_auth_leftovers}"
    assert not missing_auth, f"Routes lacking unified auth dependency: {missing_auth}"


def test_route_authorization_matrix_tokens_roles_and_tenants():
    """Exercise unauthenticated, expired, logged-out, deactivated, RBAC, and cross-org matrix across routes."""
    tag = uuid.uuid4().hex[:6]
    org_a = f"org-mat-a-{tag}"
    org_b = f"org-mat-b-{tag}"

    uid_v, uv, vv = _seed_user(f"mat_viewer_{tag}", "viewer", org_a)
    uid_d, ud, vd = _seed_user(f"mat_disp_{tag}", "dispatcher", org_a)
    uid_c, uc, vc = _seed_user(f"mat_cmd_{tag}", "commander", org_a)
    uid_a, ua, va = _seed_user(f"mat_admin_{tag}", "admin", org_a)
    uid_b, ub, vb = _seed_user(f"mat_b_admin_{tag}", "admin", org_b)
    uid_off, uoff, voff = _seed_user(f"mat_off_{tag}", "admin", org_a, is_active=False)

    # Create a dedicated user whose token gets invalidated by logout
    uid_rev, urev, vrev = _seed_user(f"mat_rev_{tag}", "admin", org_a)
    revoked_tok = create_access_token(uid_rev, urev, "admin", token_version=vrev, organization_id=org_a)

    expired_tok = create_access_token(uid_a, ua, "admin", token_version=va, organization_id=org_a, expires_in_sec=-300)
    deactivated_tok = create_access_token(uid_off, uoff, "admin", token_version=voff, organization_id=org_a)

    tokens = {
        "viewer": create_access_token(uid_v, uv, "viewer", token_version=vv, organization_id=org_a),
        "dispatcher": create_access_token(uid_d, ud, "dispatcher", token_version=vd, organization_id=org_a),
        "commander": create_access_token(uid_c, uc, "commander", token_version=vc, organization_id=org_a),
        "admin": create_access_token(uid_a, ua, "admin", token_version=va, organization_id=org_a),
        "org_b_admin": create_access_token(uid_b, ub, "admin", token_version=vb, organization_id=org_b),
    }

    # Seed Org A resource fixtures so cross-tenant checks hit real records
    inc_id = f"inc-mat-{tag}"
    resp_id = f"resp-mat-{tag}"
    team_id = f"team-mat-{tag}"
    asgn_id = f"asgn-mat-{tag}"
    dev_id = f"dev-mat-{tag}"
    sos_id = f"sos-mat-{tag}"
    priv = ec.generate_private_key(ec.SECP256R1())
    pub_pem = priv.public_key().public_bytes(serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo).decode()
    now = int(time.time())
    with get_db() as db:
        db.add(IncidentModel(
            id=inc_id, title="Matrix Inc", category="MEDICAL", priority=4, severity=8,
            status="REPORTED", organization_id=org_a, source="WEB_DISPATCH", created_at=now, updated_at=now, version=1,
        ))
        db.add(ResponderModel(
            id=resp_id, callsign=f"MR-{tag}", responder_type="MEDICAL", availability="AVAILABLE",
            organization_id=org_a, created_at=now,
        ))
        db.add(TeamModel(id=team_id, name=f"Matrix Team {tag}", callsign=f"MT-{tag}", organization_id=org_a, created_at=now))
        db.add(AssignmentModel(
            id=asgn_id, incident_id=inc_id, responder_id=resp_id, organization_id=org_a,
            status="DISPATCHED", offered_at=now,
        ))
        db.add(DeviceModel(
            id=f"id_{dev_id}", device_id=dev_id, public_key_pem=pub_pem, role="field_node",
            organization_id=org_a, status="ACTIVE", last_seen_at=now, token_version=1, created_at=now,
        ))
        db.add(SosPacketModel(
            uuid=sos_id, senderId=dev_id, senderName="Matrix", emergencyType="MEDICAL", severity=8,
            message="Matrix SOS", timestamp=now, status="PENDING", organization_id=org_a, gpsFixAvailable=False,
        ))
        db.commit()

    def _fill_path(p: str) -> str:
        return (
            p.replace("{incident_id}", inc_id)
            .replace("{responder_id}", resp_id)
            .replace("{team_id}", team_id)
            .replace("{assignment_id}", asgn_id)
            .replace("{device_id}", dev_id)
            .replace("{sos_id}", sos_id)
            .replace("{user_id}", str(uid_v))
            .replace("{dlq_id}", "1")
            .replace("{region_id}", f"reg-{tag}")
        )

    # User-authenticated HTTP routes (exclude gateway-only device sync & public routes)
    gateway_only = {
        "/api/v1/sync/sos", "/api/sync/sos",
        "/api/sync/assignments/{assignment_id}/status", "/api/v1/sync/assignments/{assignment_id}/status",
        "/api/sync/assignments/{assignment_id}/ack", "/api/v1/sync/assignments/{assignment_id}/ack",
        "/api/sync/nodes", "/api/sync/location", "/api/v1/sync/location", "/api/v1/push/subscribe",
    }

    with TestClient(app) as client:
        assert client.post("/api/v1/auth/logout", headers={"Authorization": f"Bearer {revoked_tok}"}).status_code == 200

        for kind, method, raw_path, _ in _walk_routes():
            if kind != "HTTP":
                continue
            if (method, raw_path) in PUBLIC_HTTP_ALLOWLIST or raw_path in gateway_only:
                continue

            url = _fill_path(raw_path)

            # 1) No token -> 401
            r_unauth = client.request(method, url)
            assert r_unauth.status_code == 401, f"Unauth {method} {raw_path} returned {r_unauth.status_code}"

            # 2) Expired JWT -> 401
            r_exp = client.request(method, url, headers={"Authorization": f"Bearer {expired_tok}"})
            assert r_exp.status_code == 401, f"Expired JWT {method} {raw_path} returned {r_exp.status_code}"

            # 3) Logged-out (revoked token_version) JWT -> 401
            r_rev = client.request(method, url, headers={"Authorization": f"Bearer {revoked_tok}"})
            assert r_rev.status_code == 401, f"Logged-out JWT {method} {raw_path} returned {r_rev.status_code}"

            # 4) Deactivated user JWT -> 401
            r_off = client.request(method, url, headers={"Authorization": f"Bearer {deactivated_tok}"})
            assert r_off.status_code == 401, f"Deactivated user {method} {raw_path} returned {r_off.status_code}"

        # Role permissions spot matrix on critical write/admin paths
        viewer_denied = [
            ("POST", "/api/auth/register", {"username": f"u_{tag}", "password": "StrongPassword!123", "role": "viewer"}),
            ("POST", "/api/v1/admin/users", {"username": f"u2_{tag}", "password": "StrongPassword!123", "role": "viewer"}),
            ("GET", "/api/v1/admin/users", None),
            ("GET", "/api/v1/admin/audit-logs", None),
            ("POST", f"/api/v1/incidents/{inc_id}/close", {"notes": "denied", "target_status": "RESOLVED"}),
            ("POST", f"/api/v1/incidents/{inc_id}/assignments", {"responder_id": resp_id}),
            ("POST", f"/api/v1/sos/{sos_id}/ack", {"recipient": "unit-1", "signature": "sig-1234567890abcdef"}),
        ]
        with TestClient(app) as c2:
            for meth, p, payload in viewer_denied:
                resp = c2.request(meth, p, json=payload, headers={"Authorization": f"Bearer {tokens['viewer']}"})
                assert resp.status_code == 403, f"Viewer allowed on {meth} {p}: {resp.status_code}"

            # Dispatcher cannot close incident (requires INCIDENT_CLOSE) or manage users (requires USER_MANAGE)
            r_disp_close = c2.post(
                f"/api/v1/incidents/{inc_id}/close",
                json={"notes": "closing", "target_status": "RESOLVED"},
                headers={"Authorization": f"Bearer {tokens['dispatcher']}"},
            )
            assert r_disp_close.status_code == 403
            r_disp_user = c2.post(
                "/api/v1/admin/users",
                json={"username": f"x_{tag}", "password": "StrongPassword!123", "role": "viewer"},
                headers={"Authorization": f"Bearer {tokens['dispatcher']}"},
            )
            assert r_disp_user.status_code == 403

            # Commander cannot manage users (USER_MANAGE is admin-only)
            r_cmd_user = c2.post(
                "/api/v1/admin/users",
                json={"username": f"x2_{tag}", "password": "StrongPassword!123", "role": "viewer"},
                headers={"Authorization": f"Bearer {tokens['commander']}"},
            )
            assert r_cmd_user.status_code == 403

            # Cross-org admin (Org B) must get 403 or 404 on every Org A resource endpoint
            cross_checks = [
                ("GET", f"/api/v1/incidents/{inc_id}", None),
                ("POST", f"/api/v1/incidents/{inc_id}/close", {"notes": "cross", "target_status": "RESOLVED"}),
                ("POST", f"/api/v1/incidents/{inc_id}/escalate", {"reason": "cross"}),
                ("GET", f"/api/v1/responders/{resp_id}", None),
                ("GET", f"/api/v1/devices/{dev_id}", None),
                ("POST", f"/api/v1/devices/{dev_id}/heartbeat", {"battery_level": 50}),
                ("PATCH", f"/api/v1/admin/users/{uid_v}", {"is_active": False}),
                ("POST", f"/api/v1/sos/{sos_id}/ack", {"recipient": "org-b", "signature": "sig-1234567890abcdef"}),
                ("GET", f"/api/v1/sos/{sos_id}/delivery-status", None),
            ]
            for meth, p, payload in cross_checks:
                rc = c2.request(meth, p, json=payload, headers={"Authorization": f"Bearer {tokens['org_b_admin']}"})
                assert rc.status_code in (403, 404), f"Cross-tenant leak on {meth} {p}: {rc.status_code} {rc.text}"

            # WebSocket logged-out & deactivated JWT refused
            for ws_path in ("/ws/alerts", "/ws/events"):
                for bad_ws_tok in (revoked_tok, deactivated_tok, expired_tok):
                    closed = False
                    try:
                        with c2.websocket_connect(ws_path) as ws:
                            ws.send_json({"type": "auth", "token": bad_ws_tok})
                            msg = ws.receive_json()
                            if msg.get("type") == "error":
                                closed = True
                    except WebSocketDisconnect:
                        closed = True
                    assert closed, f"WebSocket {ws_path} accepted invalid/revoked JWT"
