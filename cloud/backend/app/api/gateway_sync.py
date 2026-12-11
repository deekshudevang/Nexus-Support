"""Gateway synchronization, SOS ingestion, node telemetry, location sync, and push ACK routes."""

from contextlib import ExitStack
import logging
import time
import uuid
from typing import List, Optional

from fastapi import APIRouter, Depends, Header, HTTPException, Query, status
from pydantic import BaseModel, Field

from app.core.legacy_db import get_db
from app.core.observability import get_tracer, metrics_registry
from opentelemetry.trace import Status, StatusCode
from app.core.rbac import AuthenticatedActor, Permission, require_permission, verify_gateway_actor
from app.models.assignment import AssignmentModel
from app.models.device import DeviceModel
from app.models.incident import IncidentModel
from app.models.incident_event import IncidentEventModel
from app.models.location_event import LocationEventModel
from app.models.node import NodeStatusModel
from app.models.outbox_event import OutboxEventModel
from app.models.responder import ResponderModel
from app.models.sos import SosPacketModel
from app.services.alert_manager import alert_manager
from app.services.audit_service import record_audit_log, record_system_error
from app.services.outbox_publisher import process_outbox_batch
from app.services.push_notification_service import push_fallback_service

logger = logging.getLogger("meshlink.backend")
router = APIRouter(tags=["Gateway Sync & Telemetry"])


class SosPacket(BaseModel):
    uuid: str = Field(..., min_length=1, max_length=128)
    senderId: str = Field(..., min_length=1, max_length=128)
    senderName: str = Field("", max_length=128)
    emergencyType: str = Field(..., min_length=1, max_length=64)
    severity: int = Field(..., ge=1, le=10)
    latitude: Optional[float] = Field(None, ge=-90.0, le=90.0, allow_inf_nan=False)
    longitude: Optional[float] = Field(None, ge=-180.0, le=180.0, allow_inf_nan=False)
    gpsFixAvailable: Optional[bool] = Field(None)
    message: str = Field(..., max_length=4096)
    timestamp: int
    status: str = Field(..., min_length=1, max_length=32)
    hopCount: Optional[int] = Field(0, ge=0, le=255)
    originChannel: Optional[str] = Field(None, max_length=32)
    gatewayDeviceId: Optional[str] = Field(None, max_length=128)
    relayDeviceId: Optional[str] = Field(None, max_length=128)
    meshAckAt: Optional[int] = None


class NodeStatus(BaseModel):
    deviceId: str = Field(..., min_length=1, max_length=128)
    displayName: str = Field(..., min_length=1, max_length=128)
    role: str = Field(..., min_length=1, max_length=64)
    batteryLevel: int = Field(..., ge=0, le=100)
    needsHelp: bool
    latitude: Optional[float] = Field(None, ge=-90.0, le=90.0, allow_inf_nan=False)
    longitude: Optional[float] = Field(None, ge=-180.0, le=180.0, allow_inf_nan=False)
    timestamp: int


def _sanitize_zero_fab_coords(lat: Optional[float], lon: Optional[float]) -> tuple[Optional[float], Optional[float]]:
    """Zero-Fabrication invariant: reject missing pair or (0.0, 0.0) Null Island placeholders."""
    if lat is None or lon is None:
        return None, None
    if lat == 0.0 and lon == 0.0:
        return None, None
    return lat, lon


def _upsert_device_presence(
    db,
    seen_devices: dict,
    device_id: Optional[str],
    role: str,
    caller_org: str,
    now_sec: int,
):
    """Ensure active or SOS-reporting devices appear in /api/v1/devices without un-revoking revoked devices."""
    if not device_id or device_id == "unspecified":
        return
    clean_id = device_id.strip()[:128]
    if not clean_id:
        return
    dev = seen_devices.get(clean_id) or db.query(DeviceModel).filter(DeviceModel.device_id == clean_id).first()
    if dev is None:
        dev = DeviceModel(
            id=f"dev_{uuid.uuid5(uuid.NAMESPACE_DNS, f'{caller_org}:{clean_id}').hex[:24]}",
            device_id=clean_id,
            public_key_pem="",
            role=role,
            organization_id=caller_org,
            status="ACTIVE",
            last_seen_at=now_sec,
            token_version=1,
            created_at=now_sec,
        )
        db.add(dev)
        seen_devices[clean_id] = dev
    elif (getattr(dev, "organization_id", "org-default") or "org-default") == caller_org:
        dev.last_seen_at = max(dev.last_seen_at or 0, now_sec)
        if not dev.role:
            dev.role = role
        seen_devices[clean_id] = dev


