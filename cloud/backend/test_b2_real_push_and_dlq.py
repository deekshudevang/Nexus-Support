"""Tests for B2: persistent DB push delivery, FCM HTTP v1 + WebPush VAPID via local fake endpoints, DLQ replay, and fail-closed startup."""

import base64
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import threading
import time
import uuid

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec, rsa
from fastapi.testclient import TestClient
import pytest

from app.core.config import validate_push_configuration
from app.core.database import SessionLocal
from app.models.push_delivery import (
    PushDeadLetterModel,
    PushDeliveryRecordModel,
    PushSubscriptionModel,
)
from app.services.push_notification_service import PushNotificationFallbackService
import main


def _generate_rsa_pem() -> str:
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    return key.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.PKCS8,
        encryption_algorithm=serialization.NoEncryption(),
    ).decode("utf-8")


def _generate_vapid_keys():
    priv = ec.generate_private_key(ec.SECP256R1())
    priv_pem = priv.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.PKCS8,
        encryption_algorithm=serialization.NoEncryption(),
    ).decode("utf-8")
    pub_bytes = priv.public_key().public_bytes(
        encoding=serialization.Encoding.X962,
        format=serialization.PublicFormat.UncompressedPoint,
    )
    pub_b64 = base64.urlsafe_b64encode(pub_bytes).rstrip(b"=").decode("ascii")
    return pub_b64, priv_pem


def test_push_startup_fails_closed_when_enabled_without_credentials(monkeypatch):
    monkeypatch.setenv("PUSH_DELIVERY_ENABLED", "true")
    monkeypatch.delenv("FCM_PROJECT_ID", raising=False)
    monkeypatch.delenv("FCM_SERVICE_ACCOUNT_JSON", raising=False)
    monkeypatch.delenv("FCM_SERVICE_ACCOUNT_FILE", raising=False)
    monkeypatch.delenv("WEBPUSH_VAPID_PUBLIC_KEY", raising=False)
    monkeypatch.delenv("WEBPUSH_VAPID_PRIVATE_KEY", raising=False)
    monkeypatch.delenv("WEBPUSH_VAPID_SUBJECT", raising=False)

    with pytest.raises(RuntimeError, match="PUSH_DELIVERY_ENABLED=true"):
        validate_push_configuration()


