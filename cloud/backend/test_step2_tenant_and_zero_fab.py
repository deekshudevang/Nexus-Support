"""Step 2 TDD tests: cross-tenant stream/WS/sync isolation, enrollment auth, and Zero-Fabrication /api/sync/nodes."""

import os
import sys
import time
import uuid

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi import HTTPException
from fastapi.testclient import TestClient

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from app.core import config as core_config
from app.core.database import Base, SessionLocal, engine
from app.core.rbac import create_access_token
from app.core.security import hash_password, verify_gateway_write
from app.models.incident import IncidentModel
from app.models.push_delivery import PushSubscriptionModel
from app.models.user import UserModel
from app.services.incident_service import create_incident
from main import app


@pytest.fixture
def client():
    Base.metadata.create_all(bind=engine)
    return TestClient(app)


@pytest.fixture
def db():
    Base.metadata.create_all(bind=engine)
    session = SessionLocal()
    try:
        yield session
    finally:
        session.close()


def _make_user_token(db, role: str, org_id: str) -> str:
    uid = uuid.uuid4().hex[:8]
    user = UserModel(
        username=f"u_{org_id}_{uid}",
        email=f"u_{uid}@{org_id}.example.org",
        password_hash=hash_password("StrongPass123!"),
        role=role,
        organization_id=org_id,
        status="active",
        is_active=True,
        token_version=1,
        created_at=int(time.time()),
    )
    db.add(user)
    db.commit()
    return create_access_token(
        user_id=user.id,
        username=user.username,
        role=user.role,
        token_version=user.token_version,
        organization_id=org_id,
    )


def _gen_ec_pub_pem() -> str:
    priv = ec.generate_private_key(ec.SECP256R1())
    return priv.public_key().public_bytes(
        serialization.Encoding.PEM,
        serialization.PublicFormat.SubjectPublicKeyInfo,
    ).decode("utf-8")


def test_events_replay_strictly_isolated_by_organization(client, db):
    tok_a = _make_user_token(db, "commander", f"org-a-{uuid.uuid4().hex[:6]}")
    tok_b = _make_user_token(db, "commander", f"org-b-{uuid.uuid4().hex[:6]}")

    r_a = client.post(
        "/api/v1/incidents",
        json={"title": "Org A Secret Flood", "category": "FLOOD", "priority": 2, "severity": 4, "description": "Org A flood"},
        headers={"Authorization": f"Bearer {tok_a}"},
    )
    r_b = client.post(
        "/api/v1/incidents",
        json={"title": "Org B Wildfire", "category": "FIRE", "priority": 1, "severity": 5, "description": "Org B fire"},
        headers={"Authorization": f"Bearer {tok_b}"},
    )
    assert r_a.status_code == 201
    assert r_b.status_code == 201
    id_a = r_a.json()["id"]
    id_b = r_b.json()["id"]

    replay_b = client.get("/api/v1/events/replay?since_seq=0&limit=500", headers={"Authorization": f"Bearer {tok_b}"})
    assert replay_b.status_code == 200
    agg_ids_b = {ev["aggregate_id"] for ev in replay_b.json()["events"]}
    assert id_b in agg_ids_b
    assert id_a not in agg_ids_b, "Org B user must never receive Org A stream events on replay"


def test_websocket_replay_and_live_sos_strictly_isolated_by_organization(client, db):
    org_a = f"org-ws-a-{uuid.uuid4().hex[:6]}"
    org_b = f"org-ws-b-{uuid.uuid4().hex[:6]}"
    tok_a = _make_user_token(db, "commander", org_a)
    tok_b = _make_user_token(db, "commander", org_b)

    # Seed historical event in Org A before Org B opens WS replay
    secret_inc = create_incident(
        db=db,
        title="Org A Confidential Collapse",
        category="COLLAPSE",
        priority=1,
        severity=5,
        description="Org A collapsed building",
        source="MANUAL",
        actor_id="tester",
        organization_id=org_a,
    )

    t_b = client.post("/api/v1/auth/ws-ticket", headers={"Authorization": f"Bearer {tok_b}"}).json()["ticket"]
    t_a = client.post("/api/v1/auth/ws-ticket", headers={"Authorization": f"Bearer {tok_a}"}).json()["ticket"]

    with client.websocket_connect(f"/ws/events?ticket={t_b}&since_seq=0") as ws_b:
        auth_b = ws_b.receive_json()
        assert auth_b["type"] == "authenticated"
        replay_ids_b = set()
        while True:
            msg = ws_b.receive_json()
            if msg.get("type") == "replay_complete":
                break
            replay_ids_b.add(msg.get("aggregate_id"))
        assert secret_inc.id not in replay_ids_b, "Org B WS replay must not leak Org A events"

        # Now open Org A WS, and sync an Org A SOS packet; Org A receives it while Org B must NOT
        sos_uuid = f"sos-iso-{uuid.uuid4().hex[:8]}"
        with client.websocket_connect(f"/ws/alerts?ticket={t_a}") as ws_a:
            assert ws_a.receive_json()["type"] == "authenticated"
            sync_res = client.post(
                "/api/v1/sync/sos",
                json=[
                    {
                        "uuid": sos_uuid,
                        "senderId": "node-a-1",
                        "senderName": "Medic A",
                        "emergencyType": "MEDICAL",
                        "severity": 5,
                        "message": "Org A SOS only",
                        "timestamp": int(time.time()),
                        "status": "PENDING",
                    }
                ],
                headers={"X-Gateway-Key": "gw_key_valid_1", "X-Organization-Id": org_a},
            )
            assert sync_res.status_code == 200
            alert_a = ws_a.receive_json()
            assert alert_a["type"] == "sos_alert"
            assert alert_a["packet"]["uuid"] == sos_uuid

            # Send ping on WS B; next message on WS B must be pong (no cross-tenant sos_alert!)
            ws_b.send_json({"type": "ping"})
            next_b = ws_b.receive_json()
            assert next_b["type"] == "pong", f"Org B leaked cross-tenant message: {next_b}"


