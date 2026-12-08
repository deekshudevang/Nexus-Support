"""Phase 2 TDD tests: SOS pipeline integrity, tenant isolation, monotonicity, Zero-Fabrication, and receipts."""

import os
import sys
import tempfile
import time
import uuid

from fastapi.testclient import TestClient
from sqlalchemy import create_engine, inspect, text

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from app.core import config as core_config
from app.core.database import Base, SessionLocal, engine
from app.core.legacy_db import _ensure_additive_columns_sqlite
from app.core.rbac import create_access_token
from app.core.security import hash_password
from app.models.assignment import AssignmentModel
from app.models.incident import IncidentModel
from app.models.location_event import LocationEventModel
from app.models.responder import ResponderModel
from app.models.sos import SosPacketModel
from app.models.user import UserModel
from main import app


def _setup_db():
    Base.metadata.create_all(bind=engine)


def _gw_headers(org_id: str = "org-default", device_id: str | None = None) -> dict:
    gw_key = next(iter(core_config.GATEWAY_API_KEYS))
    hdrs = {"X-Gateway-Key": gw_key, "X-Organization-Id": org_id}
    if device_id:
        hdrs["X-Device-Id"] = device_id
    return hdrs


def _make_commander_headers(org_id: str = "org-default") -> dict:
    _setup_db()
    with SessionLocal() as db:
        u = UserModel(
            username=f"p2_cmd_{uuid.uuid4().hex[:8]}",
            password_hash=hash_password("CommanderStrong123!"),
            role="commander",
            status="active",
            is_active=True,
            organization_id=org_id,
            token_version=1,
            created_at=int(time.time()),
        )
        db.add(u)
        db.commit()
        db.refresh(u)
        tok = create_access_token(u.id, u.username, u.role, u.token_version, org_id)
        return {"Authorization": f"Bearer {tok}"}


def test_partial_batch_receipts_and_cross_tenant_uuid_isolation():
    """Mixed batch must accept same-org packet, reject cross-tenant UUID collision per packet, and never overwrite Org A."""
    _setup_db()
    org_a = f"org-p2-a-{uuid.uuid4().hex[:6]}"
    org_b = f"org-p2-b-{uuid.uuid4().hex[:6]}"
    uuid_a = f"sos-p2-a-{uuid.uuid4().hex[:8]}"
    uuid_b = f"sos-p2-b-{uuid.uuid4().hex[:8]}"
    dev_a = f"node-a-{uuid.uuid4().hex[:6]}"
    dev_b = f"node-b-{uuid.uuid4().hex[:6]}"
    dev_attacker = f"node-atk-{uuid.uuid4().hex[:6]}"
    now = int(time.time())

    pkt_a = {
        "uuid": uuid_a,
        "senderId": dev_a,
        "senderName": "Victim A",
        "emergencyType": "COLLAPSE",
        "severity": 9,
        "latitude": 12.9716,
        "longitude": 77.5946,
        "message": "Original Org A Distress",
        "timestamp": now,
        "status": "PENDING",
        "hopCount": 0,
    }
    pkt_b_valid = {
        **pkt_a,
        "uuid": uuid_b,
        "senderId": dev_b,
        "senderName": "Victim B",
        "severity": 6,
        "message": "Legit Org B Distress",
    }
    pkt_b_hijack = {
        **pkt_a,
        "senderId": dev_attacker,
        "senderName": "Attacker",
        "severity": 1,
        "message": "HIJACKED BY ORG B",
        "status": "RESOLVED",
    }

    with TestClient(app) as client:
        r1 = client.post("/api/v1/sync/sos", json=[pkt_a], headers=_gw_headers(org_a, dev_a))
        assert r1.status_code == 200

        r2 = client.post(
            "/api/v1/sync/sos",
            json=[pkt_b_valid, pkt_b_hijack],
            headers=_gw_headers(org_b, dev_b),
        )
        assert r2.status_code == 200
        body = r2.json()
        assert body["synced_count"] == 1
        by_uuid = {rec["uuid"]: rec for rec in body["receipts"]}
        assert by_uuid[uuid_b]["synced"] is True
        assert by_uuid[uuid_b]["status"] == "ACKNOWLEDGED"
        assert by_uuid[uuid_a]["synced"] is False
        assert by_uuid[uuid_a]["status"] == "REJECTED"

    with SessionLocal() as db:
        row_a = db.query(SosPacketModel).filter(SosPacketModel.uuid == uuid_a).first()
        inc_a = db.query(IncidentModel).filter(IncidentModel.id == uuid_a).first()
        row_b = db.query(SosPacketModel).filter(SosPacketModel.uuid == uuid_b).first()
        assert row_a is not None and row_a.message == "Original Org A Distress"
        assert inc_a is not None and inc_a.severity == 9
        assert row_b is not None and row_b.organization_id == org_b


