"""Device Keystore & Node Management API endpoints."""

import time
from typing import List, Optional

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi import APIRouter, Depends, Header, HTTPException, status
from pydantic import BaseModel, Field
from sqlalchemy.orm import Session

from app.core import config as core_config
from app.core.database import get_db_session
from app.core.rbac import (
    AuthenticatedActor,
    Permission,
    get_current_actor,
    require_permission,
    resolve_jwt_actor,
)
from app.core.config import OPERATOR_TOKENS, REVOKED_CREDENTIALS
from app.models.device import DeviceModel
from app.services.audit_service import record_audit_log
import secrets

router = APIRouter(prefix="/devices", tags=["Devices"])


class DeviceEnrollRequest(BaseModel):
    device_id: str = Field(..., min_length=4, max_length=128)
    public_key_pem: str
    role: str = Field("field_node", max_length=32)
    enrollment_token_id: Optional[str] = None


class DeviceResponse(BaseModel):
    id: str
    device_id: str
    role: str
    status: str
    organization_id: str = "org-default"
    last_seen_at: Optional[int] = None
    created_at: int


class DeviceStatusUpdateRequest(BaseModel):
    status: str = Field(..., min_length=3, max_length=32)


class DeviceHeartbeatRequest(BaseModel):
    battery_level: Optional[int] = None
    rssi: Optional[int] = None
    active_mesh_peers: Optional[int] = None


def _authorize_device_key_rotation(
    authorization: Optional[str],
    x_operator_token: Optional[str],
    db: Session,
) -> str:
    """Require operator/admin authorization before rotating or reactivating an already-enrolled device."""
    cred = None
    if x_operator_token:
        cred = x_operator_token.strip()
    elif authorization:
        parts = authorization.split()
        cred = parts[1].strip() if len(parts) == 2 and parts[0].lower() == "bearer" else authorization.strip()

    if not cred:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Authorization required to update an already-enrolled device key",
        )
    if cred in REVOKED_CREDENTIALS:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Credential has been revoked")

    if cred.count(".") == 2:
        actor = resolve_jwt_actor(cred, db)
        if Permission.RESPONDER_MANAGE not in actor.permissions and Permission.DEVICE_ENROLL not in actor.permissions:
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail="Insufficient permissions to rotate enrolled device key",
            )
        return actor.organization_id

    if any(secrets.compare_digest(cred, op) for op in OPERATOR_TOKENS):
        return getattr(core_config, "OPERATOR_TOKEN_ORG", "org-default") or "org-default"

    raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Not authorized to update enrolled device key")


@router.post("/enroll", response_model=DeviceResponse)
def enroll_device(
    req: DeviceEnrollRequest,
    authorization: Optional[str] = Header(None),
    x_operator_token: Optional[str] = Header(None),
    x_organization_id: Optional[str] = Header(None),
    db: Session = Depends(get_db_session),
):
    """
    Enroll a field node or mesh gateway device by registering its P-256 public key.
    First-time enrollment registers a new device; rotating an existing device's key requires authorization.
    """
    try:
        pubkey = serialization.load_pem_public_key(req.public_key_pem.encode("utf-8"))
        if not isinstance(pubkey, ec.EllipticCurvePublicKey):
            raise HTTPException(
                status_code=status.HTTP_400_BAD_REQUEST,
                detail="Public key must be an Elliptic Curve (P-256) public key",
            )
    except HTTPException:
        raise
    except Exception as e:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail=f"Invalid PEM public key format: {str(e)}",
        )

    now = int(time.time())
    from app.core import config as core_config

    requested_org = (x_organization_id or "").strip() or None
    has_auth = bool(authorization or x_operator_token)
    if has_auth:
        authed_org = _authorize_device_key_rotation(authorization, x_operator_token, db)
        if authed_org and requested_org and requested_org != authed_org:
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail="Cross-tenant device enrollment rejected",
            )
        org_id = authed_org or requested_org or "org-default"
    else:
        if not core_config.IS_DEV:
            raise HTTPException(
                status_code=status.HTTP_401_UNAUTHORIZED,
                detail="Operator/admin authorization required for device enrollment outside development",
            )
        if requested_org and requested_org != "org-default":
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail="Unauthenticated callers cannot enroll devices into a non-default organization",
            )
        org_id = "org-default"

    device = db.query(DeviceModel).filter(DeviceModel.device_id == req.device_id).first()

    if device:
        device_org = getattr(device, "organization_id", "org-default") or "org-default"
        if device_org != org_id:
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail="Cross-tenant device update rejected",
            )
        has_bound_key = bool((device.public_key_pem or "").strip())
        if (
            (has_bound_key and device.public_key_pem != req.public_key_pem)
            or device.status.upper() != "ACTIVE"
            or (has_bound_key and device.role != req.role)
        ):
            _authorize_device_key_rotation(authorization, x_operator_token, db)
            device.token_version += 1
        # Update public key & reactivate under authorized operator/admin call (or idempotent active re-sync)
        device.public_key_pem = req.public_key_pem
        device.role = req.role
        device.status = "ACTIVE"
        device.last_seen_at = now
        record_audit_log(
            db=db,
            event_type="DEVICE_KEY_UPDATED",
            actor_id=req.device_id,
            organization_id=device.organization_id,
            target_type="device",
            target_id=req.device_id,
            details={"role": req.role, "status": "ACTIVE"},
        )
    else:
        device = DeviceModel(
            id=f"dev_{req.device_id}",
            device_id=req.device_id,
            public_key_pem=req.public_key_pem,
            enrollment_token_id=req.enrollment_token_id,
            role=req.role,
            organization_id=org_id,
            status="ACTIVE",
            last_seen_at=now,
            token_version=1,
            created_at=now,
        )
        db.add(device)
        record_audit_log(
            db=db,
            event_type="DEVICE_ENROLLED",
            actor_id=req.device_id,
            organization_id=org_id,
            target_type="device",
            target_id=req.device_id,
            details={"role": req.role},
        )

    db.commit()
    db.refresh(device)
    return DeviceResponse(
        id=device.id,
        device_id=device.device_id,
        role=device.role,
        status=device.status,
        organization_id=device.organization_id,
        last_seen_at=device.last_seen_at,
        created_at=device.created_at,
    )


