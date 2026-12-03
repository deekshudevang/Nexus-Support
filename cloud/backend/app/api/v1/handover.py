"""Shift Handover Logbook and Incident Acknowledgement Audit Endpoints."""

import time
import uuid
from typing import List, Optional

from fastapi import APIRouter, Depends, HTTPException, Query, status
from pydantic import BaseModel, Field, field_validator
from sqlalchemy.orm import Session

from app.core.database import get_db_session
from app.core.rbac import AuthenticatedActor, Permission, require_permission
from app.models.incident import IncidentModel
from app.models.incident_event import IncidentEventModel
from app.models.outbox_event import OutboxEventModel
from app.models.responder import ResponderModel
from app.models.shift_handover import ShiftHandoverModel
from app.services.audit_service import record_audit_log
from app.services.outbox_publisher import process_outbox_batch

router = APIRouter(tags=["Shift Handover & Acknowledgements"])


class ShiftHandoverCreateRequest(BaseModel):
    shift_label: str = Field(..., min_length=2, max_length=64)
    summary: str = Field(..., min_length=3, max_length=4000)
    critical_notes: Optional[str] = Field(None, max_length=4000)

    @field_validator("shift_label", "summary")
    @classmethod
    def _reject_blank(cls, v: str) -> str:
        stripped = v.strip()
        if not stripped:
            raise ValueError("Field cannot be whitespace-only")
        return stripped


class ShiftHandoverResponse(BaseModel):
    id: str
    organization_id: str
    author_actor_id: str
    author_username: str
    shift_label: str
    summary: str
    critical_notes: Optional[str] = None
    open_incidents_count: int
    active_responders_count: int
    created_at: int


class IncidentAckRequest(BaseModel):
    note: Optional[str] = Field(None, max_length=500)


class IncidentAckResponse(BaseModel):
    incident_id: str
    status: str
    acknowledged_by: str
    acknowledged_at: int
    event_id: str


@router.get("/admin/shift-handover", response_model=List[ShiftHandoverResponse])
def list_shift_handovers(
    limit: int = Query(50, ge=1, le=200),
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_READ)),
    db: Session = Depends(get_db_session),
):
    """List shift handover entries within the operator's organization, newest first."""
    return (
        db.query(ShiftHandoverModel)
        .filter(ShiftHandoverModel.organization_id == actor.organization_id)
        .order_by(ShiftHandoverModel.created_at.desc())
        .limit(limit)
        .all()
    )


@router.post(
    "/admin/shift-handover",
    response_model=ShiftHandoverResponse,
    status_code=status.HTTP_201_CREATED,
)
def create_shift_handover(
    req: ShiftHandoverCreateRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_TRIAGE)),
    db: Session = Depends(get_db_session),
):
    """Record a persistent shift handover briefing with live incident & responder counts."""
    now = int(time.time())
    open_incidents_count = (
        db.query(IncidentModel)
        .filter(
            IncidentModel.organization_id == actor.organization_id,
            ~IncidentModel.status.in_(["RESOLVED", "CLOSED", "CANCELLED"]),
        )
        .count()
    )
    active_responders_count = (
        db.query(ResponderModel)
        .filter(
            ResponderModel.organization_id == actor.organization_id,
            ResponderModel.availability != "OFFLINE",
        )
        .count()
    )

    entry = ShiftHandoverModel(
        id=f"sh_{uuid.uuid4().hex[:12]}",
        organization_id=actor.organization_id,
        author_actor_id=actor.actor_id,
        author_username=actor.username or actor.actor_id,
        shift_label=req.shift_label,
        summary=req.summary,
        critical_notes=req.critical_notes.strip() if req.critical_notes and req.critical_notes.strip() else None,
        open_incidents_count=open_incidents_count,
        active_responders_count=active_responders_count,
        created_at=now,
    )
    db.add(entry)

    record_audit_log(
        db=db,
        event_type="SHIFT_HANDOVER_LOGGED",
        actor_id=actor.actor_id,
        organization_id=actor.organization_id,
        target_type="shift_handover",
        target_id=entry.id,
        details={
            "shift_label": entry.shift_label,
            "open_incidents_count": open_incidents_count,
            "active_responders_count": active_responders_count,
        },
        commit=False,
    )

    db.add(
        OutboxEventModel(
            event_id=f"evt_{uuid.uuid4().hex[:16]}",
            aggregate_type="SHIFT_HANDOVER",
            aggregate_id=entry.id,
            aggregate_version=1,
            event_type="SHIFT_HANDOVER_LOGGED",
            organization_id=actor.organization_id,
            payload={
                "shift_label": entry.shift_label,
                "author": entry.author_username,
                "actor_id": actor.actor_id,
                "open_incidents_count": open_incidents_count,
            },
            created_at=now,
        )
    )
    db.commit()
    db.refresh(entry)
    process_outbox_batch(db)
    return entry


@router.post("/incidents/{incident_id}/ack", response_model=IncidentAckResponse)
def acknowledge_incident_endpoint(
    incident_id: str,
    req: Optional[IncidentAckRequest] = None,
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_TRIAGE)),
    db: Session = Depends(get_db_session),
):
    """Record explicit dispatcher/commander acknowledgement for an incident with audit trail."""
    now = int(time.time())
    ack_note = (req.note.strip() if req and req.note and req.note.strip() else "Dispatcher acknowledged incident alert")

    inc = (
        db.query(IncidentModel)
        .filter(
            IncidentModel.id == incident_id,
            IncidentModel.organization_id == actor.organization_id,
        )
        .first()
    )
    if not inc:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Incident not found")

    from_status = inc.status
    if inc.status == "REPORTED":
        inc.status = "TRIAGED"
        inc.version = (inc.version or 1) + 1
    inc.updated_at = now

    ev = IncidentEventModel(
        incident_id=inc.id,
        event_type="INCIDENT_ACKNOWLEDGED",
        actor_id=actor.actor_id,
        from_status=from_status,
        to_status=inc.status,
        reason=ack_note,
        payload={
            "acknowledged_by": actor.username or actor.actor_id,
            "acknowledged_at": now,
            "note": ack_note,
        },
        created_at=now,
    )
    db.add(ev)
    db.flush()

    record_audit_log(
        db=db,
        event_type="INCIDENT_ACKNOWLEDGED",
        actor_id=actor.actor_id,
        organization_id=actor.organization_id,
        target_type="incident",
        target_id=inc.id,
        details={
            "acknowledged_by": actor.username or actor.actor_id,
            "from_status": from_status,
            "to_status": inc.status,
            "note": ack_note,
        },
        commit=False,
    )

    db.add(
        OutboxEventModel(
            event_id=f"evt_{uuid.uuid4().hex[:16]}",
            aggregate_type="INCIDENT",
            aggregate_id=inc.id,
            aggregate_version=inc.version or 1,
            event_type="INCIDENT_ACKNOWLEDGED",
            organization_id=inc.organization_id,
            payload={
                "actor_id": actor.actor_id,
                "acknowledged_by": actor.username or actor.actor_id,
                "status": inc.status,
                "acknowledged_at": now,
            },
            created_at=now,
        )
    )

    db.commit()
    process_outbox_batch(db)
    return IncidentAckResponse(
        incident_id=inc.id,
        status=inc.status,
        acknowledged_by=actor.username or actor.actor_id,
        acknowledged_at=now,
        event_id=str(ev.id),
    )
