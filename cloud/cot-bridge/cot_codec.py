"""Cursor-on-Target (CoT 2.0) XML codec with offline XSD validation and XXE protection."""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
import math
from pathlib import Path
import re
from typing import Any, Dict, Mapping
import xml.etree.ElementTree as StdET

from defusedxml import ElementTree as DefusedET
from defusedxml.common import DefusedXmlException
import xmlschema

COT_SCHEMA_PATH = Path(__file__).resolve().parent / "schemas" / "cot-event.xsd"
COT_XML_SCHEMA = xmlschema.XMLSchema(str(COT_SCHEMA_PATH), defuse="always")

MAX_COT_XML_BYTES = 256 * 1024
_FORBIDDEN_DTD_RE = re.compile(r"<!\s*(DOCTYPE|ENTITY)\b", re.IGNORECASE)

_CATEGORY_TO_COT = {
    "MEDICAL": "b-r-f-h-c",
    "HEALTH": "b-r-f-h-c",
    "FIRE": "b-a-o-can",
    "RESCUE": "a-u-G-U-C-R",
    "SAR": "a-u-G-U-C-R",
    "FLOOD": "b-m-p-w-f",
    "WEATHER": "b-m-p-w",
    "EARTHQUAKE": "b-m-p-g-e",
    "SECURITY": "a-u-G",
    "INFRASTRUCTURE": "b-m-p-i",
    "HAZMAT": "b-a-o-cb",
}

_COT_TO_CATEGORY = {
    "b-r-f-h-c": "MEDICAL",
    "b-a-o-can": "FIRE",
    "a-u-G-U-C-R": "RESCUE",
    "b-m-p-w-f": "FLOOD",
    "b-m-p-w": "WEATHER",
    "b-m-p-g-e": "EARTHQUAKE",
    "a-u-G": "SECURITY",
    "b-m-p-i": "INFRASTRUCTURE",
    "b-a-o-cb": "HAZMAT",
}


def _require_valid_gps(lat_raw: Any, lon_raw: Any) -> tuple[float, float]:
    """Enforce real non-zero bounded GPS coordinates (Zero-Fabrication invariant)."""
    if lat_raw is None or lon_raw is None:
        raise ValueError("GPS coordinates are required for CoT translation; refusing to fabricate (0, 0)")
    try:
        lat = float(lat_raw)
        lon = float(lon_raw)
    except (TypeError, ValueError) as exc:
        raise ValueError("Invalid GPS coordinate format") from exc
    if not (math.isfinite(lat) and math.isfinite(lon)):
        raise ValueError("GPS coordinates must be finite numbers")
    if not (-90.0 <= lat <= 90.0 and -180.0 <= lon <= 180.0):
        raise ValueError("GPS coordinates out of WGS-84 range")
    if lat == 0.0 and lon == 0.0:
        raise ValueError("GPS coordinates (0.0, 0.0) rejected as missing/placeholder")
    return lat, lon


def _format_iso_utc(epoch_or_iso: Any, offset_seconds: int = 0) -> str:
    if isinstance(epoch_or_iso, (int, float)) and math.isfinite(epoch_or_iso):
        dt = datetime.fromtimestamp(float(epoch_or_iso), tz=timezone.utc)
    elif isinstance(epoch_or_iso, str) and epoch_or_iso.strip():
        dt = datetime.fromisoformat(epoch_or_iso.strip().replace("Z", "+00:00"))
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
    else:
        dt = datetime.now(tz=timezone.utc)
    dt = (dt + timedelta(seconds=offset_seconds)).astimezone(timezone.utc).replace(microsecond=0)
    return dt.isoformat().replace("+00:00", "Z")


