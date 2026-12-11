"""Contract, XSD schema, XXE security, and RBAC/tenant isolation tests for CAP 1.2 export & import."""

import os
import sys
import time
import uuid

from fastapi.testclient import TestClient

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import main  # noqa: E402
from app.core.database import SessionLocal  # noqa: E402
from app.core.rbac import create_access_token  # noqa: E402
from app.core.security import hash_password  # noqa: E402
from app.models.incident import IncidentModel  # noqa: E402
from app.models.user import UserModel  # noqa: E402
from app.services.cap_service import CAP_XML_SCHEMA, incident_to_cap_xml, parse_and_validate_cap_xml  # noqa: E402


def _create_user_headers(role: str, org_id: str) -> dict[str, str]:
    db = SessionLocal()
    try:
        user = UserModel(
            username=f"cap_{role}_{uuid.uuid4().hex[:8]}",
            email=f"cap_{uuid.uuid4().hex[:8]}@nexus.example",
            password_hash=hash_password("CapSafePass!2026"),
            role=role,
            organization_id=org_id,
            status="active",
            is_active=True,
            token_version=1,
            created_at=int(time.time()),
        )
        db.add(user)
        db.commit()
        token = create_access_token(user.id, user.username, user.role, user.token_version, org_id)
        return {"Authorization": f"Bearer {token}"}
    finally:
        db.close()


def test_cap_export_validates_against_cap_v12_xsd_and_omits_missing_gps():
    now = int(time.time())
    inc_gps = IncidentModel(
        id=f"inc-cap-gps-{uuid.uuid4().hex[:8]}",
        title="Landslide blocking NH-48",
        description="Multiple vehicles trapped near km 42",
        category="RESCUE",
        priority=1,
        severity=5,
        status="REPORTED",
        organization_id="org-default",
        source="FIELD",
        latitude=12.9716,
        longitude=77.5946,
        created_at=now,
        updated_at=now,
    )
    xml_gps = incident_to_cap_xml(inc_gps)
    assert CAP_XML_SCHEMA.is_valid(xml_gps)
    assert "<circle>12.971600,77.594600 0.5</circle>" in xml_gps

    inc_no_gps = IncidentModel(
        id=f"inc-cap-nogps-{uuid.uuid4().hex[:8]}",
        title="Shelter power outage",
        description="Generator offline without GPS fix",
        category="INFRASTRUCTURE",
        priority=2,
        severity=3,
        status="TRIAGED",
        organization_id="org-default",
        source="FIELD",
        latitude=None,
        longitude=None,
        created_at=now,
        updated_at=now,
    )
    xml_no_gps = incident_to_cap_xml(inc_no_gps)
    assert CAP_XML_SCHEMA.is_valid(xml_no_gps)
    assert "<circle>" not in xml_no_gps
    assert "0.0000" not in xml_no_gps


