"""A1 Security Tests: Per-device ECDSA gateway authentication, anti-replay, and tenant spoofing prevention."""

import json
import os
import sys
import time
import uuid

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi.testclient import TestClient

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from main import app, get_db  # noqa: E402
from app.core import config as core_config  # noqa: E402
from app.core.device_auth import clear_replay_cache, sign_device_request  # noqa: E402
from app.models.device import DeviceModel  # noqa: E402


def _make_ec_keypair():
    priv = ec.generate_private_key(ec.SECP256R1())
    pub_pem = priv.public_key().public_bytes(
        serialization.Encoding.PEM,
        serialization.PublicFormat.SubjectPublicKeyInfo,
    ).decode("utf-8")
    return priv, pub_pem


def _enroll_device(device_id: str, org_id: str, pub_pem: str):
    with get_db() as db:
        db.add(
            DeviceModel(
                id=str(uuid.uuid4()),
                device_id=device_id,
                public_key_pem=pub_pem,
                role="gateway",
                status="ACTIVE",
                organization_id=org_id,
                created_at=int(time.time()),
            )
        )
        db.commit()


def test_ecdsa_gateway_sync_succeeds_and_binds_db_tenant():
    clear_replay_cache()
    priv, pub_pem = _make_ec_keypair()
    dev_id = f"ecdsa-gw-{uuid.uuid4().hex[:8]}"
    _enroll_device(dev_id, "org-alpha", pub_pem)

    client = TestClient(app)
    path = "/api/v1/sync/sos"
    ts = str(int(time.time()))
    nonce = uuid.uuid4().hex
    body = json.dumps(
        [
            {
                "uuid": f"ecdsa-sos-{uuid.uuid4().hex[:8]}",
                "senderId": dev_id,
                "senderName": "ECDSA Node",
                "emergencyType": "MEDICAL",
                "severity": 5,
                "latitude": 12.9716,
                "longitude": 77.5946,
                "message": "Signed SOS payload",
                "timestamp": int(ts),
                "status": "ACTIVE",
                "hopCount": 0,
            }
        ]
    ).encode("utf-8")
    sig = sign_device_request(priv, "POST", path, ts, body, nonce=nonce)

    resp = client.post(
        path,
        content=body,
        headers={
            "Content-Type": "application/json",
            "X-Device-Id": dev_id,
            "X-Device-Timestamp": ts,
            "X-Device-Nonce": nonce,
            "X-Device-Signature": sig,
        },
    )
    assert resp.status_code == 200
    assert resp.json()["synced_count"] == 1


def test_spoofed_organization_header_rejected_for_ecdsa_and_enrolled_devices():
    clear_replay_cache()
    priv, pub_pem = _make_ec_keypair()
    dev_id = f"ecdsa-spoof-{uuid.uuid4().hex[:8]}"
    _enroll_device(dev_id, "org-alpha", pub_pem)

    client = TestClient(app)
    path = "/api/v1/sync/sos"
    ts = str(int(time.time()))
    nonce = uuid.uuid4().hex
    body = b"[]"
    sig = sign_device_request(priv, "POST", path, ts, body, nonce=nonce)

    spoof_resp = client.post(
        path,
        content=body,
        headers={
            "Content-Type": "application/json",
            "X-Device-Id": dev_id,
            "X-Device-Timestamp": ts,
            "X-Device-Nonce": nonce,
            "X-Device-Signature": sig,
            "X-Organization-Id": "org-bravo",
        },
    )
    assert spoof_resp.status_code == 403
    assert "spoofing" in spoof_resp.json()["detail"].lower()

    # Even legacy dev gateway key must fail if X-Device-Id belongs to org-alpha and caller claims org-bravo
    legacy_spoof = client.post(
        path,
        content=body,
        headers={
            "Content-Type": "application/json",
            "X-Gateway-Key": "meshlink_gw_dev_secret",
            "X-Device-Id": dev_id,
            "X-Organization-Id": "org-bravo",
        },
    )
    assert legacy_spoof.status_code == 403