def incident_to_cot_xml(incident: Mapping[str, Any]) -> str:
    """Serialize a Nexus Support incident dict to XSD-validated CoT 2.0 XML."""
    lat, lon = _require_valid_gps(incident.get("latitude"), incident.get("longitude"))
    uid = str(incident.get("id") or incident.get("client_incident_id") or "").strip()
    if not uid:
        raise ValueError("Incident id is required for CoT event uid")

    category = str(incident.get("category") or "RESCUE").strip().upper()
    cot_type = _CATEGORY_TO_COT.get(category, "a-u-G")
    how = "h-e" if str(incident.get("source") or "").upper() in {"MESH_SOS", "MOBILE"} else "m-g"

    severity = max(1, min(5, int(incident.get("severity") or 3)))
    created_raw = incident.get("created_at")
    time_iso = _format_iso_utc(created_raw)
    stale_iso = _format_iso_utc(created_raw, offset_seconds=3600)

    root = StdET.Element(
        "event",
        attrib={
            "version": "2.0",
            "uid": uid,
            "type": cot_type,
            "how": how,
            "time": time_iso,
            "start": time_iso,
            "stale": stale_iso,
        },
    )
    StdET.SubElement(
        root,
        "point",
        attrib={
            "lat": f"{lat:.6f}",
            "lon": f"{lon:.6f}",
            "hae": "0.0",
            "ce": "10.0",
            "le": "10.0",
        },
    )

    detail = StdET.SubElement(root, "detail")
    reporter = str(incident.get("reporter_name") or "").strip()
    if reporter:
        StdET.SubElement(detail, "contact", attrib={"callsign": reporter[:64]})

    title = str(incident.get("title") or "").strip()
    description = str(incident.get("description") or "").strip()
    remarks_text = f"{title} — {description}".strip(" —") if (title or description) else category
    remarks = StdET.SubElement(detail, "remarks")
    remarks.text = remarks_text[:1024]

    StdET.SubElement(
        detail,
        "nexus",
        attrib={
            "category": category,
            "severity": str(severity),
            "title": (title or category)[:120],
        },
    )

    xml_str = '<?xml version="1.0" encoding="UTF-8"?>\n' + StdET.tostring(root, encoding="unicode")
    COT_XML_SCHEMA.validate(xml_str)
    return xml_str


def parse_and_validate_cot_xml(raw_xml: str | bytes) -> Dict[str, Any]:
    """Parse untrusted CoT 2.0 XML safely (anti-XXE + offline XSD) into incident fields."""
    if isinstance(raw_xml, bytes):
        if len(raw_xml) > MAX_COT_XML_BYTES:
            raise ValueError("CoT XML payload exceeds maximum allowed size")
        try:
            text = raw_xml.decode("utf-8")
        except UnicodeDecodeError as exc:
            raise ValueError("CoT XML must be UTF-8 encoded") from exc
    elif isinstance(raw_xml, str):
        text = raw_xml
        if len(text.encode("utf-8")) > MAX_COT_XML_BYTES:
            raise ValueError("CoT XML payload exceeds maximum allowed size")
    else:
        raise ValueError("CoT XML payload must be bytes or str")

    if not text.strip():
        raise ValueError("CoT XML payload is empty")
    if _FORBIDDEN_DTD_RE.search(text):
        raise ValueError("DTD and ENTITY declarations are forbidden in CoT XML")

    try:
        root = DefusedET.fromstring(text, forbid_dtd=True, forbid_entities=True, forbid_external=True)
    except (DefusedXmlException, StdET.ParseError) as exc:
        raise ValueError(f"Malformed or unsafe CoT XML: {exc}") from exc

    try:
        COT_XML_SCHEMA.validate(text)
    except xmlschema.XMLSchemaException as exc:
        raise ValueError(f"CoT XML failed XSD validation: {exc}") from exc

    point = root.find("point")
    if point is None:
        raise ValueError("CoT event missing required <point> element")
    lat, lon = _require_valid_gps(point.attrib.get("lat"), point.attrib.get("lon"))

    uid = (root.attrib.get("uid") or "").strip()
    if not uid:
        raise ValueError("CoT event missing uid")
    cot_type = (root.attrib.get("type") or "a-u-G").strip()

    detail = root.find("detail")
    nexus_el = detail.find("nexus") if detail is not None else None
    remarks_el = detail.find("remarks") if detail is not None else None
    contact_el = detail.find("contact") if detail is not None else None

    category = (
        (nexus_el.attrib.get("category") if nexus_el is not None else None)
        or _COT_TO_CATEGORY.get(cot_type, "RESCUE")
    ).strip().upper()

    severity_raw = nexus_el.attrib.get("severity") if nexus_el is not None else None
    try:
        severity = max(1, min(5, int(severity_raw))) if severity_raw is not None else 3
    except ValueError:
        severity = 3

    remarks_text = (remarks_el.text or "").strip() if remarks_el is not None else ""
    title = (
        (nexus_el.attrib.get("title") if nexus_el is not None else None)
        or remarks_text[:120]
        or f"CoT {category}"
    ).strip()

    return {
        "client_incident_id": uid[:128],
        "category": category,
        "severity": severity,
        "title": title[:120],
        "description": remarks_text[:2000],
        "reporter_name": (contact_el.attrib.get("callsign") if contact_el is not None else None),
        "latitude": lat,
        "longitude": lon,
        "cot_type": cot_type,
        "source": "COT_BRIDGE",
    }
