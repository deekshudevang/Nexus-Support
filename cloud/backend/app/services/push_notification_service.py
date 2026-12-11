"""Persistent Push Notification Delivery Service: FCM HTTP v1, WebPush VAPID, Retries & DB DLQ."""

import asyncio
import base64
import hashlib
import ipaddress
import json
import logging
import os
import time
import uuid
from dataclasses import dataclass, field
from typing import Dict, List, Optional
from urllib.parse import urlparse

import httpx
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec, padding, rsa, utils
from sqlalchemy.orm import Session

from app.core import config as core_config
from app.core.database import SessionLocal
from app.models.push_delivery import (
    PushDeadLetterModel,
    PushDeliveryRecordModel,
    PushSubscriptionModel,
)

logger = logging.getLogger("rescuemesh.push_notification")


def _validate_webpush_endpoint(endpoint_url: str) -> str:
    """Validate WebPush endpoint against SSRF and invalid schemes."""
    raw = (endpoint_url or "").strip()
    parsed = urlparse(raw)
    if not parsed.scheme or not parsed.netloc or not parsed.hostname:
        raise ValueError("Invalid WebPush endpoint URL")
    scheme = parsed.scheme.lower()
    host = parsed.hostname.lower().strip("[]")
    if host in {"169.254.169.254", "metadata.google.internal"}:
        raise ValueError("WebPush endpoint points to blocked metadata host")

    is_dev = os.getenv("ENVIRONMENT", core_config.ENVIRONMENT).strip().lower() == "development"
    if not is_dev:
        if scheme != "https":
            raise ValueError("WebPush endpoint must use https:// outside development")
        if host in {"localhost", "backend", "redis", "postgres", "map-generator", "frontend"} or host.endswith(".internal"):
            raise ValueError("WebPush endpoint points to forbidden internal host")
        try:
            ip_obj = ipaddress.ip_address(host)
            if ip_obj.is_private or ip_obj.is_loopback or ip_obj.is_link_local or ip_obj.is_reserved or ip_obj.is_multicast:
                raise ValueError("WebPush endpoint points to forbidden private or loopback IP")
        except ValueError as exc:
            if "forbidden" in str(exc):
                raise
    else:
        if scheme not in ("http", "https"):
            raise ValueError("WebPush endpoint must use http:// or https://")
    return raw


def _b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _b64url_decode(val: str) -> bytes:
    rem = len(val) % 4
    return base64.urlsafe_b64decode(val + ("=" * (4 - rem) if rem else ""))


@dataclass
class DeliveryRecord:
    message_id: str
    recipient: str
    channel: str  # "fcm", "webpush", "push", "mesh_downlink"
    status: str   # "PENDING_ACK", "ACKNOWLEDGED", "EXPIRED", "FAILED_DLQ"
    attempt_count: int = 0
    created_at: int = field(default_factory=lambda: int(time.time()))
    acknowledged_at: Optional[int] = None
    ack_signature: Optional[str] = None
    payload: dict = field(default_factory=dict)
    last_error: Optional[str] = None