def test_cross_tenant_location_event_overwrite_rejected():
    """N6: Org B must not overwrite Org A LocationEventModel by colliding eventId."""
    _setup_db()
    org_a = f"org-loc-a-{uuid.uuid4().hex[:6]}"
    org_b = f"org-loc-b-{uuid.uuid4().hex[:6]}"
    ev_id = f"loc-p2-{uuid.uuid4().hex[:8]}"
    now = int(time.time())

    payload_a = [{"eventId": ev_id, "peerId": "peer-a", "latitude": 12.97, "longitude": 77.59, "timestamp": now}]
    payload_b = [{"eventId": ev_id, "peerId": "peer-b", "latitude": 51.50, "longitude": -0.12, "timestamp": now + 1}]

    with TestClient(app) as client:
        assert client.post("/api/v1/sync/location", json=payload_a, headers=_gw_headers(org_a)).status_code == 200
        r_b = client.post("/api/v1/sync/location", json=payload_b, headers=_gw_headers(org_b))
        assert r_b.status_code in (403, 409)

    with SessionLocal() as db:
        row = db.query(LocationEventModel).filter(LocationEventModel.event_id == ev_id).first()
        assert row is not None
        assert row.organization_id == org_a
        assert row.peer_id == "peer-a"
        assert abs(row.latitude - 12.97) < 0.001


def test_sender_binding_and_monotonic_status_and_severity():
    """Re-sync must reject different senderId, block status/severity downgrade, and preserve triaged Incident status."""
    _setup_db()
    org_id = f"org-mono-{uuid.uuid4().hex[:6]}"
    sos_uuid = f"sos-mono-{uuid.uuid4().hex[:8]}"
    now = int(time.time())

    initial = {
        "uuid": sos_uuid,
        "senderId": "victim-phone-1",
        "senderName": "Victim 1",
        "emergencyType": "MEDICAL",
        "severity": 8,
        "latitude": 12.97,
        "longitude": 77.59,
        "message": "Severe bleeding",
        "timestamp": now,
        "status": "DELIVERED",
        "hopCount": 1,
    }
    spoof_sender = {**initial, "senderId": "spoof-phone-9", "message": "Sender hijacked"}
    downgrade_pkt = {**initial, "severity": 2, "status": "PENDING"}

    with TestClient(app) as client:
        assert client.post("/api/v1/sync/sos", json=[initial], headers=_gw_headers(org_id)).status_code == 200

        # Triage the incident in command center -> must never revert on subsequent mesh sync
        with SessionLocal() as db:
            inc = db.query(IncidentModel).filter(IncidentModel.id == sos_uuid).first()
            inc.status = "DISPATCHED"
            db.commit()

        r_spoof = client.post("/api/v1/sync/sos", json=[spoof_sender], headers=_gw_headers(org_id))
        assert r_spoof.status_code == 200
        rec_spoof = r_spoof.json()["receipts"][0]
        assert rec_spoof["synced"] is False
        assert rec_spoof["status"] == "REJECTED"

        r_down = client.post("/api/v1/sync/sos", json=[downgrade_pkt], headers=_gw_headers(org_id))
        assert r_down.status_code == 200

    with SessionLocal() as db:
        sos = db.query(SosPacketModel).filter(SosPacketModel.uuid == sos_uuid).first()
        inc = db.query(IncidentModel).filter(IncidentModel.id == sos_uuid).first()
        assert sos.senderId == "victim-phone-1"
        assert sos.message == "Severe bleeding"
        assert sos.status == "DELIVERED"
        assert sos.severity == 8
        assert inc.severity == 8
        assert inc.status == "DISPATCHED"


