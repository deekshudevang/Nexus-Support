"""Custom Dispatch Roles, Tactical Map Sectors, and CAP Alert Feed Endpoints."""

import json
import os
import re
import time
import urllib.request
import uuid
import xml.etree.ElementTree as ET
from typing import Any, Dict, List, Optional

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel, Field
from sqlalchemy.orm import Session

from app.core.database import get_db_session
from app.core.rbac import (
    AuthenticatedActor,
    Permission,
    require_permission,
)
from app.models.audit_log import AuditLogModel
from app.models.tactical_admin import CustomRoleModel, TacticalSectorModel

router = APIRouter(tags=["Tactical Console"])

DEFAULT_SYSTEM_ROLES = [
    {"id": "sys_lead", "name": "LEAD", "description": "Primary Incident Commander", "is_default": True, "is_archived": False},
    {"id": "sys_medic", "name": "MEDIC", "description": "Triage & Stabilization", "is_default": True, "is_archived": False},
    {"id": "sys_rescue", "name": "RESCUE", "description": "Extraction / Search", "is_default": True, "is_archived": False},
    {"id": "sys_hazmat", "name": "HAZMAT", "description": "Containment & Neutralization", "is_default": True, "is_archived": False},
    {"id": "sys_support", "name": "SUPPORT", "description": "Comms & Perimeter", "is_default": True, "is_archived": False},
]
DEFAULT_ROLE_NAMES = {r["name"] for r in DEFAULT_SYSTEM_ROLES}
ROLE_NAME_RE = re.compile(r"^[A-Z0-9_-]{2,24}$")
ALLOWED_SECTOR_TYPES = {"EVACUATION", "EXCLUSION", "LZ", "TRIAGE"}


def _record_audit(db: Session, event_type: str, actor: AuthenticatedActor, target_type: str, target_id: str, details: dict):
    db.add(
        AuditLogModel(
            event_type=event_type,
            actor_id=actor.actor_id,
            target_type=target_type,
            target_id=target_id,
            details=details,
            created_at=int(time.time()),
        )
    )


class RoleCreateRequest(BaseModel):
    name: str = Field(..., min_length=2, max_length=24)
    description: str = Field("", max_length=200)


class RoleUpdateRequest(BaseModel):
    name: Optional[str] = Field(None, min_length=2, max_length=24)
    description: Optional[str] = Field(None, max_length=200)


class SectorCreateRequest(BaseModel):
    label: str = Field(..., min_length=1, max_length=64)
    sector_type: str = Field(..., min_length=2, max_length=32)
    geometry: Dict[str, Any]


@router.get("/roles")
def list_roles_endpoint(
    include_archived: bool = False,
    actor: AuthenticatedActor = Depends(require_permission(Permission.RESPONDER_READ)),
    db: Session = Depends(get_db_session),
):
    query = db.query(CustomRoleModel).filter(CustomRoleModel.organization_id == actor.organization_id)
    if not include_archived:
        query = query.filter(CustomRoleModel.is_archived == False)  # noqa: E712
    custom_rows = query.order_by(CustomRoleModel.created_at.asc()).all()
    custom_list = [
        {
            "id": r.id,
            "name": r.name,
            "description": r.description,
            "is_default": False,
            "is_archived": bool(r.is_archived),
            "created_by": r.created_by,
            "created_at": r.created_at,
        }
        for r in custom_rows
    ]
    return DEFAULT_SYSTEM_ROLES + custom_list


@router.post("/roles", status_code=status.HTTP_201_CREATED)
def create_role_endpoint(
    req: RoleCreateRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.TEAM_MANAGE)),
    db: Session = Depends(get_db_session),
):
    normalized = req.name.strip().upper().replace(" ", "_")
    if not ROLE_NAME_RE.match(normalized):
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Role name must be 2-24 characters using A-Z, 0-9, _ or -.",
        )
    if normalized in DEFAULT_ROLE_NAMES:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=f"Role '{normalized}' is a built-in system role.")

    existing = (
        db.query(CustomRoleModel)
        .filter(CustomRoleModel.organization_id == actor.organization_id, CustomRoleModel.name == normalized)
        .first()
    )
    if existing:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=f"Role '{normalized}' already exists.")

    now = int(time.time())
    role = CustomRoleModel(
        id=f"role_{uuid.uuid4().hex[:12]}",
        name=normalized,
        description=req.description.strip(),
        organization_id=actor.organization_id,
        is_archived=False,
        created_by=actor.actor_id,
        created_at=now,
        updated_at=now,
    )
    db.add(role)
    _record_audit(db, "CUSTOM_ROLE_CREATED", actor, "custom_role", role.id, {"name": role.name})
    db.commit()
    db.refresh(role)
    return {
        "id": role.id,
        "name": role.name,
        "description": role.description,
        "is_default": False,
        "is_archived": role.is_archived,
        "created_by": role.created_by,
        "created_at": role.created_at,
    }


@router.patch("/roles/{role_id}")
def update_role_endpoint(
    role_id: str,
    req: RoleUpdateRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.TEAM_MANAGE)),
    db: Session = Depends(get_db_session),
):
    role = (
        db.query(CustomRoleModel)
        .filter(CustomRoleModel.id == role_id, CustomRoleModel.organization_id == actor.organization_id)
        .first()
    )
    if not role:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Custom role not found")

    if req.name is not None:
        normalized = req.name.strip().upper().replace(" ", "_")
        if not ROLE_NAME_RE.match(normalized):
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Role name must be 2-24 chars [A-Z0-9_-].")
        if normalized in DEFAULT_ROLE_NAMES:
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Cannot collide with built-in role name.")
        dup = (
            db.query(CustomRoleModel)
            .filter(
                CustomRoleModel.organization_id == actor.organization_id,
                CustomRoleModel.name == normalized,
                CustomRoleModel.id != role_id,
            )
            .first()
        )
        if dup:
            raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=f"Role '{normalized}' already exists.")
        role.name = normalized

    if req.description is not None:
        role.description = req.description.strip()

    role.updated_at = int(time.time())
    _record_audit(db, "CUSTOM_ROLE_UPDATED", actor, "custom_role", role.id, {"name": role.name})
    db.commit()
    return {
        "id": role.id,
        "name": role.name,
        "description": role.description,
        "is_default": False,
        "is_archived": role.is_archived,
    }