def _upsert_node_from_sos(
    db,
    seen_nodes: dict,
    device_id: Optional[str],
    display_name: str,
    role: str,
    caller_org: str,
    ts_sec: int,
    lat: Optional[float],
    lon: Optional[float],
    needs_help: bool,
):
    if not device_id or device_id == "unspecified":
        return
    clean_id = device_id.strip()[:128]
    if not clean_id:
        return
    node_entry = seen_nodes.get(clean_id) or db.query(NodeStatusModel).filter(NodeStatusModel.deviceId == clean_id).first()
    if node_entry is None:
        node_entry = NodeStatusModel(
            deviceId=clean_id,
            displayName=display_name[:128] or clean_id,
            role=role,
            batteryLevel=100,
            needsHelp=needs_help,
            latitude=lat,
            longitude=lon,
            timestamp=ts_sec,
            organization_id=caller_org,
        )
        db.add(node_entry)
        seen_nodes[clean_id] = node_entry
    elif node_entry.organization_id == caller_org:
        if display_name and display_name != clean_id:
            node_entry.displayName = display_name[:128]
        if needs_help:
            node_entry.needsHelp = True
        if lat is not None and lon is not None:
            node_entry.latitude = lat
            node_entry.longitude = lon
        node_entry.timestamp = max(node_entry.timestamp or 0, ts_sec)
        seen_nodes[clean_id] = node_entry


class LocationEventIn(BaseModel):
    eventId: str = Field(..., min_length=1, max_length=128)
    peerId: str = Field(..., min_length=1, max_length=128)
    latitude: float = Field(..., ge=-90.0, le=90.0, allow_inf_nan=False)
    longitude: float = Field(..., ge=-180.0, le=180.0, allow_inf_nan=False)
    accuracy: Optional[float] = Field(0.0, ge=0.0, allow_inf_nan=False)
    timestamp: int
    sequenceNumber: Optional[int] = Field(0, ge=0)
    signature: Optional[str] = Field("", max_length=2048)
    publicKey: Optional[str] = Field("", max_length=4096)
    syncStatus: Optional[int] = Field(0)


class AssignmentAckRequest(BaseModel):
    assignment_id: Optional[str] = None
    status: str = "ACCEPTED"
    notes: Optional[str] = None
    device_id: Optional[str] = None
    responder_id: Optional[str] = None


class SosAckRequest(BaseModel):
    recipient: str = Field(..., min_length=2, max_length=128)
    signature: str = Field(..., min_length=16)


class PushSubscribeRequest(BaseModel):
    channel: str = Field(..., pattern="^(fcm|webpush)$")
    token_or_endpoint: str = Field(..., min_length=8, max_length=2048)
    p256dh: Optional[str] = Field(None, max_length=512)
    auth_secret: Optional[str] = Field(None, max_length=256)


_SOS_STATUS_RANK = {
    "PENDING": 1,
    "SENT": 1,
    "ACTIVE": 1,
    "RELAYED": 1,
    "ACKNOWLEDGED": 2,
    "DELIVERED": 3,
    "RESOLVED": 4,
    "CLOSED": 4,
    "CANCELLED": 4,
    "EXPIRED": 4,
}
_FUTURE_TS_TOLERANCE_SEC = 3600
_ALLOWED_ASSIGNMENT_STATUSES = {"DISPATCHED", "ACCEPTED", "DECLINED", "EN_ROUTE", "ON_SCENE", "COMPLETED", "CANCELLED"}


def _sync_assignment_transition(
    db,
    asgn: AssignmentModel,
    target_status: str,
    caller_org: str,
    dev_id: Optional[str],
    strict_http: bool = False,
) -> bool:
    """Validate ownership and assignment state machine transitions before updating an assignment."""
    from app.services.dispatch_service import ALLOWED_ASSIGNMENT_TRANSITIONS

    if dev_id:
        responder = db.query(ResponderModel).filter(
            (ResponderModel.device_id == dev_id) | (ResponderModel.id == dev_id),
            ResponderModel.organization_id == caller_org,
        ).first()
        if (responder is not None and responder.id != asgn.responder_id) or (
            responder is None and asgn.responder_id != dev_id
        ):
            if strict_http:
                raise HTTPException(status_code=403, detail="Device not authorized for this assignment")
            return False

    if target_status not in _ALLOWED_ASSIGNMENT_STATUSES:
        if strict_http:
            raise HTTPException(status_code=400, detail=f"Invalid assignment status: {target_status}")
        return False

    current_status = (asgn.status or "").upper().strip()
    if target_status != current_status:
        valid_targets = set(ALLOWED_ASSIGNMENT_TRANSITIONS.get(current_status, set()))
        if not strict_http and current_status == "ACCEPTED":
            valid_targets.add("ON_SCENE")
        if target_status not in valid_targets:
            if strict_http:
                raise HTTPException(
                    status_code=status.HTTP_409_CONFLICT,
                    detail=f"Illegal assignment transition from '{current_status}' to '{target_status}'",
                )
            return False

    now = int(time.time())
    asgn.status = target_status
    if target_status in ("ACCEPTED", "DECLINED"):
        asgn.responded_at = now
    if target_status in ("COMPLETED", "CANCELLED"):
        asgn.completed_at = now

    resp = db.query(ResponderModel).filter(
        ResponderModel.id == asgn.responder_id,
        ResponderModel.organization_id == caller_org,
    ).first()
    if resp:
        if target_status in ("ACCEPTED", "EN_ROUTE"):
            resp.availability = "ASSIGNED"
        elif target_status == "ON_SCENE":
            resp.availability = "ACTIVE"
        elif target_status in ("COMPLETED", "DECLINED", "CANCELLED"):
            resp.availability = "AVAILABLE"
    return True


