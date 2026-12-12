"""Admin Operations, Health Telemetry, Status Chain, Escalation, Users & Audit Logs API."""

import csv
import io
import time
from typing import Any, Dict, List, Optional

from fastapi import APIRouter, Depends, HTTPException, Query, Response, status
from pydantic import BaseModel, Field
from sqlalchemy import text
from sqlalchemy.orm import Session

from app.core.database import get_db_session
from app.core.rbac import AuthenticatedActor, Permission, ROLE_HIERARCHY, Role, require_permission
from app.core.security import hash_password, validate_password_policy
from app.models.assignment import AssignmentModel
from app.models.audit_log import AuditLogModel
from app.models.device import DeviceModel
from app.models.incident import IncidentModel
from app.models.incident_event import IncidentEventModel
from app.models.node import NodeStatusModel
from app.models.outbox_event import OutboxEventModel
from app.models.push_delivery import PushDeadLetterModel, PushDeliveryRecordModel
from app.models.sos import SosPacketModel
from app.models.user import UserModel
from app.services import dispatch_service, incident_service
from app.services.alert_manager import alert_manager
from app.services.audit_service import get_last_system_error, record_audit_log
from app.services.push_notification_service import push_fallback_service

router = APIRouter(tags=["Admin & Operations"])

VALID_USER_ROLES = {
    Role.ADMIN.value,
    Role.COMMANDER.value,
    Role.DISPATCHER.value,
    Role.RESPONDER.value,
    Role.VIEWER.value,
}


class ReassignRequest(BaseModel):
    responder_id: str
    team_id: Optional[str] = None
    reason: Optional[str] = None


class EscalateRequest(BaseModel):
    reason: Optional[str] = None


class CloseIncidentRequest(BaseModel):
    notes: str = Field(..., min_length=2, max_length=1000)
    target_status: str = Field("RESOLVED", max_length=32)


class EscalationCheckRequest(BaseModel):
    timeout_sec: int = Field(300, ge=10, le=86400)


class AdminUserCreateRequest(BaseModel):
    username: str = Field(..., min_length=3, max_length=64)
    email: Optional[str] = Field(None, max_length=128)
    password: str = Field(..., min_length=6, max_length=128)
    role: str = Field(Role.DISPATCHER.value, max_length=32)


class AdminUserUpdateRequest(BaseModel):
    role: Optional[str] = Field(None, max_length=32)
    is_active: Optional[bool] = None


class AdminUserResponse(BaseModel):
    id: int
    username: str
    email: Optional[str] = None
    role: str
    status: str
    organization_id: str
    is_active: bool
    last_login: Optional[int] = None
    created_at: int


# ── System Health Telemetry ──────────────────────────────────────────────────

@router.get("/admin/health")
def get_admin_health(
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_READ)),
    db: Session = Depends(get_db_session),
):
    """Return backend, DB, WebSocket, outbox queue, per-device sync, and last error telemetry."""
    db_status = "ok"
    try:
        db.execute(text("SELECT 1"))
    except Exception:
        db_status = "error"

    outbox_queue_size = (
        db.query(OutboxEventModel)
        .filter(
            OutboxEventModel.published_at.is_(None),
            OutboxEventModel.organization_id == actor.organization_id,
        )
        .count()
    )
    devices = (
        db.query(DeviceModel)
        .filter(DeviceModel.organization_id == actor.organization_id)
        .order_by(DeviceModel.last_seen_at.desc())
        .limit(100)
        .all()
    )
    node_map = {
        n.deviceId: n
        for n in db.query(NodeStatusModel)
        .filter(NodeStatusModel.organization_id == actor.organization_id)
        .order_by(NodeStatusModel.timestamp.desc())
        .limit(200)
        .all()
    }

    device_rows = []
    seen_ids = set()
    for d in devices:
        seen_ids.add(d.device_id)
        node = node_map.get(d.device_id)
        device_rows.append(
            {
                "device_id": d.device_id,
                "role": d.role,
                "status": d.status,
                "last_seen_at": d.last_seen_at or (node.timestamp if node else None),
                "battery_level": node.batteryLevel if node else None,
            }
        )

    for node in node_map.values():
        if node.deviceId not in seen_ids:
            device_rows.append(
                {
                    "device_id": node.deviceId,
                    "role": node.role,
                    "status": "ACTIVE",
                    "last_seen_at": node.timestamp,
                    "battery_level": node.batteryLevel,
                }
            )

    return {
        "backend_status": "ok" if db_status == "ok" else "degraded",
        "database_status": db_status,
        "websocket_subscribers": alert_manager.count_for_org(actor.organization_id),
        "outbox_queue_size": outbox_queue_size,
        "devices": device_rows,
        "last_error": get_last_system_error(),
        "server_time": int(time.time()),
    }


