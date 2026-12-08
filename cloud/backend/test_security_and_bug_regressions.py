import time
import uuid

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec, utils
from fastapi.testclient import TestClient

from main import app
from app.core import config as core_config
from app.core.database import SessionLocal
from app.core.device_auth import compute_canonical_message
from app.core.rbac import create_access_token
from app.core.security import hash_password
from app.models.device import DeviceModel
from app.models.node import NodeStatusModel
from app.models.push_delivery import PushSubscriptionModel
from app.models.user import UserModel
from app.services import map_region_service
import base64


def _gen_p256_keypair():
    priv = ec.generate_private_key(ec.SECP256R1())
    pub_pem = priv.public_key().public_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PublicFormat.SubjectPublicKeyInfo,
    ).decode("utf-8")
    return priv, pub_pem


def test_cross_tenant_device_key_takeover_blocked():
    _, pub_a = _gen_p256_keypair()
    _, pub_b = _gen_p256_keypair()
    dev_id = f"dev-takeover-{uuid.uuid4().hex[:8]}"
    org_a = f"org-a-{uuid.uuid4().hex[:6]}"
    org_b = f"org-b-{uuid.uuid4().hex[:6]}"

    with SessionLocal() as db:
        admin_a = UserModel(
            username=f"adma_{uuid.uuid4().hex[:6]}",
            password_hash=hash_password("StrongPass123!"),
            role="admin",
            status="active",
            organization_id=org_a,
            is_active=True,
            token_version=1,
            created_at=int(time.time()),
        )
        admin_b = UserModel(
            username=f"admb_{uuid.uuid4().hex[:6]}",
            password_hash=hash_password("StrongPass123!"),
            role="admin",
            status="active",
            organization_id=org_b,
            is_active=True,
            token_version=1,
            created_at=int(time.time()),
        )
        db.add_all([admin_a, admin_b])
        db.commit()
        db.refresh(admin_a)
        db.refresh(admin_b)
        tok_a = create_access_token(admin_a.id, admin_a.username, admin_a.role, token_version=admin_a.token_version, organization_id=org_a)
        tok_b = create_access_token(admin_b.id, admin_b.username, admin_b.role, token_version=admin_b.token_version, organization_id=org_b)

    with TestClient(app) as client:
        r1 = client.post(
            "/api/v1/devices/enroll",
            headers={"Authorization": f"Bearer {tok_a}"},
            json={"device_id": dev_id, "public_key_pem": pub_a, "role": "gateway"},
        )
        assert r1.status_code == 200

        r_takeover = client.post(
            "/api/v1/devices/enroll",
            headers={"Authorization": f"Bearer {tok_b}"},
            json={"device_id": dev_id, "public_key_pem": pub_b, "role": "gateway"},
        )
        assert r_takeover.status_code == 403


def test_ecdsa_malleability_replay_rejected():
    priv, pub_pem = _gen_p256_keypair()
    dev_id = f"dev-mal-{uuid.uuid4().hex[:8]}"
    with SessionLocal() as db:
        db.add(
            DeviceModel(
                id=f"id_{dev_id}",
                device_id=dev_id,
                public_key_pem=pub_pem,
                role="gateway",
                organization_id="org-default",
                status="ACTIVE",
                token_version=1,
                created_at=int(time.time()),
            )
        )
        db.commit()

    ts = str(int(time.time()))
    body = b"[]"
    canonical = compute_canonical_message("POST", "/api/sync/sos", ts, body, nonce=None)
    sig_der = priv.sign(canonical, ec.ECDSA(hashes.SHA256()))
    r_val, s_val = utils.decode_dss_signature(sig_der)
    p256_n = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551
    malleable_der = utils.encode_dss_signature(r_val, p256_n - s_val)

    with TestClient(app) as client:
        r1 = client.post(
            "/api/sync/sos",
            content=body,
            headers={
                "Content-Type": "application/json",
                "X-Device-Id": dev_id,
                "X-Device-Timestamp": ts,
                "X-Device-Signature": base64.b64encode(sig_der).decode("utf-8"),
            },
        )
        assert r1.status_code == 200

        r2 = client.post(
            "/api/sync/sos",
            content=body,
            headers={
                "Content-Type": "application/json",
                "X-Device-Id": dev_id,
                "X-Device-Timestamp": ts,
                "X-Device-Signature": base64.b64encode(malleable_der).decode("utf-8"),
            },
        )
        assert r2.status_code == 401


