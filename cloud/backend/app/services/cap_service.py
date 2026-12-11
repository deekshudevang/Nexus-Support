"""OASIS Common Alerting Protocol (CAP) 1.2 export, import, and offline XSD validation."""

from __future__ import annotations

from datetime import datetime, timezone
from pathlib import Path
import re
from typing import Any, Dict, Iterable, Optional, Tuple
import uuid
import xml.etree.ElementTree as StdET

from defusedxml import ElementTree as DefusedET
from defusedxml.common import DefusedXmlException
from sqlalchemy.orm import Session
import xmlschema

from app.core.rbac import AuthenticatedActor
from app.models.incident import IncidentModel
from app.models.incident_event import IncidentEventModel
from app.models.outbox_event import OutboxEventModel
from app.services.audit_service import record_audit_log
from app.services.outbox_publisher import process_outbox_batch

CAP_NAMESPACE = "urn:oasis:names:tc:emergency:cap:1.2"
CAP_SCHEMA_PATH = Path(__file__).resolve().parent.parent / "schemas" / "cap-v1.2.xsd"
CAP_XML_SCHEMA = xmlschema.XMLSchema(str(CAP_SCHEMA_PATH), defuse="always")

MAX_CAP_XML_BYTES = 512 * 1024
_FORBIDDEN_DTD_RE = re.compile(r"<!\s*(DOCTYPE|ENTITY)\b", re.IGNORECASE)

_CATEGORY_TO_CAP = {
    "MEDICAL": "Health",
    "HEALTH": "Health",
    "RESCUE": "Rescue",
    "SAR": "Rescue",
    "FIRE": "Fire",
    "FLOOD": "Met",
    "WEATHER": "Met",
    "EARTHQUAKE": "Geo",
    "LANDSLIDE": "Geo",
    "GEO": "Geo",
    "SECURITY": "Security",
    "INFRASTRUCTURE": "Infra",
    "INFRA": "Infra",
    "TRANSPORT": "Transport",
    "HAZMAT": "CBRNE",
    "CBRNE": "CBRNE",
    "ENV": "Env",
    "SAFETY": "Safety",
}

_CAP_TO_CATEGORY = {
    "Health": "MEDICAL",
    "Rescue": "RESCUE",
    "Fire": "FIRE",
    "Met": "FLOOD",
    "Geo": "EARTHQUAKE",
    "Security": "SECURITY",
    "Infra": "INFRASTRUCTURE",
    "Transport": "TRANSPORT",
    "CBRNE": "HAZMAT",
    "Env": "ENV",
    "Safety": "SAFETY",
    "Other": "OTHER",
}

_CAP_SEVERITY_TO_INT = {
    "Extreme": 5,
    "Severe": 4,
    "Moderate": 3,
    "Minor": 2,
    "Unknown": 3,
}


def _valid_coords(lat: Optional[float], lon: Optional[float]) -> Optional[Tuple[float, float]]:
    if lat is None or lon is None:
        return None
    f_lat = float(lat)
    f_lon = float(lon)
    if not (-90.0 <= f_lat <= 90.0 and -180.0 <= f_lon <= 180.0):
        return None
    if f_lat == 0.0 and f_lon == 0.0:
        return None
    return f_lat, f_lon