def test_zero_fabrication_null_island_half_null_equator_and_timestamp():
    """Zero-Fabrication must hold on SosPacketModel + IncidentModel, allow equator (0, 30), and reject absurd timestamps."""
    _setup_db()
    org_id = f"org-zfab-{uuid.uuid4().hex[:6]}"
    now = int(time.time())
    u_null_island = f"sos-zfab-ni-{uuid.uuid4().hex[:6]}"
    u_half_null = f"sos-zfab-hn-{uuid.uuid4().hex[:6]}"
    u_equator = f"sos-zfab-eq-{uuid.uuid4().hex[:6]}"
    u_bad_ts = f"sos-zfab-ts-{uuid.uuid4().hex[:6]}"

    packets = [
        {
            "uuid": u_null_island,
            "senderId": "dev-ni",
            "senderName": "Null Island",
            "emergencyType": "TRAP",
            "severity": 7,
            "latitude": 0.0,
            "longitude": 0.0,
            "gpsFixAvailable": True,
            "message": "Inside tunnel",
            "timestamp": now,
            "status": "PENDING",
        },
        {
            "uuid": u_half_null,
            "senderId": "dev-hn",
            "senderName": "Half Null",
            "emergencyType": "TRAP",
            "severity": 7,
            "latitude": 12.97,
            "longitude": None,
            "message": "Partial fix",
            "timestamp": now,
            "status": "PENDING",
        },
        {
            "uuid": u_equator,
            "senderId": "dev-eq",
            "senderName": "Equator",
            "emergencyType": "FLOOD",
            "severity": 6,
            "latitude": None,
            "longitude": None,
            "message": "No fix yet",
            "timestamp": now,
            "status": "PENDING",
        },
        {
            "uuid": u_bad_ts,
            "senderId": "dev-ts",
            "senderName": "Future",
            "emergencyType": "FIRE",
            "severity": 5,
            "latitude": 12.0,
            "longitude": 77.0,
            "message": "Clock travel",
            "timestamp": now + 86400 * 365,
            "status": "PENDING",
        },
    ]

    with TestClient(app) as client:
        r = client.post("/api/v1/sync/sos", json=packets, headers=_gw_headers(org_id))
        assert r.status_code == 200
        receipts = {x["uuid"]: x for x in r.json()["receipts"]}
        assert receipts[u_null_island]["synced"] is True
        assert receipts[u_half_null]["synced"] is True
        assert receipts[u_equator]["synced"] is True
        assert receipts[u_bad_ts]["synced"] is False
        assert receipts[u_bad_ts]["status"] == "REJECTED"

        # Now upgrade equator packet with valid latitude=0.0, longitude=30.0
        r_eq = client.post(
            "/api/v1/sync/sos",
            json=[{**packets[2], "latitude": 0.0, "longitude": 30.0, "gpsFixAvailable": True}],
            headers=_gw_headers(org_id),
        )
        assert r_eq.status_code == 200

    with SessionLocal() as db:
        ni_sos = db.query(SosPacketModel).filter(SosPacketModel.uuid == u_null_island).first()
        ni_inc = db.query(IncidentModel).filter(IncidentModel.id == u_null_island).first()
        assert ni_sos.latitude is None and ni_sos.longitude is None and not ni_sos.gpsFixAvailable
        assert ni_inc.latitude is None and ni_inc.longitude is None

        hn_sos = db.query(SosPacketModel).filter(SosPacketModel.uuid == u_half_null).first()
        hn_inc = db.query(IncidentModel).filter(IncidentModel.id == u_half_null).first()
        assert hn_sos.latitude is None and hn_sos.longitude is None and not hn_sos.gpsFixAvailable
        assert hn_inc.latitude is None and hn_inc.longitude is None

        eq_inc = db.query(IncidentModel).filter(IncidentModel.id == u_equator).first()
        assert eq_inc.latitude == 0.0 and eq_inc.longitude == 30.0

        assert db.query(SosPacketModel).filter(SosPacketModel.uuid == u_bad_ts).first() is None