def test_admin_health_isolates_nodes_by_org():
    org_a = f"org-ha-{uuid.uuid4().hex[:6]}"
    org_b = f"org-hb-{uuid.uuid4().hex[:6]}"
    node_a = f"node-a-{uuid.uuid4().hex[:6]}"
    node_b = f"node-b-{uuid.uuid4().hex[:6]}"
    with SessionLocal() as db:
        u_b = UserModel(
            username=f"usrb_{uuid.uuid4().hex[:6]}",
            password_hash=hash_password("StrongPass123!"),
            role="viewer",
            status="active",
            organization_id=org_b,
            is_active=True,
            token_version=1,
            created_at=int(time.time()),
        )
        db.add(u_b)
        db.add(
            NodeStatusModel(
                deviceId=node_a,
                displayName="Secret Node A",
                role="RELAY",
                batteryLevel=90,
                needsHelp=False,
                timestamp=int(time.time()),
                organization_id=org_a,
            )
        )
        db.add(
            NodeStatusModel(
                deviceId=node_b,
                displayName="Node B",
                role="RELAY",
                batteryLevel=75,
                needsHelp=False,
                timestamp=int(time.time()),
                organization_id=org_b,
            )
        )
        db.commit()
        db.refresh(u_b)
        tok_b = create_access_token(u_b.id, u_b.username, u_b.role, token_version=u_b.token_version, organization_id=org_b)

    with TestClient(app) as client:
        resp = client.get("/api/v1/admin/health", headers={"Authorization": f"Bearer {tok_b}"})
        assert resp.status_code == 200
        ids = {d["device_id"] for d in resp.json()["devices"]}
        assert node_b in ids
        assert node_a not in ids


def test_map_south_edge_cell_and_webpush_cross_tenant_hijack_blocked():
    cell = map_region_service.snap_to_cell(-85.0, 0.0)
    lat_idx, lon_idx = map_region_service.parse_cell_id(cell)
    assert lat_idx == -1063
    assert lon_idx == 0

    org_a = f"org-wa-{uuid.uuid4().hex[:6]}"
    org_b = f"org-wb-{uuid.uuid4().hex[:6]}"
    ep = f"https://push.example.org/sub/{uuid.uuid4().hex[:8]}"
    with SessionLocal() as db:
        ua = UserModel(
            username=f"wa_{uuid.uuid4().hex[:6]}",
            password_hash=hash_password("StrongPass123!"),
            role="commander",
            status="active",
            organization_id=org_a,
            is_active=True,
            token_version=1,
            created_at=int(time.time()),
        )
        ub = UserModel(
            username=f"wb_{uuid.uuid4().hex[:6]}",
            password_hash=hash_password("StrongPass123!"),
            role="commander",
            status="active",
            organization_id=org_b,
            is_active=True,
            token_version=1,
            created_at=int(time.time()),
        )
        db.add_all([ua, ub])
        db.commit()
        db.refresh(ua)
        db.refresh(ub)
        tok_a = create_access_token(ua.id, ua.username, ua.role, token_version=ua.token_version, organization_id=org_a)
        tok_b = create_access_token(ub.id, ub.username, ub.role, token_version=ub.token_version, organization_id=org_b)

    with TestClient(app) as client:
        r1 = client.post(
            "/api/v1/push/web-subscribe",
            headers={"Authorization": f"Bearer {tok_a}"},
            json={"channel": "webpush", "token_or_endpoint": ep},
        )
        assert r1.status_code == 200
        r2 = client.post(
            "/api/v1/push/web-subscribe",
            headers={"Authorization": f"Bearer {tok_b}"},
            json={"channel": "webpush", "token_or_endpoint": ep},
        )
        assert r2.status_code == 403