def _iso_utc(epoch_sec: Optional[int]) -> str:
    ts = int(epoch_sec or datetime.now(timezone.utc).timestamp())
    return datetime.fromtimestamp(ts, tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def _cap_severity_and_urgency(severity: Optional[int]) -> Tuple[str, str, str]:
    sev = int(severity or 3)
    if sev >= 5:
        return "Extreme", "Immediate", "Observed"
    if sev == 4:
        return "Severe", "Immediate", "Observed"
    if sev == 3:
        return "Moderate", "Expected", "Likely"
    return "Minor", "Future", "Possible"


def _build_alert_element(incident: IncidentModel) -> StdET.Element:
    StdET.register_namespace("", CAP_NAMESPACE)
    alert_el = StdET.Element(f"{{{CAP_NAMESPACE}}}alert")

    def _sub(parent: StdET.Element, tag: str, text: Optional[str] = None) -> StdET.Element:
        el = StdET.SubElement(parent, f"{{{CAP_NAMESPACE}}}{tag}")
        if text is not None:
            el.text = text
        return el

    _sub(alert_el, "identifier", str(incident.id))
    _sub(alert_el, "sender", f"nexus-support@{incident.organization_id or 'org-default'}")
    _sub(alert_el, "sent", _iso_utc(incident.created_at))

    st_upper = (incident.status or "REPORTED").upper()
    msg_type = "Cancel" if st_upper == "CANCELLED" else ("Update" if (incident.version or 1) > 1 else "Alert")
    _sub(alert_el, "status", "Actual")
    _sub(alert_el, "msgType", msg_type)
    _sub(alert_el, "source", incident.source or "NEXUS_SUPPORT")
    _sub(alert_el, "scope", "Restricted")

    info_el = _sub(alert_el, "info")
    _sub(info_el, "language", "en-US")
    cat_key = (incident.category or "OTHER").upper().strip()
    _sub(info_el, "category", _CATEGORY_TO_CAP.get(cat_key, "Other"))
    _sub(info_el, "event", f"{cat_key} Emergency")

    cap_sev, cap_urg, cap_cert = _cap_severity_and_urgency(incident.severity)
    _sub(info_el, "urgency", cap_urg)
    _sub(info_el, "severity", cap_sev)
    _sub(info_el, "certainty", cap_cert)
    if incident.reporter_name:
        _sub(info_el, "senderName", incident.reporter_name)
    _sub(info_el, "headline", (incident.title or f"{cat_key} Alert")[:160])
    if incident.description:
        _sub(info_el, "description", incident.description)

    coords = _valid_coords(incident.latitude, incident.longitude)
    area_el = _sub(info_el, "area")
    if coords is not None:
        lat, lon = coords
        _sub(area_el, "areaDesc", incident.location_description or f"Coordinates {lat:.4f}, {lon:.4f}")
        _sub(area_el, "circle", f"{lat:.6f},{lon:.6f} 0.5")
    else:
        _sub(area_el, "areaDesc", incident.location_description or "Location unavailable")

    return alert_el


def incident_to_cap_xml(incident: IncidentModel) -> str:
    """Serialize a single IncidentModel into XSD-validated OASIS CAP 1.2 XML."""
    alert_el = _build_alert_element(incident)
    xml_text = '<?xml version="1.0" encoding="UTF-8"?>\n' + StdET.tostring(alert_el, encoding="unicode")
    CAP_XML_SCHEMA.validate(xml_text)
    return xml_text


def incidents_to_cap_bundle_xml(incidents: Iterable[IncidentModel]) -> str:
    """Serialize tenant incidents into an XSD-validated CAP 1.2 <capBundle>."""
    StdET.register_namespace("", CAP_NAMESPACE)
    bundle_el = StdET.Element(f"{{{CAP_NAMESPACE}}}capBundle")
    for inc in incidents:
        bundle_el.append(_build_alert_element(inc))
    xml_text = '<?xml version="1.0" encoding="UTF-8"?>\n' + StdET.tostring(bundle_el, encoding="unicode")
    CAP_XML_SCHEMA.validate(xml_text)
    return xml_text


def _parse_area_coords(info_el: StdET.Element) -> Tuple[Optional[float], Optional[float]]:
    ns = f"{{{CAP_NAMESPACE}}}"
    for area in info_el.findall(f"{ns}area"):
        circle_el = area.find(f"{ns}circle")
        if circle_el is not None and circle_el.text:
            coord_part = circle_el.text.strip().split()[0]
            if "," in coord_part:
                lat_s, lon_s = coord_part.split(",", 1)
                coords = _valid_coords(float(lat_s), float(lon_s))
                if coords is not None:
                    return coords
        poly_el = area.find(f"{ns}polygon")
        if poly_el is not None and poly_el.text:
            pts: list[Tuple[float, float]] = []
            for token in poly_el.text.strip().split():
                if "," in token:
                    lat_s, lon_s = token.split(",", 1)
                    coords = _valid_coords(float(lat_s), float(lon_s))
                    if coords is not None:
                        pts.append(coords)
            if pts:
                return (
                    round(sum(p[0] for p in pts) / len(pts), 6),
                    round(sum(p[1] for p in pts) / len(pts), 6),
                )
    return None, None


def parse_and_validate_cap_xml(raw_xml: str | bytes) -> Dict[str, Any]:
    """Parse raw CAP 1.2 XML safely (XXE-hardened) and validate strictly against cap-v1.2.xsd."""
    if isinstance(raw_xml, bytes):
        if len(raw_xml) > MAX_CAP_XML_BYTES:
            raise ValueError("CAP XML payload exceeds 512 KiB size limit")
        xml_str = raw_xml.decode("utf-8")
    else:
        xml_str = str(raw_xml)
        if len(xml_str.encode("utf-8")) > MAX_CAP_XML_BYTES:
            raise ValueError("CAP XML payload exceeds 512 KiB size limit")

    if not xml_str.strip():
        raise ValueError("Empty CAP XML payload")

    if _FORBIDDEN_DTD_RE.search(xml_str):
        raise ValueError("Forbidden DTD/ENTITY declaration rejected")

    try:
        root = DefusedET.fromstring(
            xml_str.encode("utf-8"),
            forbid_dtd=True,
            forbid_entities=True,
            forbid_external=True,
        )
    except (DefusedXmlException, StdET.ParseError) as exc:
        raise ValueError(f"Unsafe or malformed XML: {exc}") from exc

    if root.tag != f"{{{CAP_NAMESPACE}}}alert":
        raise ValueError(f"Expected root element {{{CAP_NAMESPACE}}}alert, got {root.tag}")

    try:
        CAP_XML_SCHEMA.validate(root)
    except Exception as exc:
        raise ValueError(f"CAP 1.2 XSD validation failed: {exc}") from exc

    ns = f"{{{CAP_NAMESPACE}}}"
    identifier = (root.findtext(f"{ns}identifier") or "").strip()
    sender = (root.findtext(f"{ns}sender") or "").strip()
    sent_raw = (root.findtext(f"{ns}sent") or "").strip()
    msg_type = (root.findtext(f"{ns}msgType") or "Alert").strip()

    created_at = int(datetime.now(timezone.utc).timestamp())
    if sent_raw:
        try:
            created_at = int(datetime.fromisoformat(sent_raw.replace("Z", "+00:00")).timestamp())
        except ValueError:
            pass

    info_el = root.find(f"{ns}info")
    if info_el is None:
        raise ValueError("CAP <alert> must contain at least one <info> block for incident import")

    cap_cat = (info_el.findtext(f"{ns}category") or "Other").strip()
    event_name = (info_el.findtext(f"{ns}event") or "CAP Alert").strip()
    headline = (info_el.findtext(f"{ns}headline") or event_name).strip()
    description = (info_el.findtext(f"{ns}description") or headline or event_name).strip()
    sender_name = (info_el.findtext(f"{ns}senderName") or sender or "CAP External Feed").strip()
    cap_severity = (info_el.findtext(f"{ns}severity") or "Moderate").strip()
    area_desc = (info_el.findtext(f"{ns}area/{ns}areaDesc") or "").strip() or None
    lat, lon = _parse_area_coords(info_el)

    sev_int = _CAP_SEVERITY_TO_INT.get(cap_severity, 3)
    priority = 1 if sev_int >= 5 else (2 if sev_int == 4 else 3)

    return {
        "identifier": identifier,
        "sender": sender,
        "sender_name": sender_name[:128],
        "msg_type": msg_type,
        "created_at": created_at,
        "category": _CAP_TO_CATEGORY.get(cap_cat, "OTHER"),
        "title": headline[:256],
        "description": description[:4096],
        "severity": sev_int,
        "priority": priority,
        "latitude": lat,
        "longitude": lon,
        "location_description": area_desc,
    }


def import_cap_xml(db: Session, raw_xml: str | bytes, actor: AuthenticatedActor) -> Tuple[IncidentModel, bool]:
    """Validate and idempotently import a CAP 1.2 <alert> scoped to the caller's organization."""
    parsed = parse_and_validate_cap_xml(raw_xml)
    org_id = actor.organization_id
    cap_identifier = parsed["identifier"]
    det_id = f"cap_{uuid.uuid5(uuid.NAMESPACE_URL, f'{org_id}:{cap_identifier}').hex[:20]}"

    existing = (
        db.query(IncidentModel)
        .filter(IncidentModel.id == det_id, IncidentModel.organization_id == org_id)
        .first()
    )
    if existing is not None:
        return existing, True

    now_sec = int(datetime.now(timezone.utc).timestamp())
    status_val = "CANCELLED" if parsed["msg_type"] == "Cancel" else "REPORTED"
    inc = IncidentModel(
        id=det_id,
        title=parsed["title"],
        description=parsed["description"],
        category=parsed["category"],
        priority=parsed["priority"],
        severity=parsed["severity"],
        status=status_val,
        organization_id=org_id,
        source="CAP_1_2",
        origin_channel="CAP_IMPORT",
        reporter_name=parsed["sender_name"],
        reporter_contact=parsed["identifier"][:128],
        latitude=parsed["latitude"],
        longitude=parsed["longitude"],
        location_description=parsed["location_description"],
        version=1,
        created_at=parsed["created_at"],
        updated_at=now_sec,
    )
    db.add(inc)
    db.add(
        IncidentEventModel(
            incident_id=inc.id,
            event_type="CAP_IMPORTED",
            from_status=None,
            to_status=inc.status,
            actor_id=actor.actor_id,
            reason=f"Imported CAP 1.2 identifier={parsed['identifier']}",
            payload={"cap_identifier": parsed["identifier"], "sender": parsed["sender"]},
            created_at=now_sec,
        )
    )
    db.add(
        OutboxEventModel(
            event_id=f"evt_{uuid.uuid4().hex[:16]}",
            aggregate_type="INCIDENT",
            aggregate_id=inc.id,
            aggregate_version=1,
            event_type="incident.created",
            organization_id=org_id,
            payload={
                "incident_id": inc.id,
                "category": inc.category,
                "severity": inc.severity,
                "source": "CAP_1_2",
                "organization_id": org_id,
                "actor_id": actor.actor_id,
            },
            created_at=now_sec,
        )
    )
    record_audit_log(
        db=db,
        event_type="CAP_IMPORTED",
        actor_id=actor.actor_id,
        organization_id=org_id,
        target_type="incident",
        target_id=inc.id,
        details={"cap_identifier": parsed["identifier"], "category": inc.category, "severity": inc.severity},
    )
    db.commit()
    db.refresh(inc)
    process_outbox_batch(db)
    return inc, False