def test_piggybacked_assignment_updates_enforce_state_machine_and_ownership():
    """sync_sos X-Assignment-Updates must enforce ALLOWED_ASSIGNMENT_TRANSITIONS and responder ownership."""
    _setup_db()
    org_id = f"org-asgn-{uuid.uuid4().hex[:6]}"
    now = int(time.time())
    inc_id = f"inc-asgn-{uuid.uuid4().hex[:6]}"
    resp_id = f"resp-asgn-{uuid.uuid4().hex[:6]}"
    asgn_id = f"asgn-p2-{uuid.uuid4().hex[:6]}"
    dev_owner = f"dev-owner-{uuid.uuid4().hex[:6]}"
    dev_other = f"dev-other-{uuid.uuid4().hex[:6]}"

    with SessionLocal() as db:
        db.add(IncidentModel(
            id=inc_id, title="Collapse", category="COLLAPSE", priority=1, severity=5,
            status="DISPATCHED", organization_id=org_id, version=1, created_at=now, updated_at=now,
        ))
        db.add(ResponderModel(
            id=resp_id, callsign="Team-1", device_id=dev_owner, organization_id=org_id, created_at=now,
        ))
        db.add(AssignmentModel(
            id=asgn_id, incident_id=inc_id, responder_id=resp_id, organization_id=org_id,
            status="DISPATCHED", offered_at=now,
        ))
        db.commit()

    pkt = [{
        "uuid": f"sos-asgn-{uuid.uuid4().hex[:6]}",
        "senderId": dev_other,
        "senderName": "Other",
        "emergencyType": "PATROL",
        "severity": 3,
        "message": "Ping",
        "timestamp": now,
        "status": "PENDING",
    }]

    with TestClient(app) as client:
        # 1. Wrong device attempting to accept another responder's assignment
        hdr_other = {**_gw_headers(org_id, dev_other), "X-Ack-Assignment-Ids": asgn_id}
        assert client.post("/api/v1/sync/sos", json=pkt, headers=hdr_other).status_code == 200
        with SessionLocal() as db:
            assert db.query(AssignmentModel).filter(AssignmentModel.id == asgn_id).first().status == "DISPATCHED"

        # 2. Owner device attempting illegal transition DISPATCHED -> COMPLETED (skipping ACCEPTED/ON_SCENE)
        hdr_illegal = {**_gw_headers(org_id, dev_owner), "X-Assignment-Updates": f"{asgn_id}:COMPLETED"}
        assert client.post("/api/v1/sync/sos", json=[{**pkt[0], "uuid": f"sos-asgn2-{uuid.uuid4().hex[:6]}"}], headers=hdr_illegal).status_code == 200
        with SessionLocal() as db:
            assert db.query(AssignmentModel).filter(AssignmentModel.id == asgn_id).first().status == "DISPATCHED"


def test_n5_sqlite_additive_columns_does_not_drop_sos_provenance_columns():
    """N5: Legacy SQLite sos_packets table must receive ALL provenance columns plus organization_id."""
    with tempfile.TemporaryDirectory() as tmp:
        eng = create_engine(f"sqlite:///{os.path.join(tmp, 'legacy.db')}")
        try:
            with eng.begin() as conn:
                conn.execute(text(
                    'CREATE TABLE sos_packets (uuid VARCHAR(128) PRIMARY KEY, "senderId" VARCHAR(128))'
                ))
            _ensure_additive_columns_sqlite(eng)
            cols = {c["name"] for c in inspect(eng).get_columns("sos_packets")}
            assert {"originChannel", "gatewayDeviceId", "relayDeviceId", "meshAckAt", "organization_id"}.issubset(cols), (
                f"Missing backfilled columns in sos_packets: {cols}"
            )
        finally:
            eng.dispose()


def test_missing_sos_ack_returns_404_and_android_contract_replay():
    """2.5 + Android DTO contract replay: unknown SOS ID returns 404 on /ack; Android payload roundtrips cleanly."""
    cmd_hdrs = _make_commander_headers("org-default")
    sos_uuid = f"android-dto-{uuid.uuid4().hex[:8]}"
    now = int(time.time())
    # Exact serialized shape emitted by Android GatewaySyncWorker SosSyncPacketDto
    android_payload = [{
        "uuid": sos_uuid,
        "senderId": "android-device-abc",
        "senderName": "Field Node",
        "emergencyType": "MEDICAL",
        "severity": 9,
        "latitude": 12.9716,
        "longitude": 77.5946,
        "gpsFixAvailable": True,
        "message": "Need trauma kit",
        "timestamp": now,
        "status": "PENDING",
        "hopCount": 2,
        "originChannel": "MESH_RELAY",
        "gatewayDeviceId": "android-gw-xyz",
        "relayDeviceId": None,
        "meshAckAt": None,
    }]

    with TestClient(app) as client:
        r_missing = client.post(
            f"/api/v1/sos/nonexistent-{uuid.uuid4().hex[:8]}/ack",
            json={"recipient": "cmd-1", "signature": "a" * 32},
            headers=cmd_hdrs,
        )
        assert r_missing.status_code == 404

        r_android = client.post(
            "/api/v1/sync/sos",
            json=android_payload,
            headers={**_gw_headers("org-default", "android-gw-xyz")},
        )
        assert r_android.status_code == 200
        body = r_android.json()
        assert body["status"] == "success"
        assert body["synced_count"] == 1
        assert body["receipts"] == [{"uuid": sos_uuid, "status": "ACKNOWLEDGED", "synced": True}]