@router.post("/roles/{role_id}/archive")
def archive_role_endpoint(
    role_id: str,
    actor: AuthenticatedActor = Depends(require_permission(Permission.TEAM_MANAGE)),
    db: Session = Depends(get_db_session),
):
    role = (
        db.query(CustomRoleModel)
        .filter(CustomRoleModel.id == role_id, CustomRoleModel.organization_id == actor.organization_id)
        .first()
    )
    if not role:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Custom role not found")

    role.is_archived = not bool(role.is_archived)
    role.updated_at = int(time.time())
    _record_audit(db, "CUSTOM_ROLE_ARCHIVED", actor, "custom_role", role.id, {"is_archived": role.is_archived})
    db.commit()
    return {"id": role.id, "name": role.name, "is_archived": role.is_archived}


@router.get("/sectors")
def list_sectors_endpoint(
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_READ)),
    db: Session = Depends(get_db_session),
):
    rows = (
        db.query(TacticalSectorModel)
        .filter(TacticalSectorModel.organization_id == actor.organization_id)
        .order_by(TacticalSectorModel.created_at.desc())
        .all()
    )
    return [
        {
            "id": r.id,
            "label": r.label,
            "sector_type": r.sector_type,
            "geometry": r.geometry,
            "author": r.author,
            "created_at": r.created_at,
        }
        for r in rows
    ]


@router.post("/sectors", status_code=status.HTTP_201_CREATED)
def create_sector_endpoint(
    req: SectorCreateRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_TRIAGE)),
    db: Session = Depends(get_db_session),
):
    sector_type = req.sector_type.strip().upper()
    if sector_type not in ALLOWED_SECTOR_TYPES:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail=f"sector_type must be one of {sorted(ALLOWED_SECTOR_TYPES)}",
        )
    if not req.geometry or "type" not in req.geometry:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Valid geometry payload required")

    sector = TacticalSectorModel(
        id=f"sector_{uuid.uuid4().hex[:12]}",
        label=req.label.strip(),
        sector_type=sector_type,
        geometry=req.geometry,
        organization_id=actor.organization_id,
        author=actor.username,
        created_at=int(time.time()),
    )
    db.add(sector)
    _record_audit(
        db,
        "TACTICAL_SECTOR_CREATED",
        actor,
        "tactical_sector",
        sector.id,
        {"label": sector.label, "sector_type": sector.sector_type, "web_only": True},
    )
    db.commit()
    db.refresh(sector)
    return {
        "id": sector.id,
        "label": sector.label,
        "sector_type": sector.sector_type,
        "geometry": sector.geometry,
        "author": sector.author,
        "created_at": sector.created_at,
    }


@router.delete("/sectors/{sector_id}")
def delete_sector_endpoint(
    sector_id: str,
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_TRIAGE)),
    db: Session = Depends(get_db_session),
):
    sector = (
        db.query(TacticalSectorModel)
        .filter(TacticalSectorModel.id == sector_id, TacticalSectorModel.organization_id == actor.organization_id)
        .first()
    )
    if not sector:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Sector not found")
    _record_audit(db, "TACTICAL_SECTOR_DELETED", actor, "tactical_sector", sector.id, {"label": sector.label})
    db.delete(sector)
    db.commit()
    return {"status": "deleted", "id": sector_id}


@router.get("/alerts/feed")
def get_cap_alert_feed(
    _: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_READ)),
):
    """
    Fetches configurable Common Alerting Protocol (CAP) / Atom alert feed if configured.
    Never invents or caches fake alerts when unconfigured or offline.
    """
    feed_url = os.getenv("CAP_ALERT_FEED_URL", "").strip()
    if not feed_url:
        return {"configured": False, "source": None, "status": "UNCONFIGURED", "alerts": []}

    try:
        req = urllib.request.Request(feed_url, headers={"Accept": "application/cap+xml, application/xml, application/json"})
        with urllib.request.urlopen(req, timeout=3.0) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
        alerts: List[dict] = []
        if raw.lstrip().startswith("{") or raw.lstrip().startswith("["):
            parsed = json.loads(raw)
            items = parsed if isinstance(parsed, list) else parsed.get("alerts", parsed.get("features", []))
            for item in items[:10]:
                headline = item.get("headline") or item.get("title") or item.get("properties", {}).get("headline")
                if headline:
                    alerts.append({
                        "headline": str(headline),
                        "severity": str(item.get("severity") or item.get("properties", {}).get("severity") or "INFO"),
                    })
        else:
            root = ET.fromstring(raw)
            for info in root.iter():
                if info.tag.endswith("headline") and info.text:
                    alerts.append({"headline": info.text.strip(), "severity": "CAP"})
                    if len(alerts) >= 10:
                        break
        return {"configured": True, "source": feed_url, "status": "LIVE", "alerts": alerts}
    except Exception:
        return {"configured": True, "source": feed_url, "status": "UNREACHABLE", "alerts": []}