def test_legacy_sos_nodes_push_and_ack_isolated_by_organization(client, db):
    org_a = f"org-leg-a-{uuid.uuid4().hex[:6]}"
    org_b = f"org-leg-b-{uuid.uuid4().hex[:6]}"
    tok_a = _make_user_token(db, "commander", org_a)
    tok_b = _make_user_token(db, "commander", org_b)
    sos_a = f"sos-leg-a-{uuid.uuid4().hex[:6]}"

    res_sos = client.post(
        "/api/v1/sync/sos",
        json=[
            {
                "uuid": sos_a,
                "senderId": "dev-a",
                "senderName": "Alpha",
                "emergencyType": "FIRE",
                "severity": 4,
                "message": "Org A fire",
                "timestamp": int(time.time()),
                "status": "PENDING",
            }
        ],
        headers={"X-Gateway-Key": "gw_key_valid_1", "X-Organization-Id": org_a},
    )
    assert res_sos.status_code == 200

    res_node = client.post(
        "/api/sync/nodes",
        json=[
            {
                "deviceId": f"node-a-{uuid.uuid4().hex[:6]}",
                "displayName": "Node Alpha",
                "role": "RELAY",
                "batteryLevel": 80,
                "needsHelp": False,
                "latitude": 0.0,
                "longitude": 0.0,
                "timestamp": int(time.time()),
            }
        ],
        headers={"X-Gateway-Key": "gw_key_valid_1", "X-Organization-Id": org_a},
    )
    assert res_node.status_code == 200

    # Zero-Fabrication: (0.0, 0.0) node coordinates must be sanitized to None when queried back
    nodes_a = client.get("/api/nodes", headers={"Authorization": f"Bearer {tok_a}"}).json()
    assert len(nodes_a) >= 1
    assert nodes_a[0]["latitude"] is None and nodes_a[0]["longitude"] is None

    # Org B must not see Org A SOS or Nodes
    sos_b = client.get("/api/sos", headers={"Authorization": f"Bearer {tok_b}"}).json()
    assert all(item["uuid"] != sos_a for item in sos_b)
    nodes_b = client.get("/api/nodes", headers={"Authorization": f"Bearer {tok_b}"}).json()
    assert nodes_b == []

    # Cross-org web-subscribe must save actor's org_id instead of org-default
    sub_res = client.post(
        "/api/v1/push/web-subscribe",
        json={"channel": "webpush", "token_or_endpoint": f"https://push.example.org/sub/{org_b}"},
        headers={"Authorization": f"Bearer {tok_b}"},
    )
    assert sub_res.status_code == 200
    sub_row = db.query(PushSubscriptionModel).filter(PushSubscriptionModel.id == sub_res.json()["id"]).first()
    assert sub_row is not None
    assert sub_row.organization_id == org_b

    # Cross-org SOS delivery-status / ack lookup must return 404
    status_b = client.get(f"/api/v1/sos/{sos_a}/delivery-status", headers={"Authorization": f"Bearer {tok_b}"})
    assert status_b.status_code == 404


def test_sync_nodes_accepts_null_coordinates_for_zero_fabrication(client, db):
    org_id = f"org-zf-{uuid.uuid4().hex[:6]}"
    tok = _make_user_token(db, "commander", org_id)
    dev_id = f"node-zf-{uuid.uuid4().hex[:6]}"

    res = client.post(
        "/api/sync/nodes",
        json=[
            {
                "deviceId": dev_id,
                "displayName": "No-GPS Node",
                "role": "CIVILIAN",
                "batteryLevel": 55,
                "needsHelp": True,
                "latitude": None,
                "longitude": None,
                "timestamp": int(time.time()),
            }
        ],
        headers={"X-Gateway-Key": "gw_key_valid_1", "X-Organization-Id": org_id},
    )
    assert res.status_code == 200
    rows = client.get("/api/nodes", headers={"Authorization": f"Bearer {tok}"}).json()
    row = next(r for r in rows if r["deviceId"] == dev_id)
    assert row["latitude"] is None and row["longitude"] is None


def test_unauthenticated_device_enroll_cannot_spoof_org_or_bypass_prod_gate(client, monkeypatch):
    pub_pem = _gen_ec_pub_pem()
    spoof_resp = client.post(
        "/api/v1/devices/enroll",
        json={"device_id": f"dev_spoof_{uuid.uuid4().hex[:6]}", "public_key_pem": pub_pem},
        headers={"X-Organization-Id": "org-victim-tenant"},
    )
    assert spoof_resp.status_code == 403

    monkeypatch.setattr(core_config, "IS_DEV", False)
    prod_unauth = client.post(
        "/api/v1/devices/enroll",
        json={"device_id": f"dev_prod_{uuid.uuid4().hex[:6]}", "public_key_pem": pub_pem},
    )
    assert prod_unauth.status_code == 401

    with pytest.raises(HTTPException) as exc:
        verify_gateway_write(authorization=None, x_gateway_key="gw_key_valid_1")
    assert exc.value.status_code == 403