def test_connected_nodes_and_sos_persist_into_admin_devices_and_nodes():
    gw_key = next(iter(core_config.GATEWAY_API_KEYS))
    op_tok = next(iter(core_config.OPERATOR_TOKENS))
    peer_id = f"peer-live-{uuid.uuid4().hex[:8]}"
    sos_sender = f"sos-sender-{uuid.uuid4().hex[:8]}"
    gw_dev = f"gw-live-{uuid.uuid4().hex[:8]}"
    sos_uuid = f"sos-live-{uuid.uuid4().hex[:10]}"
    now_sec = int(time.time())

    with TestClient(app) as client:
        node_resp = client.post(
            "/api/v1/sync/nodes",
            headers={"X-Gateway-Key": gw_key},
            json=[
                {
                    "deviceId": peer_id,
                    "displayName": "Live Phone Peer",
                    "role": "field_node",
                    "batteryLevel": 88,
                    "needsHelp": False,
                    "latitude": 12.9716,
                    "longitude": 77.5946,
                    "timestamp": now_sec,
                }
            ],
        )
        assert node_resp.status_code == 200
        assert node_resp.json()["synced_count"] == 1

        sos_resp = client.post(
            "/api/v1/sync/sos",
            headers={"X-Gateway-Key": gw_key, "X-Device-Id": gw_dev},
            json=[
                {
                    "uuid": sos_uuid,
                    "senderId": sos_sender,
                    "senderName": "Rescue Caller",
                    "emergencyType": "MEDICAL",
                    "severity": 9,
                    "latitude": 12.972,
                    "longitude": 77.595,
                    "message": "Need ambulance",
                    "timestamp": now_sec,
                    "status": "PENDING",
                    "hopCount": 1,
                }
            ],
        )
        assert sos_resp.status_code == 200
        assert sos_resp.json()["synced_count"] == 1

        dev_list = client.get("/api/v1/devices", headers={"Authorization": f"Bearer {op_tok}"})
        assert dev_list.status_code == 200
        dev_ids = {d["device_id"] for d in dev_list.json()}
        assert peer_id in dev_ids
        assert sos_sender in dev_ids
        assert gw_dev in dev_ids

        nodes_list = client.get("/api/nodes", headers={"Authorization": f"Bearer {op_tok}"})
        assert nodes_list.status_code == 200
        node_ids = {n["deviceId"] for n in nodes_list.json()}
        assert peer_id in node_ids
        assert sos_sender in node_ids

        sos_list = client.get("/api/sos", headers={"Authorization": f"Bearer {op_tok}"})
        assert sos_list.status_code == 200
        assert any(s["uuid"] == sos_uuid for s in sos_list.json())