def _reject_sos_packet(db, p: SosPacket, caller_org: str, dev_id: str, reason: str) -> dict:
    """Record audit event and return per-packet non-synced receipt without mutating state."""
    record_audit_log(
        db=db,
        event_type="SOS_SYNC_REJECTED",
        actor_id=dev_id,
        organization_id=caller_org,
        target_type="incident",
        target_id=p.uuid,
        details={"reason": reason, "sender_id": p.senderId},
    )
    return {"uuid": p.uuid, "status": "REJECTED", "synced": False, "error": reason}


@router.post("/api/sync/sos")
@router.post("/api/v1/sync/sos")
async def sync_sos(
    packets: List[SosPacket],
    actor: AuthenticatedActor = Depends(verify_gateway_actor),
    x_device_id: Optional[str] = Header(None),
    x_organization_id: Optional[str] = Header(None),
    x_ack_assignment_ids: Optional[str] = Header(None),
    x_assignment_updates: Optional[str] = Header(None),
    device_id: Optional[str] = Query(None),
    organization_id: Optional[str] = Query(None),
    ack_assignment_ids: Optional[str] = Query(None),
    assignment_updates: Optional[str] = Query(None),
):
    if len(packets) > 500:
        raise HTTPException(status_code=400, detail="Batch exceeds maximum allowed size of 500 packets")

    caller_org = actor.organization_id
    if organization_id and organization_id.strip() != caller_org and actor.device_id:
        raise HTTPException(status_code=403, detail="Cross-tenant organization query spoofing rejected")
    dev_id = actor.device_id or x_device_id or device_id or "unspecified"
    explicit_dev_id = actor.device_id or x_device_id or device_id
    ingest_started = time.perf_counter()
    tracer = get_tracer("meshlink.gateway_sync")

    with ExitStack() as span_stack:
        ingest_span = span_stack.enter_context(
            tracer.start_as_current_span(
                "sos.ingest",
                attributes={
                    "sos.packet_count": len(packets),
                    "org.id": caller_org,
                    "gateway.device_id": dev_id,
                },
            )
        )
        db_ctx = get_db()
        db = db_ctx.__enter__()
        count = 0
        receipts = []
        try:
            enriched_packets = []
            seen_sos_uuids: dict = {}
            seen_inc_uuids: dict = {}
            seen_nodes: dict = {}
            seen_devices: dict = {}
            for p in packets:
                now_sec = int(time.time())
                ts_sec = p.timestamp // 1000 if p.timestamp > 10_000_000_000 else p.timestamp
                if p.timestamp <= 0 or ts_sec > now_sec + _FUTURE_TS_TOLERANCE_SEC:
                    receipts.append(_reject_sos_packet(db, p, caller_org, dev_id, "invalid_timestamp"))
                    continue

                sos_entry = seen_sos_uuids.get(p.uuid) or db.query(SosPacketModel).filter(SosPacketModel.uuid == p.uuid).first()
                inc = seen_inc_uuids.get(p.uuid) or db.query(IncidentModel).filter(IncidentModel.id == p.uuid).first()
                if (sos_entry is not None and sos_entry.organization_id != caller_org) or (
                    inc is not None and inc.organization_id != caller_org
                ):
                    receipts.append(_reject_sos_packet(db, p, caller_org, dev_id, "cross_tenant_conflict"))
                    continue

                if sos_entry is not None and sos_entry.senderId and p.senderId != sos_entry.senderId:
                    receipts.append(_reject_sos_packet(db, p, caller_org, dev_id, "sender_mismatch"))
                    continue

                lat, lon = _sanitize_zero_fab_coords(p.latitude, p.longitude)
                has_fix = bool(
                    lat is not None
                    and lon is not None
                    and (p.gpsFixAvailable if p.gpsFixAvailable is not None else True)
                )
                normalized_sender_name = (p.senderName or "").strip() or p.senderId or "Unknown Node"
                gw_id = p.gatewayDeviceId or (None if dev_id == "unspecified" else dev_id)
                relay_id = p.relayDeviceId or (gw_id if (p.hopCount or 0) > 0 and gw_id != p.senderId else None)
                origin_channel = p.originChannel or (
                    "MESH_RELAY"
                    if ((p.hopCount or 0) > 0 or relay_id is not None or (gw_id and gw_id != p.senderId))
                    else "DIRECT_CLOUD"
                )
                mesh_ack_ts = p.meshAckAt or (now_sec if p.status.upper() in ("ACKNOWLEDGED", "DELIVERED") else None)

                if not sos_entry:
                    sos_entry = SosPacketModel(
                        uuid=p.uuid,
                        senderId=p.senderId,
                        senderName=normalized_sender_name,
                        emergencyType=p.emergencyType,
                        severity=p.severity,
                        latitude=lat,
                        longitude=lon,
                        gpsFixAvailable=has_fix,
                        message=p.message,
                        timestamp=p.timestamp,
                        status=p.status,
                        hopCount=p.hopCount or 0,
                        originChannel=origin_channel,
                        gatewayDeviceId=gw_id,
                        relayDeviceId=relay_id,
                        meshAckAt=mesh_ack_ts,
                        organization_id=caller_org,
                    )
                    db.add(sos_entry)
                    seen_sos_uuids[p.uuid] = sos_entry
                else:
                    # Keep immutable senderId and enforce monotonic severity, status, hopCount
                    sos_entry.emergencyType = p.emergencyType
                    sos_entry.severity = max(sos_entry.severity or 0, p.severity)
                    if lat is not None and lon is not None:
                        sos_entry.latitude = lat
                        sos_entry.longitude = lon
                        sos_entry.gpsFixAvailable = has_fix
                    if _SOS_STATUS_RANK.get(p.status.upper(), 0) >= _SOS_STATUS_RANK.get((sos_entry.status or "").upper(), 0):
                        sos_entry.status = p.status
                    sos_entry.hopCount = max(sos_entry.hopCount or 0, p.hopCount or 0)
                    sos_entry.originChannel = sos_entry.originChannel or origin_channel
                    sos_entry.gatewayDeviceId = gw_id or sos_entry.gatewayDeviceId
                    sos_entry.relayDeviceId = relay_id or sos_entry.relayDeviceId
                    if mesh_ack_ts and not sos_entry.meshAckAt:
                        sos_entry.meshAckAt = mesh_ack_ts

                prio = max(1, min(5, (p.severity + 1) // 2)) if p.severity else 3
                if not inc:
                    inc = IncidentModel(
                        id=p.uuid,
                        title=f"SOS: {p.emergencyType} from {normalized_sender_name}",
                        description=p.message,
                        category=p.emergencyType.upper(),
                        priority=prio,
                        severity=p.severity,
                        status="REPORTED" if p.status.upper() in ("PENDING", "ACTIVE", "ACKNOWLEDGED", "DELIVERED", "SENT", "RELAYED", "FAILED", "RESPONDED") else p.status.upper(),
                        organization_id=caller_org,
                        source="MESH_SOS",
                        origin_channel=origin_channel,
                        gateway_device_id=gw_id,
                        relay_device_id=relay_id,
                        mesh_ack_at=mesh_ack_ts,
                        reporter_name=normalized_sender_name,
                        reporter_contact=p.senderId,
                        latitude=lat,
                        longitude=lon,
                        version=1,
                        created_at=ts_sec,
                        updated_at=now_sec,
                    )
                    db.add(inc)
                    seen_inc_uuids[p.uuid] = inc
                    db.add(
                        IncidentEventModel(
                            incident_id=p.uuid,
                            event_type="CLOUD_RECEIVED",
                            from_status=None,
                            to_status=inc.status,
                            actor_id=gw_id or p.senderId,
                            reason=f"Synced via {origin_channel}",
                            payload={"origin_channel": origin_channel, "gateway_device_id": gw_id, "relay_device_id": relay_id, "hop_count": p.hopCount or 0},
                            created_at=now_sec,
                        )
                    )
                    if mesh_ack_ts:
                        db.add(
                            IncidentEventModel(
                                incident_id=p.uuid,
                                event_type="MESH_ACK",
                                from_status="SENT",
                                to_status="MESH_ACK",
                                actor_id=relay_id or gw_id or p.senderId,
                                reason="Authenticated peer mesh ACK recorded",
                                payload={"mesh_ack_at": mesh_ack_ts},
                                created_at=mesh_ack_ts,
                            )
                        )
                    db.add(
                        OutboxEventModel(
                            event_id=f"evt_{uuid.uuid4().hex[:16]}",
                            aggregate_type="SOS",
                            aggregate_id=p.uuid,
                            aggregate_version=1,
                            event_type="sos.received",
                            organization_id=caller_org,
                            payload={
                                "uuid": p.uuid,
                                "senderId": p.senderId,
                                "senderName": normalized_sender_name,
                                "emergencyType": p.emergencyType,
                                "severity": p.severity,
                                "originChannel": origin_channel,
                                "gatewayDeviceId": gw_id,
                                "relayDeviceId": relay_id,
                                "hopCount": p.hopCount or 0,
                                "organization_id": caller_org,
                                "actor_id": gw_id or p.senderId,
                            },
                            created_at=now_sec,
                        )
                    )
                    record_audit_log(
                        db=db,
                        event_type="SOS_RECEIVED",
                        actor_id=gw_id or p.senderId,
                        organization_id=caller_org,
                        target_type="incident",
                        target_id=p.uuid,
                        details={"origin_channel": origin_channel, "severity": p.severity, "hop_count": p.hopCount or 0},
                    )
                else:
                    inc.updated_at = now_sec
                    inc.severity = max(inc.severity or 0, p.severity)
                    inc.priority = min(inc.priority or 5, prio)
                    if origin_channel and not inc.origin_channel:
                        inc.origin_channel = origin_channel
                    if gw_id:
                        inc.gateway_device_id = gw_id
                    if relay_id:
                        inc.relay_device_id = relay_id
                    if mesh_ack_ts and not inc.mesh_ack_at:
                        inc.mesh_ack_at = mesh_ack_ts
                    if lat is not None and lon is not None:
                        inc.latitude = lat
                        inc.longitude = lon

                dumped = p.model_dump()
                dumped["latitude"] = lat
                dumped["longitude"] = lon
                dumped["gpsFixAvailable"] = has_fix
                dumped["originChannel"] = origin_channel
                dumped["gatewayDeviceId"] = gw_id
                dumped["relayDeviceId"] = relay_id
                dumped["meshAckAt"] = mesh_ack_ts
                dumped["organization_id"] = caller_org
                enriched_packets.append(dumped)

                _upsert_device_presence(db, seen_devices, p.senderId, "field_node", caller_org, now_sec)
                _upsert_node_from_sos(
                    db=db,
                    seen_nodes=seen_nodes,
                    device_id=p.senderId,
                    display_name=normalized_sender_name,
                    role="field_node",
                    caller_org=caller_org,
                    ts_sec=ts_sec,
                    lat=lat,
                    lon=lon,
                    needs_help=p.status.upper() not in ("RESOLVED", "CLOSED", "CANCELLED", "EXPIRED"),
                )
                if gw_id and gw_id != p.senderId:
                    _upsert_device_presence(db, seen_devices, gw_id, "gateway", caller_org, now_sec)
                    _upsert_node_from_sos(
                        db=db,
                        seen_nodes=seen_nodes,
                        device_id=gw_id,
                        display_name=gw_id,
                        role="gateway",
                        caller_org=caller_org,
                        ts_sec=now_sec,
                        lat=None,
                        lon=None,
                        needs_help=False,
                    )

                count += 1
                logger.info("DEMO FLOW: SOS ingested from sender %s (UUID: %s, type: %s, severity: %s)", p.senderId, p.uuid, p.emergencyType, p.severity)
                matched_resp_asgn = (
                    db.query(AssignmentModel)
                    .filter(
                        AssignmentModel.incident_id == inc.id,
                        AssignmentModel.organization_id == caller_org,
                        AssignmentModel.status.in_(("ACCEPTED", "EN_ROUTE", "ON_SCENE", "COMPLETED")),
                    )
                    .order_by(AssignmentModel.offered_at.desc())
                    .first()
                )
                resp_ack_ts = None
                if matched_resp_asgn is not None:
                    resp_ack_ts = matched_resp_asgn.responded_at or inc.updated_at or now_sec
                elif (inc.status or "").upper() in ("DISPATCHED", "ON_SCENE", "RESOLVED", "CLOSED"):
                    resp_ack_ts = inc.updated_at or now_sec
                receipt_item = {
                    "uuid": p.uuid,
                    "status": "ACKNOWLEDGED",
                    "synced": True,
                }
                if resp_ack_ts is not None:
                    receipt_item["incident_status"] = inc.status
                    receipt_item["responder_ack_at"] = resp_ack_ts
                receipts.append(receipt_item)

            raw_updates = x_assignment_updates or assignment_updates or x_ack_assignment_ids or ack_assignment_ids
            if raw_updates:
                update_items = [i.strip() for i in raw_updates.split(",") if i.strip()]
                for item in update_items:
                    if ":" in item:
                        ack_id, target_status = item.split(":", 1)
                        target_status = target_status.upper().strip()
                    else:
                        ack_id, target_status = item, "ACCEPTED"

                    asgn = db.query(AssignmentModel).filter(
                        AssignmentModel.id == ack_id,
                        AssignmentModel.organization_id == caller_org,
                    ).first()
                    if asgn:
                        _sync_assignment_transition(db, asgn, target_status, caller_org, explicit_dev_id, strict_http=False)

            relevant_ids = set()
            if x_device_id:
                relevant_ids.add(x_device_id)
            if device_id:
                relevant_ids.add(device_id)
            for p in packets:
                if p.senderId:
                    relevant_ids.add(p.senderId)

            downlink_list = []
            if relevant_ids:
                responders = db.query(ResponderModel).filter(
                    ResponderModel.organization_id == caller_org,
                    (ResponderModel.device_id.in_(relevant_ids)) | (ResponderModel.id.in_(relevant_ids)),
                ).all()
                target_resp_ids = {r.id for r in responders}.union(relevant_ids)
                pending_asgns = (
                    db.query(AssignmentModel)
                    .filter(
                        AssignmentModel.organization_id == caller_org,
                        AssignmentModel.status == "DISPATCHED",
                        AssignmentModel.responder_id.in_(target_resp_ids),
                    )
                    .order_by(AssignmentModel.offered_at.desc())
                    .limit(50)
                    .all()
                )
                for a in pending_asgns:
                    inc = db.query(IncidentModel).filter(
                        IncidentModel.id == a.incident_id,
                        IncidentModel.organization_id == caller_org,
                    ).first()
                    downlink_list.append({
                        "id": a.id,
                        "incident_id": a.incident_id,
                        "responder_id": a.responder_id,
                        "status": a.status,
                        "role": "LEAD",
                        "notes": inc.title if inc else "Emergency Dispatch",
                        "description": inc.description if inc else "",
                        "latitude": inc.latitude if inc else None,
                        "longitude": inc.longitude if inc else None,
                        "severity": inc.severity if inc else 5,
                        "priority": inc.priority if inc else 3,
                        "offered_at": a.offered_at,
                    })

            sos_acks = []
            if relevant_ids:
                reported_incs = (
                    db.query(IncidentModel)
                    .filter(
                        IncidentModel.organization_id == caller_org,
                        IncidentModel.source == "MESH_SOS",
                        (IncidentModel.reporter_contact.in_(relevant_ids)) | (IncidentModel.gateway_device_id.in_(relevant_ids)),
                    )
                    .order_by(IncidentModel.updated_at.desc())
                    .limit(50)
                    .all()
                )
                for rinc in reported_incs:
                    ack_asgn = (
                        db.query(AssignmentModel)
                        .filter(
                            AssignmentModel.incident_id == rinc.id,
                            AssignmentModel.organization_id == caller_org,
                            AssignmentModel.status.in_(("ACCEPTED", "EN_ROUTE", "ON_SCENE", "COMPLETED")),
                        )
                        .order_by(AssignmentModel.offered_at.desc())
                        .first()
                    )
                    if ack_asgn is not None or (rinc.status or "").upper() in ("DISPATCHED", "ON_SCENE", "RESOLVED", "CLOSED"):
                        ack_ts = (
                            (ack_asgn.responded_at if ack_asgn is not None else None)
                            or rinc.updated_at
                            or now_sec
                        )
                        sos_acks.append({
                            "uuid": rinc.id,
                            "incident_status": rinc.status,
                            "responder_status": ack_asgn.status if ack_asgn is not None else rinc.status,
                            "responder_ack_at": ack_ts,
                        })

            db.commit()
        except Exception as e:
            db.rollback()
            metrics_registry.record_sos_ingest(time.perf_counter() - ingest_started, outcome="error")
            ingest_span.record_exception(e)
            ingest_span.set_status(Status(StatusCode.ERROR, str(e)))
            record_system_error("sync_sos", str(e))
            logger.error("Failed to sync SOS packets: %s", str(e))
            raise HTTPException(status_code=500, detail="Database insertion error") from e
        finally:
            db_ctx.__exit__(None, None, None)

        ws_subscribers = len(alert_manager.active_connections)
        for ep in enriched_packets:
            await alert_manager.broadcast_sos(ep)
            if ws_subscribers == 0 or (ep.get("severity") and ep["severity"] >= 4):
                await push_fallback_service.dispatch_push_fallback(ep)

        with get_db() as outbox_db:
            process_outbox_batch(outbox_db)

        rejected_count = sum(1 for r in receipts if not r.get("synced"))
        ingest_span.set_attribute("sos.accepted_count", count)
        ingest_span.set_attribute("sos.rejected_count", rejected_count)
        metrics_registry.record_sos_ingest(
            time.perf_counter() - ingest_started,
            outcome="success",
            accepted=count,
            rejected=rejected_count,
        )

        return {"status": "success", "synced_count": count, "receipts": receipts, "downlinks": downlink_list, "sos_acks": sos_acks}


@router.post("/api/v1/sync/assignments/{assignment_id}/ack")
@router.post("/api/sync/assignments/{assignment_id}/ack")
@router.post("/api/v1/sync/assignments/{assignment_id}/status")
@router.post("/api/sync/assignments/{assignment_id}/status")
def ack_downlink_assignment(
    assignment_id: str,
    req: Optional[AssignmentAckRequest] = None,
    x_device_id: Optional[str] = Header(None),
    x_organization_id: Optional[str] = Header(None),
    actor: AuthenticatedActor = Depends(verify_gateway_actor),
):
    with get_db() as db:
        asgn = db.query(AssignmentModel).filter(AssignmentModel.id == assignment_id).first()
        if not asgn or asgn.organization_id != actor.organization_id:
            raise HTTPException(status_code=404, detail="Assignment not found")

        caller_org = actor.organization_id
        dev_id = actor.device_id or x_device_id or (req.device_id if req else None)
        new_status = req.status.upper().strip() if req and req.status else "ACCEPTED"
        _sync_assignment_transition(db, asgn, new_status, caller_org, dev_id, strict_http=True)

        resp = db.query(ResponderModel).filter(
            ResponderModel.id == asgn.responder_id,
            ResponderModel.organization_id == caller_org,
        ).first()
        db.commit()
        return {
            "status": "success",
            "assignment_id": asgn.id,
            "assignment_status": asgn.status,
            "responder_availability": resp.availability if resp else None,
        }


@router.post("/api/sync/nodes")
@router.post("/api/v1/sync/nodes")
async def sync_nodes(nodes: List[NodeStatus], actor: AuthenticatedActor = Depends(verify_gateway_actor)):
    if len(nodes) > 1000:
        raise HTTPException(status_code=400, detail="Batch exceeds maximum allowed size of 1000 nodes")
    caller_org = actor.organization_id
    now_sec = int(time.time())
    with get_db() as db:
        count = 0
        try:
            seen_nodes: dict = {}
            seen_devices: dict = {}
            for n in nodes:
                lat, lon = _sanitize_zero_fab_coords(n.latitude, n.longitude)
                ts_sec = n.timestamp // 1000 if n.timestamp > 10_000_000_000 else n.timestamp
                node_entry = seen_nodes.get(n.deviceId) or db.query(NodeStatusModel).filter(NodeStatusModel.deviceId == n.deviceId).first()
                if node_entry and node_entry.organization_id != caller_org:
                    raise HTTPException(status_code=403, detail="Cross-tenant node update rejected")
                if not node_entry:
                    node_entry = NodeStatusModel(
                        deviceId=n.deviceId,
                        displayName=n.displayName,
                        role=n.role,
                        batteryLevel=n.batteryLevel,
                        needsHelp=n.needsHelp,
                        latitude=lat,
                        longitude=lon,
                        timestamp=ts_sec,
                        organization_id=caller_org,
                    )
                    db.add(node_entry)
                else:
                    node_entry.displayName = n.displayName
                    node_entry.role = n.role
                    node_entry.batteryLevel = n.batteryLevel
                    node_entry.needsHelp = n.needsHelp
                    node_entry.latitude = lat
                    node_entry.longitude = lon
                    node_entry.timestamp = ts_sec
                seen_nodes[n.deviceId] = node_entry
                _upsert_device_presence(db, seen_devices, n.deviceId, n.role or "field_node", caller_org, now_sec)
                count += 1
            if actor.device_id:
                _upsert_device_presence(db, seen_devices, actor.device_id, "gateway", caller_org, now_sec)
            db.commit()
        except HTTPException:
            db.rollback()
            raise
        except Exception as e:
            db.rollback()
            logger.error("Failed to sync nodes: %s", str(e))
            raise HTTPException(status_code=500, detail="Database insertion error") from e
    if count > 0:
        await alert_manager.broadcast_event(
            {
                "type": "event",
                "aggregate_type": "NODE",
                "event_type": "NODE_SYNCED",
                "organization_id": caller_org,
                "synced_count": count,
            }
        )
    return {"status": "success", "synced_count": count}


@router.post("/api/v1/sync/location")
@router.post("/api/sync/location")
def sync_location_events(
    events: List[LocationEventIn],
    x_organization_id: Optional[str] = Header(None),
    actor: AuthenticatedActor = Depends(verify_gateway_actor),
):
    if len(events) > 5000:
        raise HTTPException(status_code=400, detail="Batch exceeds maximum allowed size of 5000 location events")
    caller_org = actor.organization_id
    with get_db() as db:
        count = 0
        try:
            seen_events: dict = {}
            for ev in events:
                existing = seen_events.get(ev.eventId) or db.query(LocationEventModel).filter(LocationEventModel.event_id == ev.eventId).first()
                if existing and existing.organization_id != caller_org:
                    raise HTTPException(status_code=403, detail="Cross-tenant location event update rejected")
                if not existing:
                    existing = LocationEventModel(
                        event_id=ev.eventId,
                        peer_id=ev.peerId,
                        latitude=ev.latitude,
                        longitude=ev.longitude,
                        accuracy=ev.accuracy or 0.0,
                        timestamp=ev.timestamp,
                        sequence_number=ev.sequenceNumber or 0,
                        signature=ev.signature or "",
                        public_key=ev.publicKey or "",
                        sync_status=1,
                        organization_id=caller_org,
                    )
                    db.add(existing)
                else:
                    existing.latitude = ev.latitude
                    existing.longitude = ev.longitude
                    existing.accuracy = ev.accuracy or 0.0
                    existing.timestamp = ev.timestamp
                seen_events[ev.eventId] = existing

                responder = db.query(ResponderModel).filter(
                    ResponderModel.organization_id == caller_org,
                    (ResponderModel.device_id == ev.peerId) | (ResponderModel.id == ev.peerId),
                ).first()
                if responder:
                    responder.last_latitude = ev.latitude
                    responder.last_longitude = ev.longitude
                    responder.location_accuracy_m = ev.accuracy or 0.0
                    responder.last_location_at = ev.timestamp
                count += 1
            db.commit()
        except HTTPException:
            db.rollback()
            raise
        except Exception as e:
            db.rollback()
            logger.error("Failed to sync location events: %s", str(e))
            raise HTTPException(status_code=500, detail="Database insertion error") from e
    return {"success": True, "uploadedCount": count}


@router.get("/api/v1/sync/location")
@router.get("/api/sync/location")
def fetch_location_events(
    sinceTimestamp: Optional[int] = Query(0),
    limit: int = Query(500, ge=1, le=5000),
    x_organization_id: Optional[str] = Header(None),
    actor: AuthenticatedActor = Depends(verify_gateway_actor),
):
    caller_org = actor.organization_id
    with get_db() as db:
        query = db.query(LocationEventModel).filter(LocationEventModel.organization_id == caller_org)
        if sinceTimestamp and sinceTimestamp > 0:
            query = query.filter(LocationEventModel.timestamp > sinceTimestamp)
        records = query.order_by(LocationEventModel.timestamp.asc()).limit(limit).all()
        return [
            {
                "eventId": r.event_id,
                "peerId": r.peer_id,
                "latitude": r.latitude,
                "longitude": r.longitude,
                "accuracy": r.accuracy,
                "timestamp": r.timestamp,
                "sequenceNumber": r.sequence_number,
                "signature": r.signature,
                "publicKey": r.public_key,
                "syncStatus": 1,
            }
            for r in records
        ]


@router.get("/api/sos")
def get_sos(
    limit: int = Query(100, ge=1, le=1000),
    severity_min: Optional[int] = Query(None, ge=1, le=10),
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_READ)),
):
    caller_org = actor.organization_id
    with get_db() as db:
        query = db.query(SosPacketModel).filter(SosPacketModel.organization_id == caller_org)
        if severity_min is not None:
            query = query.filter(SosPacketModel.severity >= severity_min)
        rows = query.order_by(SosPacketModel.timestamp.desc()).limit(limit).all()
        return [
            {
                "uuid": r.uuid,
                "senderId": r.senderId,
                "senderName": r.senderName,
                "emergencyType": r.emergencyType,
                "severity": r.severity,
                "latitude": r.latitude,
                "longitude": r.longitude,
                "gpsFixAvailable": bool(r.gpsFixAvailable) if r.gpsFixAvailable is not None else True,
                "message": r.message,
                "timestamp": r.timestamp,
                "status": r.status,
                "hopCount": r.hopCount or 0,
                "originChannel": r.originChannel or ("MESH_RELAY" if (r.hopCount or 0) > 0 else "DIRECT_CLOUD"),
                "gatewayDeviceId": r.gatewayDeviceId,
                "relayDeviceId": r.relayDeviceId,
                "meshAckAt": r.meshAckAt,
            }
            for r in rows
        ]