def test_cap_export_import_roundtrip_and_idempotency():
    cmd_headers = _create_user_headers("commander", "org-cap-alpha")
    viewer_headers = _create_user_headers("viewer", "org-cap-alpha")
    other_org_headers = _create_user_headers("commander", "org-cap-beta")

    with TestClient(main.app) as client:
        create_res = client.post(
            "/api/v1/incidents",
            headers=cmd_headers,
            json={
                "title": "Flash flood breach at Sector 4",
                "category": "FLOOD",
                "priority": 1,
                "severity": 5,
                "description": "Water rising rapidly near spillway",
                "latitude": 13.0827,
                "longitude": 80.2707,
            },
        )
        assert create_res.status_code == 201
        inc_id = create_res.json()["id"]

        # Export single CAP 1.2 XML (viewer allowed to read)
        exp_res = client.get(f"/api/v1/interop/cap/{inc_id}", headers=viewer_headers)
        assert exp_res.status_code == 200
        assert "application/xml" in exp_res.headers["content-type"]
        assert CAP_XML_SCHEMA.is_valid(exp_res.text)

        # Cross-tenant export must return 404
        assert client.get(f"/api/v1/interop/cap/{inc_id}", headers=other_org_headers).status_code == 404

        # Export bundle feed for tenant
        feed_res = client.get("/api/v1/interop/cap", headers=viewer_headers)
        assert feed_res.status_code == 200
        assert CAP_XML_SCHEMA.is_valid(feed_res.text)
        assert inc_id in feed_res.text

        # Import exported CAP XML into org-cap-beta (new tenant creates isolated incident)
        # First verify viewer lacks INCIDENT_CREATE permission
        assert (
            client.post(
                "/api/v1/interop/cap",
                headers={**viewer_headers, "Content-Type": "application/xml"},
                content=exp_res.text,
            ).status_code
            == 403
        )

        imp1 = client.post(
            "/api/v1/interop/cap",
            headers={**other_org_headers, "Content-Type": "application/xml"},
            content=exp_res.text,
        )
        assert imp1.status_code == 201
        body1 = imp1.json()
        assert body1["deduplicated"] is False
        assert body1["incident"]["latitude"] == 13.0827
        assert body1["incident"]["longitude"] == 80.2707

        # Re-importing identical CAP identifier in same tenant must deduplicate cleanly
        imp2 = client.post(
            "/api/v1/interop/cap",
            headers={**other_org_headers, "Content-Type": "application/xml"},
            content=exp_res.text,
        )
        assert imp2.status_code == 200
        assert imp2.json()["deduplicated"] is True
        assert imp2.json()["incident"]["id"] == body1["incident"]["id"]


def test_cap_rejects_xxe_billion_laughs_and_schema_invalid_xml():
    cmd_headers = _create_user_headers("commander", "org-cap-sec")

    xxe_payload = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE foo [
  <!ENTITY xxe SYSTEM "file:///etc/passwd">
]>
<alert xmlns="urn:oasis:names:tc:emergency:cap:1.2">
  <identifier>xxe-1</identifier>
  <sender>evil@example.org</sender>
  <sent>2026-12-11T00:00:00Z</sent>
  <status>Actual</status>
  <msgType>Alert</msgType>
  <scope>Public</scope>
  <info>
    <category>Safety</category>
    <event>XXE</event>
    <urgency>Immediate</urgency>
    <severity>Severe</severity>
    <certainty>Observed</certainty>
    <headline>&xxe;</headline>
  </info>
</alert>"""

    billion_laughs = """<?xml version="1.0"?>
<!DOCTYPE lolz [
  <!ENTITY lol "lol">
  <!ENTITY lol2 "&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;">
]>
<alert xmlns="urn:oasis:names:tc:emergency:cap:1.2">
  <identifier>lol-1</identifier>
  <sender>evil@example.org</sender>
  <sent>2026-12-11T00:00:00Z</sent>
  <status>Actual</status>
  <msgType>Alert</msgType>
  <scope>Public</scope>
</alert>"""

    invalid_enum_cap = """<?xml version="1.0" encoding="UTF-8"?>
<alert xmlns="urn:oasis:names:tc:emergency:cap:1.2">
  <identifier>bad-enum-1</identifier>
  <sender>ops@example.org</sender>
  <sent>2026-12-11T00:00:00Z</sent>
  <status>Actual</status>
  <msgType>Alert</msgType>
  <scope>Public</scope>
  <info>
    <category>InvalidCategory</category>
    <event>Test</event>
    <urgency>Immediate</urgency>
    <severity>Severe</severity>
    <certainty>Observed</certainty>
  </info>
</alert>"""

    with TestClient(main.app) as client:
        for bad_xml in (xxe_payload, billion_laughs, invalid_enum_cap):
            r = client.post(
                "/api/v1/interop/cap",
                headers={**cmd_headers, "Content-Type": "application/xml"},
                content=bad_xml,
            )
            assert r.status_code in (400, 422), f"Expected 400/422 for invalid/XXE XML, got {r.status_code}: {r.text}"

    # Verify helper rejects unknown status directly too
    try:
        parse_and_validate_cap_xml(invalid_enum_cap)
        raise AssertionError("Expected ValueError on XSD-invalid CAP XML")
    except ValueError:
        pass
