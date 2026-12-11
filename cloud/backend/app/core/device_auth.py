"""Device Keystore & ECDSA Request Signature Authentication (P-256 / SHA-256)."""

import base64
import hashlib
import threading
import time
from typing import Dict, Optional

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec, utils
from fastapi import HTTPException, status
from sqlalchemy.orm import Session

from app.models.device import DeviceModel

_replay_lock = threading.Lock()
_replay_cache: Dict[str, int] = {}


def clear_replay_cache() -> None:
    """Clear in-process signature replay cache (used by isolated test fixtures)."""
    with _replay_lock:
        _replay_cache.clear()


def _check_and_record_replay(replay_key: str, now_ts: int, ttl_sec: int) -> None:
    """Reject replayed signed device requests inside the timestamp drift window."""
    from app.core.redis_state import check_and_record_device_replay_redis

    redis_ok = check_and_record_device_replay_redis(replay_key, ttl_sec)
    if redis_ok is False:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Replayed device request signature rejected",
        )
    if redis_ok is True:
        return

    exp_ts = now_ts + ttl_sec
    with _replay_lock:
        if len(_replay_cache) > 4096:
            expired = [k for k, exp in _replay_cache.items() if exp < now_ts]
            for k in expired:
                _replay_cache.pop(k, None)
        existing_exp = _replay_cache.get(replay_key)
        if existing_exp is not None and existing_exp >= now_ts:
            raise HTTPException(
                status_code=status.HTTP_401_UNAUTHORIZED,
                detail="Replayed device request signature rejected",
            )
        _replay_cache[replay_key] = exp_ts


def compute_canonical_message(
    method: str,
    path: str,
    timestamp_str: str,
    body_bytes: bytes,
    nonce: Optional[str] = None,
) -> bytes:
    """Build deterministic canonical message for ECDSA signature verification."""
    body_hash = hashlib.sha256(body_bytes).hexdigest()
    if nonce:
        canonical_str = f"{method.upper()}:{path}:{timestamp_str}:{nonce.strip()}:{body_hash}"
    else:
        canonical_str = f"{method.upper()}:{path}:{timestamp_str}:{body_hash}"
    return canonical_str.encode("utf-8")


def decode_signature_bytes(signature_str: str) -> bytes:
    """Decode signature from base64 or hex format, supporting DER or raw 64-byte r||s."""
    sig_str = signature_str.strip()
    try:
        # Try hex first if only hex characters
        if all(c in "0123456789abcdefABCDEF" for c in sig_str) and len(sig_str) % 2 == 0:
            raw = bytes.fromhex(sig_str)
        else:
            # Base64 with padding adjustment
            rem = len(sig_str) % 4
            padded = sig_str + ("=" * (4 - rem) if rem else "")
            raw = base64.b64decode(padded)
    except Exception as e:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail=f"Malformed device signature encoding: {str(e)}",
        ) from e

    # If raw 64-byte P-256 signature (32 bytes r + 32 bytes s), convert to ASN.1 DER
    if len(raw) == 64:
        r = int.from_bytes(raw[:32], byteorder="big")
        s = int.from_bytes(raw[32:], byteorder="big")
        return utils.encode_dss_signature(r, s)

    return raw


def verify_device_signature(
    device_id: str,
    timestamp_str: str,
    signature_b64: str,
    method: str,
    path: str,
    body_bytes: bytes,
    db: Session,
    max_drift_sec: int = 300,
    nonce: Optional[str] = None,
    claimed_organization_id: Optional[str] = None,
) -> DeviceModel:
    """
    Validate device request signature, anti-replay window/nonce, and tenant binding.
    """
    try:
        ts = int(timestamp_str)
    except (ValueError, TypeError) as exc:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Invalid X-Device-Timestamp header format",
        ) from exc

    now = int(time.time())
    if abs(now - ts) > max_drift_sec:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail=f"Device timestamp out of sync (drift={abs(now - ts)}s > {max_drift_sec}s replay window)",
        )

    device = db.query(DeviceModel).filter(DeviceModel.device_id == device_id).first()
    if not device:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail=f"Device '{device_id}' is not enrolled in system keystore",
        )

    if device.status.upper() != "ACTIVE":
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail=f"Device '{device_id}' is revoked or suspended (status={device.status})",
        )

    device_org = getattr(device, "organization_id", "org-default") or "org-default"
    if claimed_organization_id and claimed_organization_id.strip() != device_org:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Cross-tenant X-Organization-Id header spoofing rejected",
        )

    canonical_msg = compute_canonical_message(method, path, timestamp_str, body_bytes, nonce=nonce)
    sig_der = decode_signature_bytes(signature_b64)

    try:
        public_key = serialization.load_pem_public_key(device.public_key_pem.encode("utf-8"))
        if not isinstance(public_key, ec.EllipticCurvePublicKey):
            raise ValueError("Key is not an Elliptic Curve public key")

        public_key.verify(sig_der, canonical_msg, ec.ECDSA(hashes.SHA256()))
    except (InvalidSignature, ValueError) as exc:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Cryptographic device signature verification failed",
        ) from exc

    # Anti-replay check: normalize signature against ECDSA (r, n-s) malleability when nonce is omitted
    clean_nonce = (nonce or "").strip()
    if clean_nonce:
        replay_material = f"{device_id}:{timestamp_str}:{clean_nonce}"
    else:
        try:
            r_val, s_val = utils.decode_dss_signature(sig_der)
            p256_order = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551
            canon_s = min(s_val, p256_order - s_val)
            canon_hex = utils.encode_dss_signature(r_val, canon_s).hex()
        except Exception:
            canon_hex = sig_der.hex()
        replay_material = f"{device_id}:{timestamp_str}::{canon_hex}"
    replay_key = hashlib.sha256(replay_material.encode("utf-8")).hexdigest()
    _check_and_record_replay(replay_key, now, max_drift_sec)

    # Update last seen timestamp
    device.last_seen_at = now
    try:
        db.commit()
    except Exception:
        db.rollback()

    return device


def sign_device_request(
    private_key: ec.EllipticCurvePrivateKey,
    method: str,
    path: str,
    timestamp_str: str,
    body_bytes: bytes,
    nonce: Optional[str] = None,
) -> str:
    """Helper for testing or clients to generate base64 DER signature."""
    canonical_msg = compute_canonical_message(method, path, timestamp_str, body_bytes, nonce=nonce)
    sig_der = private_key.sign(canonical_msg, ec.ECDSA(hashes.SHA256()))
    return base64.b64encode(sig_der).decode("utf-8")
