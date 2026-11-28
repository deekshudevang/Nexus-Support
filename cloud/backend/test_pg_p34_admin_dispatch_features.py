"""Comprehensive tests for Part 2 Admin Panel Backend APIs & Multi-Tenant RBAC (PG-P34)."""

import os
import sys
import time
import uuid
import pytest
from fastapi.testclient import TestClient

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from app.core.database import Base, SessionLocal, engine
from app.core.rbac import Role, create_access_token
from app.core.security import hash_password
from app.models.device import DeviceModel
from app.models.responder import ResponderModel
from app.models.user import UserModel
from app.services.alert_manager import alert_manager as service_alert_manager
from main import app, GATEWAY_API_KEYS
import main as backend_main


@pytest.fixture
def client():
    return TestClient(app)


@pytest.fixture
def db():
    Base.metadata.create_all(bind=engine)
    session = SessionLocal()
    try:
        yield session
    finally:
        session.close()


def _create_user_headers(db, role: str, org_id: str = "org-default") -> dict:
    uid = uuid.uuid4().hex[:8]
    user = UserModel(
        username=f"u_{role}_{uid}",
        email=f"u_{role}_{uid}@{org_id}.rescuemesh.org",
        password_hash=hash_password("StrongPass123!"),
        role=role,
        status="active",
        is_active=True,
        organization_id=org_id,
        token_version=1,
        created_at=int(time.time()),
    )
    db.add(user)
    db.commit()
    db.refresh(user)
    tok = create_access_token(
        user_id=user.id,
        username=user.username,
        role=user.role,
        token_version=user.token_version,
        organization_id=org_id,
    )
    return {"Authorization": f"Bearer {tok}"}


def _gw_headers(device_id: str = "gw-relay-01", org_id: str = "org-default") -> dict:
    gw_key = next(iter(GATEWAY_API_KEYS))
    return {
        "Authorization": f"Bearer {gw_key}",
        "X-Device-Id": device_id,
        "X-Organization-Id": org_id,
    }


def test_main_uses_shared_alert_manager_singleton():
    """Verify main.py shares alert_manager with outbox_publisher rather than shadowing it."""
    assert backend_main.alert_manager is service_alert_manager


