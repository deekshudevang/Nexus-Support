"""Dispatch, Responders, Teams, and Assignment Workflow Endpoints."""

import time
from typing import List, Optional

from fastapi import APIRouter, Depends, HTTPException, Query, status
from pydantic import BaseModel, Field
from sqlalchemy.orm import Session

from app.core.database import get_db_session
from app.core.rbac import (
    AuthenticatedActor,
    get_current_actor,
    require_permission,
    Permission,
)
from app.models.assignment import AssignmentModel
from app.models.responder import ResponderModel
from app.models.team import TeamModel
from app.services import dispatch_service

router = APIRouter(tags=["Dispatch & Responders"])


class ResponderCreateRequest(BaseModel):
    callsign: str = Field(..., min_length=2, max_length=64)
    responder_type: str = Field("SAR", max_length=64)
    skills: List[str] = []
    user_id: Optional[int] = None
    device_id: Optional[str] = None


class ResponderResponse(BaseModel):
    id: str
    callsign: str
    responder_type: str
    skills: List[str]
    organization_id: str = "org-default"
    team_id: Optional[str] = None
    availability: str
    last_latitude: Optional[float] = None
    last_longitude: Optional[float] = None
    device_id: Optional[str] = None
    created_at: int
    authorized_vitals: bool = False
    heart_rate: Optional[int] = None
    o2_level: Optional[int] = None
    battery_level: Optional[int] = None
    rssi: Optional[int] = None


def _serialize_responder(r: ResponderModel, can_read_vitals: bool) -> dict:
    return {
        "id": r.id,
        "callsign": r.callsign,
        "responder_type": r.responder_type,
        "skills": r.skills,
        "organization_id": r.organization_id,
        "team_id": r.team_id,
        "availability": r.availability,
        "last_latitude": r.last_latitude,
        "last_longitude": r.last_longitude,
        "device_id": r.device_id,
        "created_at": r.created_at,
        "authorized_vitals": can_read_vitals,
        "heart_rate": getattr(r, "heart_rate", None) if can_read_vitals else None,
        "o2_level": getattr(r, "o2_level", None) if can_read_vitals else None,
        "battery_level": getattr(r, "battery_level", None),
        "rssi": getattr(r, "rssi", None),
    }


class TeamCreateRequest(BaseModel):
    name: str = Field(..., min_length=2, max_length=128)
    callsign: str = Field(..., min_length=2, max_length=64)
    leader_id: Optional[str] = None


class TeamResponse(BaseModel):
    id: str
    name: str
    callsign: str
    organization_id: str = "org-default"
    leader_id: Optional[str] = None
    status: str
    created_at: int


class AddMemberRequest(BaseModel):
    responder_id: str
    role_in_team: str = "MEMBER"


class DispatchRequest(BaseModel):
    responder_id: str
    team_id: Optional[str] = None


class AssignmentTransitionRequest(BaseModel):
    new_status: str
    reason: Optional[str] = None


class AssignmentResponse(BaseModel):
    id: str
    incident_id: str
    responder_id: str
    organization_id: str = "org-default"
    team_id: Optional[str] = None
    status: str
    offered_at: int
    responded_at: Optional[int] = None
    completed_at: Optional[int] = None


# ── Responder Endpoints ──────────────────────────────────────────────────────

@router.post("/responders", response_model=ResponderResponse, status_code=status.HTTP_201_CREATED)
def create_responder_endpoint(
    req: ResponderCreateRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.RESPONDER_MANAGE)),
    db: Session = Depends(get_db_session),
):
    """Enroll a new certified responder into operational roster within the organization."""
    return dispatch_service.create_responder(
        db=db,
        callsign=req.callsign,
        responder_type=req.responder_type,
        skills=req.skills,
        user_id=req.user_id,
        device_id=req.device_id,
        organization_id=actor.organization_id,
    )


@router.get("/responders", response_model=List[ResponderResponse])
def list_responders_endpoint(
    availability: Optional[str] = None,
    responder_type: Optional[str] = None,
    actor: AuthenticatedActor = Depends(require_permission(Permission.RESPONDER_READ)),
    db: Session = Depends(get_db_session),
):
    """List operational responders with availability filtering within actor's organization."""
    query = db.query(ResponderModel).filter(ResponderModel.organization_id == actor.organization_id)
    if availability:
        query = query.filter(ResponderModel.availability == availability.upper().strip())
    if responder_type:
        query = query.filter(ResponderModel.responder_type == responder_type.upper().strip())
    can_read_vitals = actor.has_permission(Permission.RESPONDER_TELEMETRY)
    return [_serialize_responder(r, can_read_vitals) for r in query.all()]