@pytest.mark.asyncio
async def test_real_fcm_v1_and_webpush_persistent_delivery_dlq_and_admin_replay(monkeypatch):
    fcm_calls = []
    webpush_calls = []
    state = {"fail_fcm": True}

    class FakePushHandler(BaseHTTPRequestHandler):
        def do_POST(self):
            length = int(self.headers.get("Content-Length", "0"))
            raw = self.rfile.read(length)
            if self.path == "/oauth/token":
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                self.wfile.write(json.dumps({"access_token": "fake-fcm-oauth-tok", "expires_in": 3600}).encode("utf-8"))
                return
            if self.path == "/fcm/send":
                fcm_calls.append({
                    "auth": self.headers.get("Authorization"),
                    "body": json.loads(raw.decode("utf-8")),
                })
                if state["fail_fcm"]:
                    self.send_response(503)
                    self.end_headers()
                    self.wfile.write(b"upstream fcm unavailable")
                else:
                    self.send_response(200)
                    self.send_header("Content-Type", "application/json")
                    self.end_headers()
                    self.wfile.write(json.dumps({"name": "projects/mesh-test/messages/1"}).encode("utf-8"))
                return
            if self.path == "/webpush/sub1":
                webpush_calls.append({
                    "auth": self.headers.get("Authorization"),
                    "ttl": self.headers.get("TTL"),
                    "body": json.loads(raw.decode("utf-8")),
                })
                self.send_response(201)
                self.end_headers()
                return
            self.send_response(404)
            self.end_headers()

        def log_message(self, format, *args):
            return

    server = HTTPServer(("127.0.0.1", 0), FakePushHandler)
    port = server.server_address[1]
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()

    sa_json = json.dumps({
        "client_email": "fcm-sender@mesh-test.iam.gserviceaccount.com",
        "private_key": _generate_rsa_pem(),
        "token_uri": f"http://127.0.0.1:{port}/oauth/token",
    })
    vapid_pub, vapid_priv = _generate_vapid_keys()

    monkeypatch.setenv("PUSH_DELIVERY_ENABLED", "true")
    monkeypatch.setenv("FCM_PROJECT_ID", "mesh-test")
    monkeypatch.setenv("FCM_SERVICE_ACCOUNT_JSON", sa_json)
    monkeypatch.setenv("FCM_TOKEN_URI", f"http://127.0.0.1:{port}/oauth/token")
    monkeypatch.setenv("FCM_ENDPOINT_URL", f"http://127.0.0.1:{port}/fcm/send")
    monkeypatch.setenv("WEBPUSH_VAPID_PUBLIC_KEY", vapid_pub)
    monkeypatch.setenv("WEBPUSH_VAPID_PRIVATE_KEY", vapid_priv)
    monkeypatch.setenv("WEBPUSH_VAPID_SUBJECT", "mailto:ops@meshlink.example")
    validate_push_configuration()

    op_headers = {"Authorization": "Bearer op_token_valid_1"}
    msg_id = f"sos_b2_{uuid.uuid4().hex[:10]}"

    try:
        with TestClient(main.app) as client:
            r_wp = client.post(
                "/api/v1/push/web-subscribe",
                headers=op_headers,
                json={
                    "channel": "webpush",
                    "token_or_endpoint": f"http://127.0.0.1:{port}/webpush/sub1",
                    "p256dh": "test-p256dh",
                    "auth_secret": "test-auth",
                },
            )
            assert r_wp.status_code == 200

            with SessionLocal() as db:
                db.add(
                    PushSubscriptionModel(
                        id=f"psub_{uuid.uuid4().hex[:12]}",
                        organization_id="org-default",
                        actor_id="android_responder_1",
                        channel="fcm",
                        token_or_endpoint="fcm-dev-tok-12345678",
                        active=True,
                        created_at=int(time.time()),
                        updated_at=int(time.time()),
                    )
                )
                db.commit()

            # Use a fresh service instance with tiny backoff for test speed
            svc = PushNotificationFallbackService(ttl_seconds=3600, backoff_base_sec=0.01)
            main.push_fallback_service = svc

            dispatch_res = await svc.dispatch_push_fallback(
                {
                    "uuid": msg_id,
                    "senderId": "peer-42",
                    "senderName": "Rescue Scout 42",
                    "emergencyType": "MEDICAL",
                    "severity": 9,
                    "message": "Fake FCM & real WebPush test",
                    "timestamp": int(time.time()),
                    "organization_id": "org-default",
                },
                max_retries=2,
            )

            # WebPush succeeded on attempt 1 with VAPID header; FCM failed twice into DB DLQ
            assert len(webpush_calls) == 1
            assert webpush_calls[0]["auth"].startswith("vapid t=")
            assert webpush_calls[0]["ttl"] == "300"
            assert len(fcm_calls) == 2
            assert fcm_calls[0]["auth"] == "Bearer fake-fcm-oauth-tok"
            assert fcm_calls[0]["body"]["message"]["token"] == "fcm-dev-tok-12345678"

            # Verify DB persistence via a brand-new PushNotificationFallbackService instance (restart simulation)
            restarted_svc = PushNotificationFallbackService(ttl_seconds=3600, backoff_base_sec=0.01)
            dlq_list_resp = client.get("/api/v1/admin/push/dlq", headers=op_headers)
            assert dlq_list_resp.status_code == 200
            dlq_items = [d for d in dlq_list_resp.json() if d["message_id"] == msg_id]
            assert len(dlq_items) == 1
            dlq_id = dlq_items[0]["id"]
            assert restarted_svc.is_delivered(msg_id) is False

            # Restore FCM endpoint and replay via Admin endpoint
            state["fail_fcm"] = False
            replay_resp = client.post(f"/api/v1/admin/push/dlq/{dlq_id}/replay", headers=op_headers)
            assert replay_resp.status_code == 200
            assert replay_resp.json()["status"] == "REPLAYED"
            assert len(fcm_calls) == 3

            # DLQ now cleared of un-replayed items for msg_id
            dlq_after = client.get("/api/v1/admin/push/dlq", headers=op_headers)
            assert not any(d["message_id"] == msg_id for d in dlq_after.json())
    finally:
        server.shutdown()
        with SessionLocal() as db:
            db.query(PushDeadLetterModel).filter(PushDeadLetterModel.message_id == msg_id).delete()
            db.query(PushDeliveryRecordModel).filter(PushDeliveryRecordModel.message_id == msg_id).delete()
            db.query(PushSubscriptionModel).filter(
                PushSubscriptionModel.token_or_endpoint.in_(
                    [f"http://127.0.0.1:{port}/webpush/sub1", "fcm-dev-tok-12345678"]
                )
            ).delete(synchronize_session=False)
            db.commit()