def test_sos_provenance_and_full_status_chain(client, db):
    """Verify mesh relay provenance and 6-step status chain from sent -> resolved."""
    cmd_headers = _create_user_headers(db, Role.COMMANDER.value, "org-chain")
    resp_id_tag = uuid.uuid4().hex[:6]

    # Seed responder in same org
    r1 = ResponderModel(
        id=f"resp_{resp_id_tag}",
        callsign=f"CHAIN-{resp_id_tag}",
        responder_type="MEDICAL",
        skills=["TRAUMA"],
        organization_id="org-chain",
        availability="AVAILABLE",
        created_at=int(time.time()),
    )
    db.add(r1)
    db.commit()

    sos_id = f"sos-chain-{uuid.uuid4().hex[:10]}"
    now = int(time.time())
    sync_resp = client.post(
        "/api/v1/sync/sos",
        headers=_gw_headers(device_id="gateway-node-9", org_id="org-chain"),
        json=[
            {
                "uuid": sos_id,
                "senderId": "sender-node-1",
                "senderName": "Stranded Hiker",
                "emergencyType": "MEDICAL",
                "severity": 9,
                "latitude": 37.7749,
                "longitude": -122.4194,
                "gpsFixAvailable": True,
                "message": "Broken ankle on ridge",
                "timestamp": now - 40,
                "status": "ACKNOWLEDGED",
                "hopCount": 2,
                "relayDeviceId": "relay-node-4",
                "meshAckAt": now - 25,
            }
        ],
    )
    assert sync_resp.status_code == 200

    # Check provenance returned in /api/sos
    sos_list = client.get("/api/sos", headers=cmd_headers).json()
    matched = [s for s in sos_list if s["uuid"] == sos_id]
    assert len(matched) == 1
    assert matched[0]["originChannel"] == "MESH_RELAY"
    assert matched[0]["gatewayDeviceId"] == "gateway-node-9"
    assert matched[0]["relayDeviceId"] == "relay-node-4"
    assert matched[0]["meshAckAt"] == now - 25

    # Dispatch responder
    disp = client.post(
        f"/api/v1/incidents/{sos_id}/assignments",
        headers=cmd_headers,
        json={"responder_id": r1.id},
    )
    assert disp.status_code == 201
    asgn_id = disp.json()["id"]

    # Responder acknowledges assignment
    ack = client.post(
        f"/api/v1/assignments/{asgn_id}/transition",
        headers=cmd_headers,
        json={"new_status": "ACCEPTED", "reason": "Copy, rolling out"},
    )
    assert ack.status_code == 200

    # Close / resolve incident with notes
    triage = client.post(
        f"/api/v1/incidents/{sos_id}/transition",
        headers=cmd_headers,
        json={"new_status": "TRIAGED", "notes": "Confirmed injury"},
    )
    assert triage.status_code == 200
    disp_inc = client.post(
        f"/api/v1/incidents/{sos_id}/transition",
        headers=cmd_headers,
        json={"new_status": "DISPATCHED"},
    )
    assert disp_inc.status_code == 200
    on_scene = client.post(
        f"/api/v1/incidents/{sos_id}/transition",
        headers=cmd_headers,
        json={"new_status": "ON_SCENE"},
    )
    assert on_scene.status_code == 200
    res = client.post(
        f"/api/v1/incidents/{sos_id}/transition",
        headers=cmd_headers,
        json={"new_status": "RESOLVED", "notes": "Patient evacuated safely"},
    )
    assert res.status_code == 200

    chain_resp = client.get(
        f"/api/v1/admin/incidents/{sos_id}/status-chain",
        headers=cmd_headers,
    )
    assert chain_resp.status_code == 200
    body = chain_resp.json()
    assert body["incident_id"] == sos_id
    assert body["provenance"]["origin_channel"] == "MESH_RELAY"
    assert body["provenance"]["gateway_device_id"] == "gateway-node-9"
    assert body["provenance"]["relay_device_id"] == "relay-node-4"

    steps = {s["key"]: s for s in body["steps"]}
    assert steps["SENT"]["completed"] is True
    assert steps["MESH_ACK"]["completed"] is True
    assert steps["CLOUD_RECEIVED"]["completed"] is True
    assert steps["DISPATCHED"]["completed"] is True
    assert steps["RESPONDER_ACKNOWLEDGED"]["completed"] is True
    assert steps["RESOLVED"]["completed"] is True


def test_reassign_and_escalate_incident(client, db):
    """Verify responder reassignment frees previous responder and escalation raises priority."""
    disp_headers = _create_user_headers(db, Role.DISPATCHER.value, "org-ops")
    viewer_headers = _create_user_headers(db, Role.VIEWER.value, "org-ops")

    r1 = ResponderModel(
        id=f"resp_a_{uuid.uuid4().hex[:6]}",
        callsign=f"ALPHA-{uuid.uuid4().hex[:4]}",
        responder_type="SAR",
        skills=["RESCUE"],
        organization_id="org-ops",
        availability="AVAILABLE",
        created_at=int(time.time()),
    )
    r2 = ResponderModel(
        id=f"resp_b_{uuid.uuid4().hex[:6]}",
        callsign=f"BRAVO-{uuid.uuid4().hex[:4]}",
        responder_type="SAR",
        skills=["RESCUE"],
        organization_id="org-ops",
        availability="AVAILABLE",
        created_at=int(time.time()),
    )
    db.add_all([r1, r2])
    db.commit()

    inc_resp = client.post(
        "/api/v1/incidents",
        headers=disp_headers,
        json={
            "title": "Unresponsive climber",
            "category": "TRAPPED",
            "priority": 3,
            "severity": 4,
            "description": "Stuck on ledge",
        },
    )
    assert inc_resp.status_code == 201
    inc_id = inc_resp.json()["id"]

    # Initial dispatch to r1
    a1 = client.post(
        f"/api/v1/incidents/{inc_id}/assignments",
        headers=disp_headers,
        json={"responder_id": r1.id},
    )
    assert a1.status_code == 201

    # Viewer cannot reassign
    deny_reassign = client.post(
        f"/api/v1/incidents/{inc_id}/reassign",
        headers=viewer_headers,
        json={"responder_id": r2.id, "reason": "Unauthorized test"},
    )
    assert deny_reassign.status_code == 403

    # Dispatcher reassigns to r2
    reassigned = client.post(
        f"/api/v1/incidents/{inc_id}/reassign",
        headers=disp_headers,
        json={"responder_id": r2.id, "reason": "r1 delayed"},
    )
    assert reassigned.status_code == 200
    assert reassigned.json()["responder_id"] == r2.id

    db.expire_all()
    assert db.query(ResponderModel).filter(ResponderModel.id == r1.id).first().availability == "AVAILABLE"
    assert db.query(ResponderModel).filter(ResponderModel.id == r2.id).first().availability == "ASSIGNED"

    # Escalate incident
    esc = client.post(
        f"/api/v1/incidents/{inc_id}/escalate",
        headers=disp_headers,
        json={"reason": "No responder ack within timeout"},
    )
    assert esc.status_code == 200
    assert esc.json()["priority"] == 1