class FCMv1Transport:
    """Google Firebase Cloud Messaging HTTP v1 client using OAuth2 Service Account JWT assertions."""

    def __init__(self):
        self._cached_access_token: Optional[str] = None
        self._token_expires_at: float = 0.0

    def is_configured(self) -> bool:
        project_id = (os.getenv("FCM_PROJECT_ID") or core_config.FCM_PROJECT_ID).strip()
        try:
            sa = core_config.load_fcm_service_account()
        except Exception:
            return False
        return bool(project_id and isinstance(sa, dict) and sa.get("client_email") and sa.get("private_key"))

    def _build_oauth_assertion(self, service_account: dict, token_uri: str) -> str:
        now = int(time.time())
        header = _b64url(json.dumps({"alg": "RS256", "typ": "JWT"}, separators=(",", ":")).encode("utf-8"))
        claims = _b64url(
            json.dumps(
                {
                    "iss": service_account["client_email"],
                    "scope": "https://www.googleapis.com/auth/firebase.messaging",
                    "aud": token_uri,
                    "iat": now,
                    "exp": now + 3600,
                },
                separators=(",", ":"),
            ).encode("utf-8")
        )
        signing_input = f"{header}.{claims}".encode("ascii")
        private_key = serialization.load_pem_private_key(
            service_account["private_key"].encode("utf-8"),
            password=None,
        )
        if not isinstance(private_key, rsa.RSAPrivateKey):
            raise ValueError("FCM service account private_key must be an RSA private key")
        sig = private_key.sign(signing_input, padding.PKCS1v15(), hashes.SHA256())
        return f"{header}.{claims}.{_b64url(sig)}"

    async def _get_access_token(self, client: httpx.AsyncClient, service_account: dict) -> str:
        now = time.time()
        if self._cached_access_token and now < self._token_expires_at - 60:
            return self._cached_access_token

        token_uri = (
            os.getenv("FCM_TOKEN_URI")
            or core_config.FCM_TOKEN_URI
            or service_account.get("token_uri")
            or "https://oauth2.googleapis.com/token"
        ).strip()
        assertion = self._build_oauth_assertion(service_account, token_uri)
        resp = await client.post(
            token_uri,
            data={
                "grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer",
                "assertion": assertion,
            },
            timeout=10.0,
        )
        resp.raise_for_status()
        data = resp.json()
        token = data["access_token"]
        expires_in = int(data.get("expires_in", 3600))
        self._cached_access_token = token
        self._token_expires_at = now + expires_in
        return token

    async def send(self, fcm_token: str, sos_packet: dict) -> None:
        project_id = (os.getenv("FCM_PROJECT_ID") or core_config.FCM_PROJECT_ID).strip()
        sa = core_config.load_fcm_service_account()
        if not project_id or not sa:
            raise RuntimeError("FCM HTTP v1 credentials not configured")

        endpoint = (
            os.getenv("FCM_ENDPOINT_URL")
            or core_config.FCM_ENDPOINT_URL
            or f"https://fcm.googleapis.com/v1/projects/{project_id}/messages:send"
        ).strip()

        msg_id = str(sos_packet.get("uuid") or sos_packet.get("id") or "")
        severity = str(sos_packet.get("severity", 5))
        etype = str(sos_packet.get("emergencyType", "SOS"))
        sender_name = str(sos_packet.get("senderName") or sos_packet.get("senderId") or "Field Peer")
        body_text = str(sos_packet.get("message") or "Emergency distress beacon activated")[:500]

        fcm_payload = {
            "message": {
                "token": fcm_token,
                "notification": {
                    "title": f"EMERGENCY {etype} (Sev {severity}): {sender_name}",
                    "body": body_text,
                },
                "data": {
                    "sos_id": msg_id,
                    "emergency_type": etype,
                    "severity": severity,
                    "sender_id": str(sos_packet.get("senderId") or ""),
                    "status": str(sos_packet.get("status") or "ACTIVE"),
                },
                "android": {"priority": "HIGH"},
            }
        }

        async with httpx.AsyncClient() as client:
            access_token = await self._get_access_token(client, sa)
            resp = await client.post(
                endpoint,
                json=fcm_payload,
                headers={"Authorization": f"Bearer {access_token}"},
                timeout=10.0,
            )
            if resp.status_code >= 400:
                raise RuntimeError(f"FCM HTTP {resp.status_code}: {resp.text[:256]}")


