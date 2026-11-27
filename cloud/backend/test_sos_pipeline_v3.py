"""End-to-end tests for SOS pipeline reliability v3 (signatures, flood protection, dedup, cancel, ack, WS replay)."""

import base64
import os
import time
import uuid

os.environ.setdefault("ENVIRONMENT", "development")
os.environ.setdefault("GATEWAY_API_KEYS", "gw_key_valid_1,gw_key_valid_2,meshlink_gw_dev_secret")
os.environ.setdefault("OPERATOR_TOKENS", "op_token_valid_1,op_token_valid_2,meshlink_dev_secret")

import pytest
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi.testclient import TestClient

from main import app, generate_ws_ticket, init_db, get_db

GW_HEADERS = {"X-Gateway-Key": "meshlink_gw_dev_secret"}
OP_HEADERS = {"Authorization": "Bearer op_token_valid_1"}


@pytest.fixture(autouse=True)
def _reset_rate_limits():
    import main
    main._ip_request_history.clear()
    init_db()
    yield
    main._ip_request_history.clear()


def _client() -> TestClient:
    return TestClient(app)


def _sign_sos(private_key, pkt_uuid: str, sender_id: str, ts: int, emergency_type: str, severity: int) -> tuple[str, str]:
    canonical = f"{pkt_uuid}|{sender_id}|{ts}|{emergency_type}|{severity}".encode("utf-8")
    sig_der = private_key.sign(canonical, ec.ECDSA(hashes.SHA256()))
    sig_b64 = base64.b64encode(sig_der).decode("ascii")
    pub_der = private_key.public_key().public_bytes(
        serialization.Encoding.DER,
        serialization.PublicFormat.SubjectPublicKeyInfo,
    )
    pub_b64 = base64.b64encode(pub_der).decode("ascii")
    return sig_b64, pub_b64


def test_sos_ecdsa_signature_tagging_never_drops():
    client = _client()
    priv = ec.generate_private_key(ec.SECP256R1())
    ts = int(time.time())

    id_ok = f"sos-sig-ok-{uuid.uuid4().hex[:8]}"
    sig_ok, pub_ok = _sign_sos(priv, id_ok, "node-sig-1", ts, "MEDICAL", 10)

    id_bad = f"sos-sig-bad-{uuid.uuid4().hex[:8]}"
    sig_bad = base64.b64encode(b"tampered-signature-bytes").decode("ascii")

    id_none = f"sos-sig-none-{uuid.uuid4().hex[:8]}"

    res = client.post(
        "/api/v1/sync/sos",
        json=[
            {
                "uuid": id_ok,
                "senderId": "node-sig-1",
                "senderName": "Alice",
                "emergencyType": "MEDICAL",
                "severity": 10,
                "latitude": 12.9716,
                "longitude": 77.5946,
                "gpsFixAvailable": True,
                "message": "Signed SOS",
                "timestamp": ts,
                "status": "PENDING",
                "hopCount": 0,
                "signature": sig_ok,
                "publicKey": pub_ok,
            },
            {
                "uuid": id_bad,
                "senderId": "node-sig-1",
                "senderName": "Alice",
                "emergencyType": "FIRE",
                "severity": 10,
                "latitude": None,
                "longitude": None,
                "gpsFixAvailable": False,
                "message": "Invalid signature must still ingest",
                "timestamp": ts,
                "status": "PENDING",
                "hopCount": 1,
                "signature": sig_bad,
                "publicKey": pub_ok,
            },
            {
                "uuid": id_none,
                "senderId": "node-sig-1",
                "senderName": "Alice",
                "emergencyType": "OTHER",
                "severity": 8,
                "latitude": None,
                "longitude": None,
                "gpsFixAvailable": False,
                "message": "Unsigned legacy SOS",
                "timestamp": ts,
                "status": "PENDING",
                "hopCount": 2,
            },
        ],
        headers=GW_HEADERS,
    )
    assert res.status_code == 200
    body = res.json()
    assert body["synced_count"] == 3
    by_id = {r["uuid"]: r for r in body["receipts"]}
    assert by_id[id_ok]["status"] == "RECEIVED_BY_COMMAND"
    assert by_id[id_ok]["signature_status"] == "VERIFIED"
    assert by_id[id_bad]["signature_status"] == "INVALID"
    assert by_id[id_none]["signature_status"] == "UNVERIFIED"