def test_admin_device_and_user_rbac_and_tenant_isolation(client, db):
    """Verify tenant isolation on devices & users and strict RBAC enforcement."""
    admin_a = _create_user_headers(db, Role.ADMIN.value, "org-alpha")
    admin_b = _create_user_headers(db, Role.ADMIN.value, "org-beta")
    disp_a = _create_user_headers(db, Role.DISPATCHER.value, "org-alpha")

    dev_a_id = f"dev-alpha-{uuid.uuid4().hex[:6]}"
    dev_a = DeviceModel(
        id=f"dev_{dev_a_id}",
        device_id=dev_a_id,
        public_key_pem="TEST_KEY",
        role="gateway",
        organization_id="org-alpha",
        status="ACTIVE",
        last_seen_at=int(time.time()),
        created_at=int(time.time()),
    )
    db.add(dev_a)
    db.commit()

    # Org B cannot see or revoke Org A's device
    list_b = client.get("/api/v1/devices", headers=admin_b).json()
    assert all(d["device_id"] != dev_a_id for d in list_b)
    revoke_cross = client.delete(f"/api/v1/devices/{dev_a_id}", headers=admin_b)
    assert revoke_cross.status_code == 404

    # Org A admin can see, revoke, and reactivate device
    list_a = client.get("/api/v1/devices", headers=admin_a).json()
    assert any(d["device_id"] == dev_a_id for d in list_a)
    revoke_ok = client.delete(f"/api/v1/devices/{dev_a_id}", headers=admin_a)
    assert revoke_ok.status_code == 200

    reactivate = client.patch(
        f"/api/v1/devices/{dev_a_id}/status",
        headers=admin_a,
        json={"status": "ACTIVE"},
    )
    assert reactivate.status_code == 200
    assert reactivate.json()["status"] == "ACTIVE"

    # Dispatcher cannot manage users (403)
    deny_users = client.get("/api/v1/admin/users", headers=disp_a)
    assert deny_users.status_code == 403

    # Admin A can create user and update role within org-alpha
    uname = f"disp_{uuid.uuid4().hex[:6]}"
    created_u = client.post(
        "/api/v1/admin/users",
        headers=admin_a,
        json={"username": uname, "password": "Password123!", "role": "dispatcher"},
    )
    assert created_u.status_code == 201
    uid = created_u.json()["id"]

    # Org B admin gets 404 trying to alter Org A user
    cross_user = client.patch(
        f"/api/v1/admin/users/{uid}",
        headers=admin_b,
        json={"role": "admin"},
    )
    assert cross_user.status_code == 404

    # Org A admin updates role to commander
    updated_u = client.patch(
        f"/api/v1/admin/users/{uid}",
        headers=admin_a,
        json={"role": "commander", "is_active": True},
    )
    assert updated_u.status_code == 200
    assert updated_u.json()["role"] == "commander"

    # Audit logs + CSV export
    logs = client.get("/api/v1/admin/audit-logs", headers=admin_a)
    assert logs.status_code == 200
    assert len(logs.json()) >= 1
    csv_resp = client.get("/api/v1/admin/audit-logs/export", headers=admin_a)
    assert csv_resp.status_code == 200
    assert "text/csv" in csv_resp.headers.get("content-type", "")
    assert "event_type" in csv_resp.text

    # System health panel
    health_resp = client.get("/api/v1/admin/health", headers=disp_a)
    assert health_resp.status_code == 200
    h = health_resp.json()
    assert h["database_status"] == "ok"
    assert "websocket_subscribers" in h
    assert "outbox_queue_size" in h
    assert any(d["device_id"] == dev_a_id for d in h["devices"])