@router.get("/api/nodes")
def get_nodes(
    limit: int = Query(200, ge=1, le=1000),
    actor: AuthenticatedActor = Depends(require_permission(Permission.RESPONDER_READ)),
):
    caller_org = actor.organization_id
    with get_db() as db:
        rows = (
            db.query(NodeStatusModel)
            .filter(NodeStatusModel.organization_id == caller_org)
            .order_by(NodeStatusModel.timestamp.desc())
            .limit(limit)
            .all()
        )
        return [
            {
                "deviceId": r.deviceId,
                "displayName": r.displayName,
                "role": r.role,
                "batteryLevel": r.batteryLevel,
                "needsHelp": bool(r.needsHelp),
                "latitude": r.latitude,
                "longitude": r.longitude,
                "timestamp": r.timestamp,
            }
            for r in rows
        ]


def _assert_sos_tenant_access(sos_id: str, actor_org: str) -> bool:
    with get_db() as db:
        sos_row = db.query(SosPacketModel).filter(SosPacketModel.uuid == sos_id).first()
        if sos_row is not None and sos_row.organization_id != actor_org:
            raise HTTPException(status_code=404, detail="SOS delivery record not found")
        return sos_row is not None


@router.post("/api/v1/sos/{sos_id}/ack")
def acknowledge_sos_delivery(
    sos_id: str,
    req: SosAckRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_TRIAGE)),
):
    caller_org = actor.organization_id
    sos_exists = _assert_sos_tenant_access(sos_id, caller_org)
    existing_rec = push_fallback_service.get_delivery_record(sos_id, organization_id=caller_org)
    if not sos_exists and existing_rec is None:
        raise HTTPException(status_code=404, detail="SOS packet or delivery record not found")
    try:
        record = push_fallback_service.process_authenticated_ack(
            message_id=sos_id,
            recipient=req.recipient,
            ack_signature=req.signature,
            organization_id=caller_org,
        )
    except ValueError as e:
        raise HTTPException(status_code=400, detail=str(e)) from e
    return {
        "status": "success",
        "message_id": sos_id,
        "delivery_status": record.status if record else "NOT_FOUND",
        "delivered": push_fallback_service.is_delivered(sos_id, organization_id=caller_org),
    }