# ── Incident Status Chain & Provenance ───────────────────────────────────────

@router.get("/admin/incidents/{incident_id}/status-chain")
def get_incident_status_chain(
    incident_id: str,
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_READ)),
    db: Session = Depends(get_db_session),
):
    """Build the 6-stage lifecycle status chain & transport provenance for an incident."""
    incident = (
        db.query(IncidentModel)
        .filter(IncidentModel.id == incident_id, IncidentModel.organization_id == actor.organization_id)
        .first()
    )
    if not incident:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Incident not found")

    sos = db.query(SosPacketModel).filter(SosPacketModel.uuid == incident_id).first()
    events = (
        db.query(IncidentEventModel)
        .filter(IncidentEventModel.incident_id == incident_id)
        .order_by(IncidentEventModel.created_at.asc())
        .all()
    )
    assignments = (
        db.query(AssignmentModel)
        .filter(AssignmentModel.incident_id == incident_id, AssignmentModel.organization_id == actor.organization_id)
        .order_by(AssignmentModel.offered_at.asc())
        .all()
    )

    delivery_rec = push_fallback_service.delivery_records.get(incident_id)
    sent_at = sos.timestamp if sos else incident.created_at
    mesh_ack_at = (
        (sos.meshAckAt if sos else None)
        or incident.mesh_ack_at
        or next((e.created_at for e in events if e.event_type == "MESH_ACK"), None)
        or (delivery_rec.acknowledged_at if delivery_rec and delivery_rec.acknowledged_at else None)
    )
    if not mesh_ack_at and sos and sos.status in ("ACKNOWLEDGED", "DELIVERED"):
        mesh_ack_at = sos.timestamp

    cloud_received_at = (
        next((e.created_at for e in events if e.event_type in ("CLOUD_RECEIVED", "CREATED")), None)
        or incident.updated_at
        or incident.created_at
    )
    dispatched_at = next((a.offered_at for a in assignments if a.offered_at), None)
    if not dispatched_at:
        dispatched_at = next((e.created_at for e in events if e.event_type == "ASSIGNMENT_CREATED"), None)

    ack_assignment = next(
        (
            a
            for a in assignments
            if a.responded_at is not None or a.status in ("ACCEPTED", "EN_ROUTE", "ON_SCENE", "COMPLETED")
        ),
        None,
    )
    responder_ack_at = (
        ack_assignment.responded_at
        if ack_assignment and ack_assignment.responded_at
        else next(
            (e.created_at for e in events if e.event_type == "ASSIGNMENT_STATUS_CHANGED" and e.to_status in ("ACCEPTED", "EN_ROUTE", "ON_SCENE")),
            None,
        )
    )

    resolved_at = (
        incident.resolved_at
        or next((a.completed_at for a in assignments if a.completed_at), None)
        or next((e.created_at for e in events if e.to_status in ("RESOLVED", "CLOSED")), None)
    )

    origin_channel = (
        (sos.originChannel if sos else None)
        or incident.origin_channel
        or ("MESH_RELAY" if (sos and (sos.hopCount or 0) > 0) else "DIRECT_CLOUD")
    )

    return {
        "incident_id": incident.id,
        "status": incident.status,
        "priority": incident.priority,
        "provenance": {
            "origin_channel": origin_channel,
            "hop_count": sos.hopCount if sos else 0,
            "gateway_device_id": (sos.gatewayDeviceId if sos else None) or incident.gateway_device_id,
            "relay_device_id": (sos.relayDeviceId if sos else None) or incident.relay_device_id,
        },
        "steps": [
            {"key": "SENT", "label": "Sent", "completed": sent_at is not None, "timestamp": sent_at},
            {"key": "MESH_ACK", "label": "Mesh ACK", "completed": mesh_ack_at is not None, "timestamp": mesh_ack_at},
            {"key": "CLOUD_RECEIVED", "label": "Cloud Received", "completed": cloud_received_at is not None, "timestamp": cloud_received_at},
            {"key": "DISPATCHED", "label": "Dispatched", "completed": dispatched_at is not None, "timestamp": dispatched_at},
            {"key": "RESPONDER_ACKNOWLEDGED", "label": "Responder ACK", "completed": responder_ack_at is not None, "timestamp": responder_ack_at},
            {"key": "RESOLVED", "label": "Resolved", "completed": resolved_at is not None or incident.status in ("RESOLVED", "CLOSED"), "timestamp": resolved_at},
        ],
    }