def test_sos_two_relay_dedup_and_flood_flagging():
    client = _client()
    ts = int(time.time())
    relay_uuid = f"sos-dedup-{uuid.uuid4().hex[:8]}"

    # First relay arrives with hopCount=3 and no GPS fix
    res1 = client.post(
        "/api/v1/sync/sos",
        json=[{
            "uuid": relay_uuid,
            "senderId": "node-relay-sender",
            "senderName": "Relay Victim",
            "emergencyType": "TRAPPED",
            "severity": 10,
            "latitude": None,
            "longitude": None,
            "gpsFixAvailable": False,
            "message": "Trapped on 2nd floor",
            "timestamp": ts,
            "status": "PENDING",
            "hopCount": 3,
        }],
        headers=GW_HEADERS,
    )
    assert res1.status_code == 200

    # Second relay delivers same SOS with fewer hops (hopCount=1) and GPS fix
    res2 = client.post(
        "/api/v1/sync/sos",
        json=[{
            "uuid": relay_uuid,
            "senderId": "node-relay-sender",
            "senderName": "Relay Victim",
            "emergencyType": "TRAPPED",
            "severity": 10,
            "latitude": 12.9721,
            "longitude": 77.5951,
            "gpsFixAvailable": True,
            "message": "Trapped on 2nd floor",
            "timestamp": ts,
            "status": "RELAYED",
            "hopCount": 1,
        }],
        headers=GW_HEADERS,
    )
    assert res2.status_code == 200

    sos_list = client.get("/api/sos", headers=OP_HEADERS).json()
    row = next(r for r in sos_list if r["uuid"] == relay_uuid)
    assert row["hopCount"] == 1
    assert row["relay_count"] == 2
    assert row["gpsFixAvailable"] is True

    # Flood protection: 12 packets from one sender within 60s keeps all 12, flags >10
    flood_sender = f"flood-sender-{uuid.uuid4().hex[:6]}"
    batch = [
        {
            "uuid": f"sos-flood-{flood_sender}-{i}",
            "senderId": flood_sender,
            "senderName": "Rapid Sender",
            "emergencyType": "MEDICAL",
            "severity": 10,
            "latitude": None,
            "longitude": None,
            "gpsFixAvailable": False,
            "message": f"Burst {i}",
            "timestamp": ts + i,
            "status": "PENDING",
            "hopCount": 0,
        }
        for i in range(12)
    ]
    res_flood = client.post("/api/v1/sync/sos", json=batch, headers=GW_HEADERS)
    assert res_flood.status_code == 200
    assert res_flood.json()["synced_count"] == 12
    flagged = [r for r in res_flood.json()["receipts"] if r["suspected_flood"]]
    assert len(flagged) == 2


def test_sos_cancel_propagation_and_dispatcher_ack_downlink():
    client = _client()
    ts = int(time.time())
    sos_id = f"sos-flow-{uuid.uuid4().hex[:8]}"
    sender_id = f"sender-ack-{uuid.uuid4().hex[:6]}"

    res = client.post(
        "/api/v1/sync/sos",
        json=[{
            "uuid": sos_id,
            "senderId": sender_id,
            "senderName": "Field Unit",
            "emergencyType": "INJURY",
            "severity": 10,
            "latitude": 12.97,
            "longitude": 77.59,
            "gpsFixAvailable": True,
            "message": "Need extraction",
            "timestamp": ts,
            "status": "PENDING",
            "hopCount": 2,
        }],
        headers=GW_HEADERS,
    )
    assert res.status_code == 200

    # Dispatcher acknowledges (transitions incident REPORTED -> TRIAGED)
    tr_res = client.post(
        f"/api/v1/incidents/{sos_id}/transition",
        json={"new_status": "TRIAGED", "notes": "Dispatch unit A"},
        headers=OP_HEADERS,
    )
    assert tr_res.status_code == 200
    assert tr_res.json()["ack_status"] == "ACKNOWLEDGED"

    # Gateway next poll receives dispatcher ACK in sos_acks downlinks
    poll_res = client.post(
        f"/api/v1/sync/sos?device_id={sender_id}",
        json=[],
        headers=GW_HEADERS,
    )
    assert poll_res.status_code == 200
    acks = poll_res.json()["sos_acks"]
    assert any(a["uuid"] == sos_id and a["ack_status"] == "ACKNOWLEDGED" for a in acks)

    # Sender subsequently sends CANCELLED update
    cancel_res = client.post(
        "/api/v1/sync/sos",
        json=[{
            "uuid": sos_id,
            "senderId": sender_id,
            "senderName": "Field Unit",
            "emergencyType": "INJURY",
            "severity": 10,
            "latitude": 12.97,
            "longitude": 77.59,
            "gpsFixAvailable": True,
            "message": "Safe now",
            "timestamp": ts + 10,
            "status": "CANCELLED",
            "hopCount": 1,
        }],
        headers=GW_HEADERS,
    )
    assert cancel_res.status_code == 200

    detail = client.get(f"/api/v1/incidents/{sos_id}", headers=OP_HEADERS).json()
    assert detail["status"] == "CANCELLED"
    assert "CANCELLED by sender" in detail["description"]


def test_sos_ws_stream_seq_replay_recovery():
    client = _client()
    ts = int(time.time())
    missed_uuid = f"sos-replay-{uuid.uuid4().hex[:8]}"

    # Sync while dispatcher WebSocket is disconnected
    res = client.post(
        "/api/v1/sync/sos",
        json=[{
            "uuid": missed_uuid,
            "senderId": "node-offline-ws",
            "senderName": "Reconnect Test",
            "emergencyType": "MEDICAL",
            "severity": 10,
            "latitude": None,
            "longitude": None,
            "gpsFixAvailable": False,
            "message": "Missed during WS drop",
            "timestamp": ts,
            "status": "PENDING",
            "hopCount": 0,
        }],
        headers=GW_HEADERS,
    )
    assert res.status_code == 200

    ticket = generate_ws_ticket()
    with client.websocket_connect(f"/ws/events?ticket={ticket}&since_seq=0") as ws:
        auth_msg = ws.receive_json()
        assert auth_msg["type"] == "authenticated"
        replayed = []
        while True:
            msg = ws.receive_json()
            if msg["type"] == "replay_complete":
                break
            replayed.append(msg)
        assert any(m.get("aggregate_id") == missed_uuid and m.get("stream_seq", 0) > 0 for m in replayed)