@router.post("/api/v1/push/subscribe")
def subscribe_push_notifications(
    req: PushSubscribeRequest,
    actor: AuthenticatedActor = Depends(verify_gateway_actor),
):
    with get_db() as db:
        try:
            sub = push_fallback_service.subscribe_target(
                db=db,
                actor_id=actor.actor_id,
                organization_id=actor.organization_id,
                channel=req.channel,
                token_or_endpoint=req.token_or_endpoint,
                p256dh=req.p256dh,
                auth_secret=req.auth_secret,
            )
        except PermissionError as e:
            raise HTTPException(status_code=403, detail=str(e)) from e
        except ValueError as e:
            raise HTTPException(status_code=400, detail=str(e)) from e
        return {"status": "subscribed", "id": sub.id, "channel": sub.channel}


@router.post("/api/v1/push/web-subscribe")
def subscribe_web_push_operator(
    req: PushSubscribeRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_READ)),
):
    caller_org = actor.organization_id
    with get_db() as db:
        try:
            sub = push_fallback_service.subscribe_target(
                db=db,
                actor_id=actor.actor_id,
                organization_id=caller_org,
                channel=req.channel,
                token_or_endpoint=req.token_or_endpoint,
                p256dh=req.p256dh,
                auth_secret=req.auth_secret,
            )
        except PermissionError as e:
            raise HTTPException(status_code=403, detail=str(e)) from e
        except ValueError as e:
            raise HTTPException(status_code=400, detail=str(e)) from e
        return {"status": "subscribed", "id": sub.id, "channel": sub.channel}


@router.get("/api/v1/sos/{sos_id}/delivery-status")
def get_sos_delivery_status(
    sos_id: str,
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_READ)),
):
    caller_org = actor.organization_id
    _assert_sos_tenant_access(sos_id, caller_org)
    record = push_fallback_service.get_delivery_record(sos_id, organization_id=caller_org)
    if not record:
        raise HTTPException(status_code=404, detail="SOS delivery record not found")
    return {
        "message_id": sos_id,
        "channel": record.channel,
        "status": record.status,
        "delivered": push_fallback_service.is_delivered(sos_id, organization_id=caller_org),
        "acknowledged_at": record.acknowledged_at,
        "attempts": record.attempt_count,
    }