# ── Dispatch Reassignment, Escalation & Close ────────────────────────────────

@router.post("/incidents/{incident_id}/reassign")
def reassign_incident_endpoint(
    incident_id: str,
    req: ReassignRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.ASSIGNMENT_DISPATCH)),
    db: Session = Depends(get_db_session),
):
    """Cancel active responder assignment and reassign to a new responder/team."""
    asgn = dispatch_service.reassign_incident(
        db=db,
        incident_id=incident_id,
        new_responder_id=req.responder_id,
        team_id=req.team_id,
        reason=req.reason,
        actor_id=actor.actor_id,
        organization_id=actor.organization_id,
    )
    return {
        "id": asgn.id,
        "incident_id": asgn.incident_id,
        "responder_id": asgn.responder_id,
        "organization_id": asgn.organization_id,
        "team_id": asgn.team_id,
        "status": asgn.status,
        "offered_at": asgn.offered_at,
    }


@router.post("/incidents/{incident_id}/escalate")
def escalate_incident_endpoint(
    incident_id: str,
    req: EscalateRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_TRIAGE)),
    db: Session = Depends(get_db_session),
):
    """Escalate an incident priority due to timeout or commander directive."""
    inc = incident_service.escalate_incident(
        db=db,
        incident_id=incident_id,
        actor_id=actor.actor_id,
        reason=req.reason,
        organization_id=actor.organization_id,
    )
    return {"id": inc.id, "status": inc.status, "priority": inc.priority, "updated_at": inc.updated_at}


@router.post("/incidents/{incident_id}/close")
def close_incident_endpoint(
    incident_id: str,
    req: CloseIncidentRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_CLOSE)),
    db: Session = Depends(get_db_session),
):
    """Resolve or close an incident with mandatory commander notes."""
    inc = incident_service.close_incident_with_notes(
        db=db,
        incident_id=incident_id,
        actor_id=actor.actor_id,
        notes=req.notes,
        target_status=req.target_status,
        organization_id=actor.organization_id,
    )
    return {
        "id": inc.id,
        "status": inc.status,
        "resolved_at": inc.resolved_at,
        "updated_at": inc.updated_at,
    }


@router.post("/admin/escalations/check")
def check_unacknowledged_escalations_endpoint(
    req: EscalationCheckRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_TRIAGE)),
    db: Session = Depends(get_db_session),
):
    """Escalate tenant incidents whose DISPATCHED assignment exceeded timeout_sec without ack."""
    now = int(time.time())
    cutoff = now - req.timeout_sec
    stale = (
        db.query(AssignmentModel)
        .filter(
            AssignmentModel.organization_id == actor.organization_id,
            AssignmentModel.status == "DISPATCHED",
            AssignmentModel.responded_at.is_(None),
            AssignmentModel.offered_at <= cutoff,
        )
        .all()
    )
    escalated_ids = []
    for asgn in stale:
        inc = db.query(IncidentModel).filter(IncidentModel.id == asgn.incident_id).first()
        if inc and inc.status not in ("RESOLVED", "CLOSED", "CANCELLED") and inc.priority > 1:
            incident_service.escalate_incident(
                db=db,
                incident_id=inc.id,
                actor_id=actor.actor_id,
                reason=f"Auto-escalated: unacknowledged after {req.timeout_sec}s",
                organization_id=actor.organization_id,
            )
            escalated_ids.append(inc.id)
    return {"checked": len(stale), "escalated_incidents": escalated_ids}


# ── Audit Logs & CSV Export ──────────────────────────────────────────────────

def _query_audit_logs(
    db: Session,
    organization_id: str,
    event_type: Optional[str] = None,
    actor_id: Optional[str] = None,
    target_type: Optional[str] = None,
    since: Optional[int] = None,
    limit: int = 200,
):
    q = db.query(AuditLogModel).filter(AuditLogModel.organization_id == organization_id)
    if event_type:
        q = q.filter(AuditLogModel.event_type == event_type.strip().upper())
    if actor_id:
        q = q.filter(AuditLogModel.actor_id.contains(actor_id.strip()))
    if target_type:
        q = q.filter(AuditLogModel.target_type == target_type.strip().lower())
    if since is not None:
        q = q.filter(AuditLogModel.created_at >= since)
    return q.order_by(AuditLogModel.created_at.desc(), AuditLogModel.id.desc()).limit(limit).all()