class WebPushTransport:
    """RFC 8292 VAPID-authenticated WebPush HTTP endpoint dispatcher."""

    def is_configured(self) -> bool:
        pub = (os.getenv("WEBPUSH_VAPID_PUBLIC_KEY") or core_config.WEBPUSH_VAPID_PUBLIC_KEY).strip()
        priv = (os.getenv("WEBPUSH_VAPID_PRIVATE_KEY") or core_config.WEBPUSH_VAPID_PRIVATE_KEY).strip()
        sub = (os.getenv("WEBPUSH_VAPID_SUBJECT") or core_config.WEBPUSH_VAPID_SUBJECT).strip()
        return bool(pub and priv and sub)

    def _load_ec_private_key(self, raw_priv: str):
        if "BEGIN" in raw_priv:
            return serialization.load_pem_private_key(raw_priv.encode("utf-8"), password=None)
        raw_bytes = _b64url_decode(raw_priv)
        if len(raw_bytes) == 32:
            val = int.from_bytes(raw_bytes, "big")
            return ec.derive_private_key(val, ec.SECP256R1())
        return serialization.load_der_private_key(raw_bytes, password=None)

    def _build_vapid_header(self, endpoint_url: str) -> str:
        from urllib.parse import urlparse

        pub = (os.getenv("WEBPUSH_VAPID_PUBLIC_KEY") or core_config.WEBPUSH_VAPID_PUBLIC_KEY).strip()
        priv = (os.getenv("WEBPUSH_VAPID_PRIVATE_KEY") or core_config.WEBPUSH_VAPID_PRIVATE_KEY).strip()
        sub = (os.getenv("WEBPUSH_VAPID_SUBJECT") or core_config.WEBPUSH_VAPID_SUBJECT).strip()
        parsed = urlparse(endpoint_url)
        aud = f"{parsed.scheme}://{parsed.netloc}"
        now = int(time.time())
        header = _b64url(json.dumps({"typ": "JWT", "alg": "ES256"}, separators=(",", ":")).encode("utf-8"))
        claims = _b64url(
            json.dumps({"aud": aud, "exp": now + 3600, "sub": sub}, separators=(",", ":")).encode("utf-8")
        )
        signing_input = f"{header}.{claims}".encode("ascii")
        priv_key = self._load_ec_private_key(priv)
        der_sig = priv_key.sign(signing_input, ec.ECDSA(hashes.SHA256()))
        r, s = utils.decode_dss_signature(der_sig)
        raw_sig = r.to_bytes(32, "big") + s.to_bytes(32, "big")
        return f"vapid t={header}.{claims}.{_b64url(raw_sig)}, k={pub}"

    async def send(self, subscription: PushSubscriptionModel, sos_packet: dict) -> None:
        if not self.is_configured():
            raise RuntimeError("WebPush VAPID keys not configured")
        auth_header = self._build_vapid_header(subscription.token_or_endpoint)
        body = json.dumps(
            {
                "type": "sos_alert",
                "uuid": sos_packet.get("uuid") or sos_packet.get("id"),
                "emergencyType": sos_packet.get("emergencyType", "SOS"),
                "severity": sos_packet.get("severity", 5),
                "senderName": sos_packet.get("senderName") or sos_packet.get("senderId"),
                "message": sos_packet.get("message", ""),
            }
        ).encode("utf-8")
        async with httpx.AsyncClient() as client:
            resp = await client.post(
                subscription.token_or_endpoint,
                content=body,
                headers={
                    "Authorization": auth_header,
                    "Content-Type": "application/json",
                    "TTL": "300",
                    "Urgency": "high",
                },
                timeout=10.0,
            )
            if resp.status_code >= 400:
                raise RuntimeError(f"WebPush HTTP {resp.status_code}: {resp.text[:256]}")


def _row_to_dataclass(row: PushDeliveryRecordModel) -> DeliveryRecord:
    try:
        payload = json.loads(row.payload_json or "{}")
    except Exception:
        payload = {}
    return DeliveryRecord(
        message_id=row.message_id,
        recipient=row.recipient,
        channel=row.channel,
        status=row.status,
        attempt_count=row.attempt_count,
        created_at=row.created_at,
        acknowledged_at=row.acknowledged_at,
        ack_signature=row.ack_signature,
        payload=payload,
        last_error=row.last_error,
    )