def test_unenrolled_android_device_with_dev_gateway_key_can_request_maps_while_enrolled_bad_sig_rejected(
    tmp_path, monkeypatch
):
    gw_key = next(iter(core_config.GATEWAY_API_KEYS))
    unenrolled_id = f"unenrolled-{uuid.uuid4().hex[:8]}"
    auto_reg_id = f"autoreg-{uuid.uuid4().hex[:8]}"
    enrolled_id = f"enrolled-{uuid.uuid4().hex[:8]}"
    _, pub_pem = _gen_p256_keypair()
    _, auto_pub_pem = _gen_p256_keypair()
    ts = str(int(time.time()))

    monkeypatch.setattr(map_region_service, "MAPS_CACHE_DIR", tmp_path)
    monkeypatch.setattr(map_region_service, "MAPS_GENERATOR_URL", "http://127.0.0.1:18090")
    monkeypatch.setattr(
        map_region_service,
        "_execute_generator_job",
        lambda region_id, bbox, dest_path: (12, "deadbeef"),
    )

    with SessionLocal() as db:
        db.add(
            DeviceModel(
                id=f"id_{auto_reg_id}",
                device_id=auto_reg_id,
                public_key_pem="",
                role="field_node",
                organization_id="org-default",
                status="ACTIVE",
                token_version=1,
                created_at=int(time.time()),
            )
        )
        db.add(
            DeviceModel(
                id=f"id_{enrolled_id}",
                device_id=enrolled_id,
                public_key_pem=pub_pem,
                role="field_node",
                organization_id="org-default",
                status="ACTIVE",
                token_version=1,
                created_at=int(time.time()),
            )
        )
        db.commit()

    with TestClient(app) as client:
        # Unenrolled dev phone sending X-Device-Signature + valid X-Gateway-Key succeeds
        ok_resp = client.post(
            "/api/v1/maps/regions",
            headers={
                "X-Device-Id": unenrolled_id,
                "X-Device-Timestamp": ts,
                "X-Device-Nonce": uuid.uuid4().hex,
                "X-Device-Signature": base64.b64encode(b"local-ecdsa-sig").decode("utf-8"),
                "X-Gateway-Key": gw_key,
                "Authorization": f"Bearer {gw_key}",
            },
            json={"cell": "cell_162_969", "radius_km": 20},
        )
        assert ok_resp.status_code in (200, 202), ok_resp.text

        # Auto-registered dev phone (empty public_key_pem) sending X-Device-Signature + valid X-Gateway-Key succeeds
        autoreg_resp = client.post(
            "/api/v1/maps/regions",
            headers={
                "X-Device-Id": auto_reg_id,
                "X-Device-Timestamp": ts,
                "X-Device-Nonce": uuid.uuid4().hex,
                "X-Device-Signature": base64.b64encode(b"local-ecdsa-sig").decode("utf-8"),
                "X-Gateway-Key": gw_key,
            },
            json={"cell": "cell_162_969", "radius_km": 20},
        )
        assert autoreg_resp.status_code in (200, 202), autoreg_resp.text

        # Auto-registered device can bind its first ECDSA public key via /api/v1/devices/enroll
        enroll_resp = client.post(
            "/api/v1/devices/enroll",
            headers={"X-Gateway-Key": gw_key},
            json={"device_id": auto_reg_id, "public_key_pem": auto_pub_pem, "role": "field_node"},
        )
        assert enroll_resp.status_code in (200, 201), enroll_resp.text

        # Unenrolled phone WITHOUT X-Gateway-Key is still rejected with 401
        no_gw_resp = client.post(
            "/api/v1/maps/regions",
            headers={
                "X-Device-Id": unenrolled_id,
                "X-Device-Timestamp": ts,
                "X-Device-Nonce": uuid.uuid4().hex,
                "X-Device-Signature": base64.b64encode(b"local-ecdsa-sig").decode("utf-8"),
            },
            json={"cell": "cell_162_969", "radius_km": 20},
        )
        assert no_gw_resp.status_code == 401

        # Enrolled phone with a bound PEM key sending a bad signature must STILL fail 401 even with X-Gateway-Key
        bad_resp = client.post(
            "/api/v1/maps/regions",
            headers={
                "X-Device-Id": enrolled_id,
                "X-Device-Timestamp": ts,
                "X-Device-Nonce": uuid.uuid4().hex,
                "X-Device-Signature": base64.b64encode(b"forged-sig").decode("utf-8"),
                "X-Gateway-Key": gw_key,
                "Authorization": f"Bearer {gw_key}",
            },
            json={"cell": "cell_162_969", "radius_km": 20},
        )
        assert bad_resp.status_code == 401