@router.get("", response_model=List[DeviceResponse])
def list_devices(
    actor: AuthenticatedActor = Depends(require_permission(Permission.TEAM_READ)),
    db: Session = Depends(get_db_session),
):
    """List registered devices scoped to the authenticated actor's organization."""
    devices = (
        db.query(DeviceModel)
        .filter(DeviceModel.organization_id == actor.organization_id)
        .order_by(DeviceModel.created_at.desc())
        .all()
    )
    return [
        DeviceResponse(
            id=d.id,
            device_id=d.device_id,
            role=d.role,
            status=d.status,
            organization_id=d.organization_id,
            last_seen_at=d.last_seen_at,
            created_at=d.created_at,
        )
        for d in devices
    ]


@router.get("/{device_id}", response_model=DeviceResponse)
def get_device(
    device_id: str,
    actor: AuthenticatedActor = Depends(require_permission(Permission.TEAM_READ)),
    db: Session = Depends(get_db_session),
):
    """Retrieve details for a single enrolled device within actor's organization."""
    device = (
        db.query(DeviceModel)
        .filter(DeviceModel.device_id == device_id, DeviceModel.organization_id == actor.organization_id)
        .first()
    )
    if not device:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Device not found")
    return DeviceResponse(
        id=device.id,
        device_id=device.device_id,
        role=device.role,
        status=device.status,
        organization_id=device.organization_id,
        last_seen_at=device.last_seen_at,
        created_at=device.created_at,
    )


@router.patch("/{device_id}/status", response_model=DeviceResponse)
def update_device_status(
    device_id: str,
    req: DeviceStatusUpdateRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.RESPONDER_MANAGE)),
    db: Session = Depends(get_db_session),
):
    """Activate or revoke an enrolled device within actor's organization."""
    target_status = req.status.upper().strip()
    if target_status not in ("ACTIVE", "REVOKED", "SUSPENDED"):
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Status must be ACTIVE, SUSPENDED, or REVOKED")
    device = (
        db.query(DeviceModel)
        .filter(DeviceModel.device_id == device_id, DeviceModel.organization_id == actor.organization_id)
        .first()
    )
    if not device:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Device not found")
    prev_status = device.status
    device.status = target_status
    device.token_version += 1
    record_audit_log(
        db=db,
        event_type="DEVICE_STATUS_CHANGED",
        actor_id=actor.actor_id,
        organization_id=actor.organization_id,
        target_type="device",
        target_id=device_id,
        details={"from_status": prev_status, "to_status": target_status},
    )
    db.commit()
    db.refresh(device)
    return DeviceResponse(
        id=device.id,
        device_id=device.device_id,
        role=device.role,
        status=device.status,
        organization_id=device.organization_id,
        last_seen_at=device.last_seen_at,
        created_at=device.created_at,
    )


@router.delete("/{device_id}")
def revoke_device(
    device_id: str,
    actor: AuthenticatedActor = Depends(require_permission(Permission.RESPONDER_MANAGE)),
    db: Session = Depends(get_db_session),
):
    """Revoke a device within actor's organization, blocking all further signed requests."""
    device = (
        db.query(DeviceModel)
        .filter(DeviceModel.device_id == device_id, DeviceModel.organization_id == actor.organization_id)
        .first()
    )
    if not device:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Device not found")
    device.status = "REVOKED"
    device.token_version += 1
    record_audit_log(
        db=db,
        event_type="DEVICE_REVOKED",
        actor_id=actor.actor_id,
        organization_id=actor.organization_id,
        target_type="device",
        target_id=device_id,
        details={"status": "REVOKED"},
    )
    db.commit()
    return {"status": "SUCCESS", "message": f"Device '{device_id}' has been revoked"}


@router.post("/{device_id}/heartbeat")
def device_heartbeat(
    device_id: str,
    req: DeviceHeartbeatRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.DEVICE_TELEMETRY)),
    db: Session = Depends(get_db_session),
):
    """Heartbeat and RF telemetry submission from an authenticated field device."""
    # IDOR Check: If the actor is a device, it can only send telemetry for its own device_id!
    if actor.device_id and actor.device_id != device_id:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail=f"Device IDOR violation: cannot submit telemetry for device '{device_id}'",
        )

    device = (
        db.query(DeviceModel)
        .filter(DeviceModel.device_id == device_id, DeviceModel.organization_id == actor.organization_id)
        .first()
    )
    if not device:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Device not found")

    device.last_seen_at = int(time.time())
    db.commit()
    return {"status": "SUCCESS", "device_id": device_id, "timestamp": device.last_seen_at}