@router.get("/responders/{responder_id}", response_model=ResponderResponse)
def get_responder_endpoint(
    responder_id: str,
    actor: AuthenticatedActor = Depends(require_permission(Permission.RESPONDER_READ)),
    db: Session = Depends(get_db_session),
):
    """Retrieve responder profile and telemetry with tenant isolation."""
    responder = (
        db.query(ResponderModel)
        .filter(ResponderModel.id == responder_id, ResponderModel.organization_id == actor.organization_id)
        .first()
    )
    if not responder:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Responder not found")
    can_read_vitals = actor.has_permission(Permission.RESPONDER_TELEMETRY)
    return _serialize_responder(responder, can_read_vitals)


# ── Team Endpoints ───────────────────────────────────────────────────────────

@router.post("/teams", response_model=TeamResponse, status_code=status.HTTP_201_CREATED)
def create_team_endpoint(
    req: TeamCreateRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.TEAM_MANAGE)),
    db: Session = Depends(get_db_session),
):
    """Create a tactical search & rescue or medical team within the organization."""
    return dispatch_service.create_team(
        db=db,
        name=req.name,
        callsign=req.callsign,
        leader_id=req.leader_id,
        organization_id=actor.organization_id,
    )


@router.get("/teams", response_model=List[TeamResponse])
def list_teams_endpoint(
    actor: AuthenticatedActor = Depends(require_permission(Permission.TEAM_READ)),
    db: Session = Depends(get_db_session),
):
    """List active operational teams within actor's organization."""
    return db.query(TeamModel).filter(TeamModel.organization_id == actor.organization_id).all()


@router.post("/teams/{team_id}/members")
def add_team_member_endpoint(
    team_id: str,
    req: AddMemberRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.TEAM_MANAGE)),
    db: Session = Depends(get_db_session),
):
    """Assign responder to team roster within organization."""
    team = db.query(TeamModel).filter(TeamModel.id == team_id, TeamModel.organization_id == actor.organization_id).first()
    if not team:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Team not found")
    responder = db.query(ResponderModel).filter(ResponderModel.id == req.responder_id, ResponderModel.organization_id == actor.organization_id).first()
    if not responder:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Responder not found")

    member = dispatch_service.add_team_member(
        db=db,
        team_id=team_id,
        responder_id=req.responder_id,
    )
    return {"status": "SUCCESS", "membership_id": member.id}


# ── Dispatch & Assignment Endpoints ──────────────────────────────────────────

@router.post("/incidents/{incident_id}/assignments", response_model=AssignmentResponse, status_code=status.HTTP_201_CREATED)
def dispatch_incident_endpoint(
    incident_id: str,
    req: DispatchRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.ASSIGNMENT_DISPATCH)),
    db: Session = Depends(get_db_session),
):
    """Dispatch responder to an incident with multi-tenant and concurrency protection."""
    return dispatch_service.dispatch_responder(
        db=db,
        incident_id=incident_id,
        responder_id=req.responder_id,
        team_id=req.team_id,
        actor_id=actor.actor_id,
        organization_id=actor.organization_id,
    )


@router.get("/incidents/{incident_id}/assignments", response_model=List[AssignmentResponse])
def list_incident_assignments_endpoint(
    incident_id: str,
    actor: AuthenticatedActor = Depends(require_permission(Permission.ASSIGNMENT_READ)),
    db: Session = Depends(get_db_session),
):
    """List all assignments associated with an incident within actor's organization."""
    incident = db.query(IncidentModel).filter(IncidentModel.id == incident_id, IncidentModel.organization_id == actor.organization_id).first()
    if not incident:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Incident not found")
    return db.query(AssignmentModel).filter(AssignmentModel.incident_id == incident_id, AssignmentModel.organization_id == actor.organization_id).all()


@router.post("/assignments/{assignment_id}/transition", response_model=AssignmentResponse)
def transition_assignment_endpoint(
    assignment_id: str,
    req: AssignmentTransitionRequest,
    actor: AuthenticatedActor = Depends(get_current_actor),
    db: Session = Depends(get_db_session),
):
    """Advance assignment status through the operational workflow."""
    return dispatch_service.transition_assignment(
        db=db,
        assignment_id=assignment_id,
        new_status=req.new_status,
        actor=actor,
        reason=req.reason,
    )