@router.get("/admin/audit-logs")
def list_audit_logs(
    event_type: Optional[str] = None,
    actor_id: Optional[str] = None,
    target_type: Optional[str] = None,
    since: Optional[int] = None,
    limit: int = Query(100, ge=1, le=500),
    actor: AuthenticatedActor = Depends(require_permission(Permission.AUDIT_READ)),
    db: Session = Depends(get_db_session),
):
    """Query tenant-scoped audit trail entries."""
    rows = _query_audit_logs(db, actor.organization_id, event_type, actor_id, target_type, since, limit)
    return [
        {
            "id": r.id,
            "event_type": r.event_type,
            "actor_id": r.actor_id,
            "organization_id": r.organization_id,
            "target_type": r.target_type,
            "target_id": r.target_id,
            "details": r.details,
            "created_at": r.created_at,
        }
        for r in rows
    ]


@router.get("/admin/audit-logs/export")
def export_audit_logs_csv(
    event_type: Optional[str] = None,
    actor_id: Optional[str] = None,
    target_type: Optional[str] = None,
    since: Optional[int] = None,
    actor: AuthenticatedActor = Depends(require_permission(Permission.AUDIT_READ)),
    db: Session = Depends(get_db_session),
):
    """Export filtered tenant audit logs as CSV."""
    rows = _query_audit_logs(db, actor.organization_id, event_type, actor_id, target_type, since, 1000)
    buf = io.StringIO()
    writer = csv.writer(buf)
    writer.writerow(["id", "created_at", "event_type", "actor_id", "target_type", "target_id", "details"])
    for r in rows:
        writer.writerow([r.id, r.created_at, r.event_type, r.actor_id or "", r.target_type or "", r.target_id or "", str(r.details or {})])
    return Response(
        content=buf.getvalue(),
        media_type="text/csv",
        headers={"Content-Disposition": "attachment; filename=nexus_support_audit_logs.csv"},
    )


# ── Tenant-Scoped User & Role Management ─────────────────────────────────────

@router.get("/admin/users", response_model=List[AdminUserResponse])
def list_users(
    actor: AuthenticatedActor = Depends(require_permission(Permission.USER_MANAGE)),
    db: Session = Depends(get_db_session),
):
    """List users within the administrator's organization."""
    users = (
        db.query(UserModel)
        .filter(UserModel.organization_id == actor.organization_id)
        .order_by(UserModel.created_at.desc())
        .all()
    )
    return users


@router.post("/admin/users", response_model=AdminUserResponse, status_code=status.HTTP_201_CREATED)
def create_org_user(
    req: AdminUserCreateRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.USER_MANAGE)),
    db: Session = Depends(get_db_session),
):
    """Create a user scoped to the admin's organization with validated RBAC role."""
    role = req.role.lower().strip()
    if role not in VALID_USER_ROLES:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=f"Invalid role '{req.role}'")
    if ROLE_HIERARCHY.get(role, 999) > ROLE_HIERARCHY.get(actor.role, 0):
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Cannot create user with higher privilege than caller")
    username = req.username.strip()
    email = req.email.strip() if req.email else None
    validate_password_policy(req.password, username)
    if db.query(UserModel).filter(UserModel.username == username).first():
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Username already exists")
    if email and db.query(UserModel).filter(UserModel.email == email).first():
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="Email already registered")

    user = UserModel(
        username=username,
        email=email,
        password_hash=hash_password(req.password),
        role=role,
        status="active",
        organization_id=actor.organization_id,
        is_active=True,
        token_version=1,
        created_at=int(time.time()),
    )
    db.add(user)
    try:
        db.flush()
    except Exception as exc:
        db.rollback()
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail="User with username or email already exists") from exc
    record_audit_log(
        db=db,
        event_type="USER_CREATED",
        actor_id=actor.actor_id,
        organization_id=actor.organization_id,
        target_type="user",
        target_id=str(user.id),
        details={"username": user.username, "role": user.role},
    )
    db.commit()
    db.refresh(user)
    alert_manager.schedule_disconnect_user(user.id)
    return user