def test_replayed_signature_and_expired_timestamp_and_wrong_device_rejected():
    clear_replay_cache()
    priv_a, pub_pem_a = _make_ec_keypair()
    _, pub_pem_b = _make_ec_keypair()
    dev_a = f"ecdsa-a-{uuid.uuid4().hex[:8]}"
    dev_b = f"ecdsa-b-{uuid.uuid4().hex[:8]}"
    _enroll_device(dev_a, "org-alpha", pub_pem_a)
    _enroll_device(dev_b, "org-alpha", pub_pem_b)

    client = TestClient(app)
    path = "/api/v1/sync/location"
    body = b"[]"

    # 1. Valid request succeeds once
    ts = str(int(time.time()))
    nonce = uuid.uuid4().hex
    sig = sign_device_request(priv_a, "POST", path, ts, body, nonce=nonce)
    headers = {
        "Content-Type": "application/json",
        "X-Device-Id": dev_a,
        "X-Device-Timestamp": ts,
        "X-Device-Nonce": nonce,
        "X-Device-Signature": sig,
    }
    first = client.post(path, content=body, headers=headers)
    assert first.status_code == 200

    # 2. Exact replay with same timestamp + nonce + signature must be rejected (401)
    replay = client.post(path, content=body, headers=headers)
    assert replay.status_code == 401
    assert "replayed" in replay.json()["detail"].lower()

    # 3. Expired timestamp (>300s drift) rejected (401)
    stale_ts = str(int(time.time()) - 360)
    stale_nonce = uuid.uuid4().hex
    stale_sig = sign_device_request(priv_a, "POST", path, stale_ts, body, nonce=stale_nonce)
    expired = client.post(
        path,
        content=body,
        headers={
            "Content-Type": "application/json",
            "X-Device-Id": dev_a,
            "X-Device-Timestamp": stale_ts,
            "X-Device-Nonce": stale_nonce,
            "X-Device-Signature": stale_sig,
        },
    )
    assert expired.status_code == 401
    assert "replay window" in expired.json()["detail"].lower()

    # 4. Wrong device ID (signed with A's key, sent as Device B) rejected (401)
    fresh_ts = str(int(time.time()))
    fresh_nonce = uuid.uuid4().hex
    sig_for_a = sign_device_request(priv_a, "POST", path, fresh_ts, body, nonce=fresh_nonce)
    wrong_dev = client.post(
        path,
        content=body,
        headers={
            "Content-Type": "application/json",
            "X-Device-Id": dev_b,
            "X-Device-Timestamp": fresh_ts,
            "X-Device-Nonce": fresh_nonce,
            "X-Device-Signature": sig_for_a,
        },
    )
    assert wrong_dev.status_code == 401
    assert "signature verification failed" in wrong_dev.json()["detail"].lower()


def test_legacy_static_gateway_key_disabled_in_production(monkeypatch):
    clear_replay_cache()
    priv, pub_pem = _make_ec_keypair()
    dev_id = f"ecdsa-prod-{uuid.uuid4().hex[:8]}"
    _enroll_device(dev_id, "org-alpha", pub_pem)

    monkeypatch.setattr(core_config, "IS_DEV", False)
    monkeypatch.setattr(core_config, "ENVIRONMENT", "production")

    client = TestClient(app)
    path = "/api/v1/sync/sos"

    # Legacy static key without ECDSA headers must be rejected in production
    legacy_resp = client.post(
        path,
        json=[],
        headers={"X-Gateway-Key": "meshlink_gw_dev_secret", "X-Organization-Id": "org-bravo"},
    )
    assert legacy_resp.status_code == 403

    # Enrolled ECDSA device works cleanly in production
    ts = str(int(time.time()))
    nonce = uuid.uuid4().hex
    sig = sign_device_request(priv, "POST", path, ts, b"[]", nonce=nonce)
    ecdsa_resp = client.post(
        path,
        content=b"[]",
        headers={
            "Content-Type": "application/json",
            "X-Device-Id": dev_id,
            "X-Device-Timestamp": ts,
            "X-Device-Nonce": nonce,
            "X-Device-Signature": sig,
        },
    )
    assert ecdsa_resp.status_code == 200