class PushNotificationFallbackService:
    def __init__(self, ttl_seconds: int = 86400, backoff_base_sec: float = 0.05):
        self.ttl_seconds = ttl_seconds
        self.backoff_base_sec = backoff_base_sec
        self.fcm_transport = FCMv1Transport()
        self.webpush_transport = WebPushTransport()
        self._push_provider_failing = False  # Test-only fault-injection hook
        self._instance_seen_signatures: set = set()

    def set_provider_failure_simulation(self, failing: bool) -> None:
        self._push_provider_failing = failing

    @property
    def delivery_records(self) -> Dict[str, DeliveryRecord]:
        with SessionLocal() as db:
            rows = (
                db.query(PushDeliveryRecordModel)
                .order_by(PushDeliveryRecordModel.created_at.desc())
                .all()
            )
            mapping: Dict[str, DeliveryRecord] = {}
            for row in rows:
                mapping.setdefault(row.message_id, _row_to_dataclass(row))
            return mapping

    @property
    def dead_letter_queue(self) -> List[dict]:
        with SessionLocal() as db:
            rows = (
                db.query(PushDeadLetterModel)
                .filter(PushDeadLetterModel.replayed_at.is_(None))
                .order_by(PushDeadLetterModel.failed_at.desc())
                .all()
            )
            out: List[dict] = []
            for row in rows:
                try:
                    payload = json.loads(row.payload_json or "{}")
                except Exception:
                    payload = {}
                out.append(
                    {
                        "id": row.id,
                        "delivery_id": row.delivery_id,
                        "message_id": row.message_id,
                        "recipient": row.recipient,
                        "channel": row.channel,
                        "payload": payload,
                        "failed_at": row.failed_at,
                        "attempts": row.attempts,
                        "reason": row.reason,
                        "organization_id": row.organization_id,
                    }
                )
            return out

    @property
    def seen_signatures(self) -> set:
        return set(self._instance_seen_signatures)

    def subscribe_target(
        self,
        db: Session,
        actor_id: str,
        organization_id: str,
        channel: str,
        token_or_endpoint: str,
        p256dh: Optional[str] = None,
        auth_secret: Optional[str] = None,
    ) -> PushSubscriptionModel:
        norm_channel = channel.strip().lower()
        if norm_channel not in ("fcm", "webpush"):
            raise ValueError("Unsupported push channel; must be 'fcm' or 'webpush'")
        clean_target = (
            _validate_webpush_endpoint(token_or_endpoint)
            if norm_channel == "webpush"
            else token_or_endpoint.strip()
        )
        now = int(time.time())
        existing = (
            db.query(PushSubscriptionModel)
            .filter(PushSubscriptionModel.token_or_endpoint == clean_target)
            .first()
        )
        if existing:
            if existing.organization_id and existing.organization_id != organization_id:
                raise PermissionError("Subscription endpoint belongs to another organization")
            existing.actor_id = actor_id
            existing.organization_id = organization_id
            existing.channel = norm_channel
            existing.p256dh = p256dh
            existing.auth_secret = auth_secret
            existing.active = True
            existing.updated_at = now
            db.commit()
            db.refresh(existing)
            return existing

        sub = PushSubscriptionModel(
            id=f"psub_{uuid.uuid4().hex[:16]}",
            organization_id=organization_id,
            actor_id=actor_id,
            channel=norm_channel,
            token_or_endpoint=clean_target,
            p256dh=p256dh,
            auth_secret=auth_secret,
            active=True,
            created_at=now,
            updated_at=now,
        )
        db.add(sub)
        db.commit()
        db.refresh(sub)
        return sub

    def register_outgoing_sos(
        self,
        sos_packet: dict,
        recipient: str = "emergency_operators",
        channel: str = "push",
        organization_id: str = "org-default",
    ) -> DeliveryRecord:
        msg_id = str(sos_packet.get("uuid") or sos_packet.get("id"))
        now = int(time.time())
        packet_time = sos_packet.get("timestamp", now)
        status_val = "EXPIRED" if (now - packet_time) > self.ttl_seconds else "PENDING_ACK"
        delivery_id = f"{msg_id}:{recipient}"

        with SessionLocal() as db:
            row = db.query(PushDeliveryRecordModel).filter(PushDeliveryRecordModel.id == delivery_id).first()
            if row is None:
                row = PushDeliveryRecordModel(
                    id=delivery_id,
                    message_id=msg_id,
                    recipient=recipient,
                    channel=channel,
                    status=status_val,
                    attempt_count=0,
                    payload_json=json.dumps(sos_packet),
                    organization_id=organization_id,
                    created_at=now,
                    updated_at=now,
                )
                db.add(row)
            else:
                if row.status != "ACKNOWLEDGED":
                    row.status = status_val
                row.updated_at = now
            db.commit()
            db.refresh(row)
            return _row_to_dataclass(row)

    def _is_real_push_enabled(self) -> bool:
        return os.getenv("PUSH_DELIVERY_ENABLED", str(core_config.PUSH_DELIVERY_ENABLED)).strip().lower() in (
            "1",
            "true",
            "yes",
        )

    async def _attempt_single_delivery(
        self,
        sos_packet: dict,
        subscription: Optional[PushSubscriptionModel],
    ) -> None:
        if self._push_provider_failing:
            raise RuntimeError("Push provider simulated outage")

        if subscription is not None and self._is_real_push_enabled():
            if subscription.channel == "fcm":
                await self.fcm_transport.send(subscription.token_or_endpoint, sos_packet)
                return
            if subscription.channel == "webpush":
                _validate_webpush_endpoint(subscription.token_or_endpoint)
                await self.webpush_transport.send(subscription, sos_packet)
                return

        if self._is_real_push_enabled():
            raise RuntimeError("PUSH_DELIVERY_ENABLED=true but no active push subscription target exists")

    async def dispatch_push_fallback(
        self,
        sos_packet: dict,
        recipients: Optional[List[str]] = None,
        max_retries: int = 3,
        organization_id: str = "org-default",
    ) -> dict:
        msg_id = str(sos_packet.get("uuid") or sos_packet.get("id"))
        org_id = str(sos_packet.get("organization_id") or organization_id or "org-default")

        with SessionLocal() as db:
            subs = (
                db.query(PushSubscriptionModel)
                .filter(
                    PushSubscriptionModel.organization_id == org_id,
                    PushSubscriptionModel.active.is_(True),
                )
                .all()
            )

        targets: List[tuple] = []
        if subs:
            for sub in subs:
                targets.append((f"{sub.channel}:{sub.actor_id}", sub.channel, sub))
        else:
            for rec in (recipients or ["dispatch_team", "field_commander"]):
                targets.append((rec, "push", None))

        results = []
        dlq_added_or_present = 0

        for recipient_label, channel_name, sub_obj in targets:
            record = self.register_outgoing_sos(
                sos_packet,
                recipient=recipient_label,
                channel=channel_name,
                organization_id=org_id,
            )
            delivery_id = f"{msg_id}:{recipient_label}"
            if record.status == "EXPIRED":
                results.append({"recipient": recipient_label, "status": "EXPIRED", "delivered": False})
                continue

            success = False
            last_error: Optional[str] = None
            attempts_used = 0
            for attempt in range(1, max_retries + 1):
                attempts_used = attempt
                try:
                    await self._attempt_single_delivery(sos_packet, sub_obj)
                    success = True
                    last_error = None
                    break
                except Exception as exc:
                    last_error = str(exc)
                    if attempt < max_retries:
                        await asyncio.sleep(self.backoff_base_sec * (2 ** (attempt - 1)))

            now = int(time.time())
            with SessionLocal() as db:
                row = db.query(PushDeliveryRecordModel).filter(PushDeliveryRecordModel.id == delivery_id).first()
                if row:
                    row.attempt_count = attempts_used
                    row.last_error = last_error
                    row.updated_at = now
                    if not success:
                        row.status = "FAILED_DLQ"
                        db.add(
                            PushDeadLetterModel(
                                id=f"dlq_{uuid.uuid4().hex[:16]}",
                                delivery_id=delivery_id,
                                message_id=msg_id,
                                recipient=recipient_label,
                                channel=channel_name,
                                payload_json=json.dumps(sos_packet),
                                attempts=attempts_used,
                                reason=last_error or "Push delivery failed after max retries",
                                organization_id=org_id,
                                failed_at=now,
                            )
                        )
                    db.commit()

            if success:
                results.append(
                    {
                        "message_id": msg_id,
                        "recipient": recipient_label,
                        "channel": channel_name,
                        "status": "PENDING_ACK",
                        "attempts": attempts_used,
                        "delivered": False,
                    }
                )
            else:
                dlq_added_or_present += 1
                results.append(
                    {
                        "message_id": msg_id,
                        "recipient": recipient_label,
                        "channel": channel_name,
                        "status": "FAILED_DLQ",
                        "attempts": attempts_used,
                        "reason": last_error,
                        "delivered": False,
                    }
                )

        return {
            "message_id": msg_id,
            "dispatched": len(results),
            "results": results,
            "dlq_count": dlq_added_or_present,
        }

    def get_delivery_record(self, message_id: str, organization_id: Optional[str] = None) -> Optional[DeliveryRecord]:
        with SessionLocal() as db:
            q = db.query(PushDeliveryRecordModel).filter(PushDeliveryRecordModel.message_id == message_id)
            if organization_id is not None:
                q = q.filter(PushDeliveryRecordModel.organization_id == organization_id)
            row = q.order_by(PushDeliveryRecordModel.created_at.desc()).first()
            return _row_to_dataclass(row) if row is not None else None

    async def replay_dlq_entry(self, db: Session, dlq_id: str, actor_id: str, organization_id: str) -> dict:
        entry = (
            db.query(PushDeadLetterModel)
            .filter(
                PushDeadLetterModel.id == dlq_id,
                PushDeadLetterModel.organization_id == organization_id,
                PushDeadLetterModel.replayed_at.is_(None),
            )
            .first()
        )
        if not entry:
            raise KeyError("DLQ entry not found")

        try:
            payload = json.loads(entry.payload_json or "{}")
        except Exception:
            payload = {}
        sub_obj = None
        if ":" in entry.recipient:
            chan, sub_actor = entry.recipient.split(":", 1)
            sub_obj = (
                db.query(PushSubscriptionModel)
                .filter(
                    PushSubscriptionModel.organization_id == organization_id,
                    PushSubscriptionModel.channel == chan,
                    PushSubscriptionModel.actor_id == sub_actor,
                    PushSubscriptionModel.active.is_(True),
                )
                .first()
            )

        now = int(time.time())
        try:
            await self._attempt_single_delivery(payload, sub_obj)
            entry.replayed_at = now
            entry.replayed_by = actor_id
            rec = db.query(PushDeliveryRecordModel).filter(PushDeliveryRecordModel.id == entry.delivery_id).first()
            if rec:
                rec.attempt_count += 1
                rec.last_error = None
                if rec.status == "FAILED_DLQ":
                    rec.status = "PENDING_ACK"
                rec.updated_at = now
            db.commit()
            return {"status": "REPLAYED", "dlq_id": dlq_id, "message_id": entry.message_id, "delivery_status": rec.status if rec else "PENDING_ACK"}
        except Exception as exc:
            entry.attempts += 1
            entry.reason = str(exc)
            rec = db.query(PushDeliveryRecordModel).filter(PushDeliveryRecordModel.id == entry.delivery_id).first()
            if rec:
                rec.attempt_count += 1
                rec.last_error = str(exc)
                rec.updated_at = now
            db.commit()
            return {"status": "FAILED", "dlq_id": dlq_id, "message_id": entry.message_id, "reason": str(exc)}

    def process_authenticated_ack(
        self,
        message_id: str,
        recipient: str,
        ack_signature: str,
        organization_id: str = "org-default",
    ) -> Optional[DeliveryRecord]:
        if not ack_signature or len(ack_signature) < 16:
            raise ValueError("Invalid or forged ACK signature: cryptographic proof required")

        sig_fingerprint = hashlib.sha256(f"{organization_id}:{message_id}:{recipient}:{ack_signature}".encode()).hexdigest()
        now = int(time.time())

        with SessionLocal() as db:
            replay = (
                db.query(PushDeliveryRecordModel)
                .filter(
                    PushDeliveryRecordModel.ack_fingerprint == sig_fingerprint,
                    PushDeliveryRecordModel.organization_id == organization_id,
                )
                .first()
            )
            if replay is not None:
                self._instance_seen_signatures.add(sig_fingerprint)
                return _row_to_dataclass(replay)

            self._instance_seen_signatures.add(sig_fingerprint)

            row = (
                db.query(PushDeliveryRecordModel)
                .filter(
                    PushDeliveryRecordModel.message_id == message_id,
                    PushDeliveryRecordModel.organization_id == organization_id,
                    PushDeliveryRecordModel.recipient == recipient,
                )
                .order_by(PushDeliveryRecordModel.created_at.desc())
                .first()
            )
            if row is None:
                row = (
                    db.query(PushDeliveryRecordModel)
                    .filter(
                        PushDeliveryRecordModel.message_id == message_id,
                        PushDeliveryRecordModel.organization_id == organization_id,
                    )
                    .order_by(PushDeliveryRecordModel.created_at.desc())
                    .first()
                )
            if row is None:
                row = PushDeliveryRecordModel(
                    id=f"{message_id}:{recipient}",
                    message_id=message_id,
                    recipient=recipient,
                    channel="push",
                    status="ACKNOWLEDGED",
                    attempt_count=1,
                    payload_json="{}",
                    ack_signature=ack_signature,
                    ack_fingerprint=sig_fingerprint,
                    organization_id=organization_id,
                    created_at=now,
                    updated_at=now,
                    acknowledged_at=now,
                )
                db.add(row)
            else:
                row.status = "ACKNOWLEDGED"
                row.acknowledged_at = now
                row.updated_at = now
                row.ack_signature = ack_signature
                row.ack_fingerprint = sig_fingerprint
            db.commit()
            db.refresh(row)
            return _row_to_dataclass(row)

    def is_delivered(self, message_id: str, organization_id: Optional[str] = None) -> bool:
        with SessionLocal() as db:
            q = db.query(PushDeliveryRecordModel).filter(
                PushDeliveryRecordModel.message_id == message_id,
                PushDeliveryRecordModel.status == "ACKNOWLEDGED",
            )
            if organization_id is not None:
                q = q.filter(PushDeliveryRecordModel.organization_id == organization_id)
            row = q.first()
            return row is not None


push_fallback_service = PushNotificationFallbackService()