@router.patch("/admin/users/{user_id}", response_model=AdminUserResponse)
def update_org_user(
    user_id: int,
    req: AdminUserUpdateRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.USER_MANAGE)),
    db: Session = Depends(get_db_session),
):
    """Update a tenant user's RBAC role or active state and revoke old tokens."""
    user = (
        db.query(UserModel)
        .filter(UserModel.id == user_id, UserModel.organization_id == actor.organization_id)
        .first()
    )
    if not user:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="User not found")

    changes: Dict[str, Any] = {}
    if req.role is not None:
        role = req.role.lower().strip()
        if role not in VALID_USER_ROLES:
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=f"Invalid role '{req.role}'")
        if ROLE_HIERARCHY.get(role, 999) > ROLE_HIERARCHY.get(actor.role, 0):
            raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Cannot promote user above caller privilege")
        changes["role"] = {"from": user.role, "to": role}
        user.role = role
    if req.is_active is not None:
        changes["is_active"] = {"from": user.is_active, "to": req.is_active}
        user.is_active = req.is_active
        user.status = "active" if req.is_active else "suspended"

    user.token_version += 1
    record_audit_log(
        db=db,
        event_type="USER_UPDATED",
        actor_id=actor.actor_id,
        organization_id=actor.organization_id,
        target_type="user",
        target_id=str(user.id),
        details=changes,
    )
    db.commit()
    db.refresh(user)
    alert_manager.schedule_disconnect_user(user.id)
    return user


# ── Persistent Push Delivery & Dead-Letter Queue Inspection / Replay ─────────

@router.get("/admin/push/deliveries")
def list_push_deliveries(
    limit: int = Query(50, ge=1, le=200),
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_READ)),
    db: Session = Depends(get_db_session),
):
    rows = (
        db.query(PushDeliveryRecordModel)
        .filter(PushDeliveryRecordModel.organization_id == actor.organization_id)
        .order_by(PushDeliveryRecordModel.updated_at.desc())
        .limit(limit)
        .all()
    )
    summary = {"PENDING_ACK": 0, "ACKNOWLEDGED": 0, "FAILED_DLQ": 0, "EXPIRED": 0}
    for r in rows:
        summary[r.status] = summary.get(r.status, 0) + 1
    return {
        "summary": summary,
        "deliveries": [
            {
                "id": r.id,
                "message_id": r.message_id,
                "recipient": r.recipient,
                "channel": r.channel,
                "status": r.status,
                "attempt_count": r.attempt_count,
                "last_error": r.last_error,
                "created_at": r.created_at,
                "updated_at": r.updated_at,
                "acknowledged_at": r.acknowledged_at,
            }
            for r in rows
        ],
    }


@router.get("/admin/push/dlq")
def list_push_dlq(
    include_replayed: bool = Query(False),
    actor: AuthenticatedActor = Depends(require_permission(Permission.AUDIT_READ)),
    db: Session = Depends(get_db_session),
):
    q = db.query(PushDeadLetterModel).filter(PushDeadLetterModel.organization_id == actor.organization_id)
    if not include_replayed:
        q = q.filter(PushDeadLetterModel.replayed_at.is_(None))
    rows = q.order_by(PushDeadLetterModel.failed_at.desc()).limit(100).all()
    return [
        {
            "id": r.id,
            "delivery_id": r.delivery_id,
            "message_id": r.message_id,
            "recipient": r.recipient,
            "channel": r.channel,
            "attempts": r.attempts,
            "reason": r.reason,
            "failed_at": r.failed_at,
            "replayed_at": r.replayed_at,
            "replayed_by": r.replayed_by,
        }
        for r in rows
    ]


@router.post("/admin/push/dlq/{dlq_id}/replay")
async def replay_push_dlq(
    dlq_id: str,
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_TRIAGE)),
    db: Session = Depends(get_db_session),
):
    try:
        res = await push_fallback_service.replay_dlq_entry(
            db=db,
            dlq_id=dlq_id,
            actor_id=actor.actor_id,
            organization_id=actor.organization_id,
        )
    except KeyError as exc:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Push DLQ entry not found") from exc

    record_audit_log(
        db=db,
        event_type="PUSH_DLQ_REPLAY",
        actor_id=actor.actor_id,
        organization_id=actor.organization_id,
        target_type="push_dlq",
        target_id=dlq_id,
        details=res,
    )
    db.commit()
    return res