def test_relayed_sos_status_normalizes_to_reported_and_returns_responder_ack_downlink():
    """F8b/c: RELAYED SOS creates REPORTED incident (no 409 on transition) and responder acceptance emits sos_acks."""
    from app.models.responder import ResponderModel

    org_id = f"org-relayed-{uuid.uuid4().hex[:6]}"
    cmd_hdrs = _make_commander_headers(org_id)
    sos_uuid = f"relayed-sos-{uuid.uuid4().hex[:8]}"
    resp_id = f"resp-{uuid.uuid4().hex[:6]}"
    gw_dev = f"gw-rel-{uuid.uuid4().hex[:6]}"
    victim_dev = f"victim-rel-{uuid.uuid4().hex[:6]}"
    resp_dev = f"resp-dev-{uuid.uuid4().hex[:6]}"
    now = int(time.time())

    with SessionLocal() as db:
        if not db.query(ResponderModel).filter(ResponderModel.id == resp_id).first():
            db.add(
                ResponderModel(
                    id=resp_id,
                    callsign=f"ALPHA-{uuid.uuid4().hex[:4]}",
                    responder_type="SAR",
                    availability="AVAILABLE",
                    device_id=resp_dev,
                    organization_id=org_id,
                    created_at=now,
                )
            )
            db.commit()

    with TestClient(app) as client:
        r_sync = client.post(
            "/api/v1/sync/sos",
            json=[{
                "uuid": sos_uuid,
                "senderId": victim_dev,
                "senderName": "Victim 1",
                "emergencyType": "TRAPPED",
                "severity": 5,
                "latitude": 12.97,
                "longitude": 77.59,
                "gpsFixAvailable": True,
                "message": "Relayed from deadzone",
                "timestamp": now,
                "status": "RELAYED",
                "hopCount": 1,
                "originChannel": "MESH_RELAY",
                "gatewayDeviceId": gw_dev,
            }],
            headers=_gw_headers(org_id, gw_dev),
        )
        assert r_sync.status_code == 200, r_sync.text

        with SessionLocal() as db:
            inc = db.query(IncidentModel).filter(IncidentModel.id == sos_uuid).first()
            assert inc is not None
            assert inc.status == "REPORTED"

        # Transition incident cleanly without 409
        r_triage = client.post(
            f"/api/v1/incidents/{sos_uuid}/transition",
            json={"new_status": "TRIAGED"},
            headers=cmd_hdrs,
        )
        assert r_triage.status_code == 200, r_triage.text

        # Assign responder & accept -> next /sync/sos call returns sos_acks for the reporter/gateway
        r_assign = client.post(
            f"/api/v1/incidents/{sos_uuid}/assignments",
            json={"responder_id": resp_id},
            headers=cmd_hdrs,
        )
        assert r_assign.status_code in (200, 201), r_assign.text
        asgn_id = r_assign.json()["id"]

        r_accept = client.post(
            f"/api/v1/sync/assignments/{asgn_id}/status",
            json={"status": "ACCEPTED", "device_id": resp_dev},
            headers=_gw_headers(org_id, resp_dev),
        )
        assert r_accept.status_code == 200, r_accept.text

        r_poll = client.post(
            "/api/v1/sync/sos",
            json=[],
            headers=_gw_headers(org_id, victim_dev),
        )
        assert r_poll.status_code == 200, r_poll.text
        sos_acks = {item["uuid"]: item for item in r_poll.json()["sos_acks"]}
        assert sos_uuid in sos_acks
        assert sos_acks[sos_uuid]["responder_status"] == "ACCEPTED"
        assert sos_acks[sos_uuid]["responder_ack_at"] is not None
