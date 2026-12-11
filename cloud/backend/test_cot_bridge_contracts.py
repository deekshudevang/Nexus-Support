"""Contract, XSD schema, XXE security, and off-by-default isolation tests for the CoT bridge."""

from pathlib import Path
import sys
from fastapi.testclient import TestClient
import pytest
import yaml

REPO_ROOT = Path(__file__).resolve().parents[2]
COT_DIR = REPO_ROOT / "cloud" / "cot-bridge"
sys.path.insert(0, str(COT_DIR))


def test_cot_codec_roundtrip_and_zero_fabrication_guard():
    import cot_codec

    inc = {
        "id": "inc-cot-001",
        "title": "Mountain rescue beacon",
        "category": "MEDICAL",
        "severity": 5,
        "latitude": 12.9716,
        "longitude": 77.5946,
        "description": "Climber injury near summit",
        "reporter_name": "Alpine Relay 4",
        "created_at": 1765000000,
    }
    cot_xml = cot_codec.incident_to_cot_xml(inc)
    assert cot_codec.COT_XML_SCHEMA.is_valid(cot_xml)
    assert 'version="2.0"' in cot_xml
    assert 'uid="inc-cot-001"' in cot_xml
    assert 'type="b-r-f-h-c"' in cot_xml

    parsed = cot_codec.parse_and_validate_cot_xml(cot_xml)
    assert parsed["client_incident_id"] == "inc-cot-001"
    assert parsed["category"] == "MEDICAL"
    assert parsed["latitude"] == 12.9716
    assert parsed["longitude"] == 77.5946
    assert parsed["source"] == "COT_BRIDGE"

    # Zero-fabrication: refusing to invent (0, 0) when GPS coordinates are missing
    with pytest.raises(ValueError, match="GPS"):
        cot_codec.incident_to_cot_xml({"id": "no-gps-1", "category": "RESCUE", "latitude": None, "longitude": None})


def test_cot_rejects_xxe_and_invalid_coordinates():
    import cot_codec

    xxe_cot = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE event [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
<event version="2.0" uid="evil-1" type="a-u-G" how="m-g"
       time="2026-12-11T00:00:00Z" start="2026-12-11T00:00:00Z" stale="2026-12-11T01:00:00Z">
  <point lat="12.97" lon="77.59" hae="0.0" ce="10.0" le="10.0"/>
  <detail><remarks>&xxe;</remarks></detail>
</event>"""

    bad_lat_cot = """<?xml version="1.0" encoding="UTF-8"?>
<event version="2.0" uid="bad-lat" type="a-u-G" how="m-g"
       time="2026-12-11T00:00:00Z" start="2026-12-11T00:00:00Z" stale="2026-12-11T01:00:00Z">
  <point lat="145.0" lon="77.59" hae="0.0" ce="10.0" le="10.0"/>
</event>"""

    for bad in (xxe_cot, bad_lat_cot):
        with pytest.raises(ValueError):
            cot_codec.parse_and_validate_cot_xml(bad)


def test_cot_bridge_service_off_by_default_and_translation_endpoints(monkeypatch):
    import bridge_app

    with TestClient(bridge_app.app) as client:
        h = client.get("/healthz")
        assert h.status_code == 200
        assert h.json()["bridge_enabled"] is False

        # Relay endpoint fails closed when COT_BRIDGE_ENABLED=false
        relay_res = client.post("/relay", json={"uid": "x"})
        assert relay_res.status_code == 503

        to_cot = client.post(
            "/translate/incident-to-cot",
            json={
                "id": "bridge-inc-9",
                "title": "Fire at ridge",
                "category": "FIRE",
                "severity": 4,
                "latitude": 13.0827,
                "longitude": 80.2707,
            },
        )
        assert to_cot.status_code == 200
        assert "application/xml" in to_cot.headers["content-type"]

        to_inc = client.post(
            "/translate/cot-to-incident",
            headers={"Content-Type": "application/xml"},
            content=to_cot.text,
        )
        assert to_inc.status_code == 200
        assert to_inc.json()["category"] == "FIRE"
        assert to_inc.json()["latitude"] == 13.0827


def test_cot_bridge_is_separate_container_and_off_by_default_in_compose():
    for compose_name in ("docker-compose.yml", "docker-compose.prod.yml"):
        doc = yaml.safe_load((REPO_ROOT / compose_name).read_text(encoding="utf-8"))
        svc = doc["services"].get("cot-bridge")
        assert svc is not None, f"cot-bridge missing from {compose_name}"
        assert "interop" in (svc.get("profiles") or []), f"cot-bridge must be gated behind profile in {compose_name}"
        env = svc.get("environment") or {}
        assert "false" in str(env.get("COT_BRIDGE_ENABLED", "")).lower()

    dockerfile = (COT_DIR / "Dockerfile").read_text(encoding="utf-8")
    assert "--require-hashes" in dockerfile
    assert "requirements.lock" in dockerfile
    assert "pytest" not in dockerfile.lower()
