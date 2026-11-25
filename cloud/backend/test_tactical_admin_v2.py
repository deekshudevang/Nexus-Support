import os
import uuid
import pytest
from fastapi.testclient import TestClient

os.environ.setdefault("ENVIRONMENT", "development")
os.environ["RATE_LIMIT_REQUESTS"] = "10000"

import main as backend_main
from app.core.database import SessionLocal
from app.models.audit_log import AuditLogModel
from app.models.incident import IncidentModel
from app.models.responder import ResponderModel


client = TestClient(backend_main.app)
OP_HEADERS = {"Authorization": "Bearer op_token_valid_1"}


def test_production_rejects_op_token_valid_1_and_demo():
    with pytest.raises(RuntimeError):
        backend_main.validate_production_configuration(
            "production",
            {"fresh-gw"},
            {"op_token_valid_1"},
            ["https://command.rescuemesh.org"],
            "postgresql://user:pass@db.internal:5432/mesh",
        )
    with pytest.raises(RuntimeError):
        backend_main.validate_production_configuration(
            "production",
            {"fresh-gw"},
            {"demo"},
            ["https://command.rescuemesh.org"],
            "postgresql://user:pass@db.internal:5432/mesh",
        )


def test_custom_roles_crud_validation_and_audit():
    # Default roles present
    list_res = client.get("/api/v1/roles", headers=OP_HEADERS)
    assert list_res.status_code == 200
    names = [r["name"] for r in list_res.json()]
    assert "LEAD" in names and "MEDIC" in names

    # Invalid charset rejected
    bad_res = client.post("/api/v1/roles", json={"name": "bad role!@#", "description": "x"}, headers=OP_HEADERS)
    assert bad_res.status_code == 400

    # Duplicate default rejected
    dup_sys = client.post("/api/v1/roles", json={"name": "MEDIC", "description": "dup"}, headers=OP_HEADERS)
    assert dup_sys.status_code == 409

    # Create valid custom role (unique per run so persistent local DB never collides)
    suffix = uuid.uuid4().hex[:6].upper()
    role_a = f"K9-{suffix}"
    role_b = f"DIVER-{suffix}"
    create_res = client.post(
        "/api/v1/roles",
        json={"name": role_a, "description": "Canine search unit"},
        headers=OP_HEADERS,
    )
    assert create_res.status_code == 201
    role = create_res.json()
    assert role["name"] == role_a

    # Rename
    patch_res = client.patch(
        f"/api/v1/roles/{role['id']}",
        json={"name": role_b, "description": "Swift water rescue"},
        headers=OP_HEADERS,
    )
    assert patch_res.status_code == 200
    assert patch_res.json()["name"] == role_b

    # Archive
    arch_res = client.post(f"/api/v1/roles/{role['id']}/archive", headers=OP_HEADERS)
    assert arch_res.status_code == 200
    assert arch_res.json()["is_archived"] is True


def test_tactical_sectors_crud_and_cap_feed_unconfigured():
    sec_res = client.post(
        "/api/v1/sectors",
        json={
            "label": "Sector Alpha Evac",
            "sector_type": "EVACUATION",
            "geometry": {"type": "Circle", "center": [37.7749, -122.4194], "radiusM": 500},
        },
        headers=OP_HEADERS,
    )
    assert sec_res.status_code == 201
    sector = sec_res.json()
    assert sector["label"] == "Sector Alpha Evac"
    assert sector["sector_type"] == "EVACUATION"

    list_sec = client.get("/api/v1/sectors", headers=OP_HEADERS)
    assert list_sec.status_code == 200
    assert any(s["id"] == sector["id"] for s in list_sec.json())

    del_sec = client.delete(f"/api/v1/sectors/{sector['id']}", headers=OP_HEADERS)
    assert del_sec.status_code == 200

    # CAP feed unconfigured returns honest state
    feed_res = client.get("/api/v1/alerts/feed", headers=OP_HEADERS)
    assert feed_res.status_code == 200
    assert feed_res.json()["configured"] is False
    assert feed_res.json()["alerts"] == []


def test_bulk_acknowledge_updates_and_audit_logs():
    inc_res_1 = client.post(
        "/api/v1/incidents",
        json={"title": "Bridge collapse", "category": "RESCUE", "priority": 2, "severity": 4, "description": "North span"},
        headers=OP_HEADERS,
    )
    inc_res_2 = client.post(
        "/api/v1/incidents",
        json={"title": "Downed power line", "category": "HAZARD", "priority": 3, "severity": 3, "description": "Oak St"},
        headers=OP_HEADERS,
    )
    assert inc_res_1.status_code == 201
    assert inc_res_2.status_code == 201
    id1, id2 = inc_res_1.json()["id"], inc_res_2.json()["id"]

    bulk_res = client.post(
        "/api/v1/incidents/bulk-acknowledge",
        json={"incident_ids": [id1, id2], "notes": "Command triage confirmed"},
        headers=OP_HEADERS,
    )
    assert bulk_res.status_code == 200
    assert bulk_res.json()["acknowledged_count"] == 2

    with SessionLocal() as db:
        audits = db.query(AuditLogModel).filter(AuditLogModel.event_type == "INCIDENT_BULK_ACKNOWLEDGED").all()
        targets = {a.target_id for a in audits}
        assert id1 in targets and id2 in targets


def test_login_rate_limiting_returns_429_with_retry_after():
    backend_main._login_attempts.clear()
    for _ in range(4):
        r = client.post("/api/auth/token", json={"username": "operator", "password": "wrong-password"})
        assert r.status_code == 401
    locked = client.post("/api/auth/token", json={"username": "operator", "password": "wrong-password"})
    assert locked.status_code == 429
    assert int(locked.headers.get("Retry-After", "0")) >= 20
    assert locked.json()["detail"]["retry_after_seconds"] >= 20
    backend_main._login_attempts.clear()
