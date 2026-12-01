"""Backend tests for E1 Shift Handover Logbook and Incident Acknowledgement Audit Trail."""

import os
import sys
import time
import uuid

from fastapi.testclient import TestClient

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from main import app  # noqa: E402
from app.core.database import SessionLocal  # noqa: E402
from app.core.rbac import Role, create_access_token  # noqa: E402
from app.core.security import hash_password  # noqa: E402
from app.models.audit_log import AuditLogModel  # noqa: E402
from app.models.incident import IncidentModel  # noqa: E402
from app.models.incident_event import IncidentEventModel  # noqa: E402
from app.models.responder import ResponderModel  # noqa: E402
from app.models.shift_handover import ShiftHandoverModel  # noqa: E402
from app.models.user import UserModel  # noqa: E402


def _create_user_token(username: str, role: str, org_id: str) -> tuple[int, str]:
    now = int(time.time())
    with SessionLocal() as db:
        existing = db.query(UserModel).filter(UserModel.username == username).first()
        if existing:
            db.delete(existing)
            db.commit()
        user = UserModel(
            username=username,
            password_hash=hash_password("TestPass123!"),
            role=role,
            organization_id=org_id,
            status="active",
            token_version=1,
            created_at=now,
        )
        db.add(user)
        db.commit()
        db.refresh(user)
        tok = create_access_token(
            user_id=user.id,
            username=user.username,
            role=user.role,
            token_version=user.token_version,
            organization_id=org_id,
        )
        return user.id, tok


def test_shift_handover_crud_validation_and_tenant_isolation():
    client = TestClient(app)
    uid_a, tok_a = _create_user_token(f"disp_a_{uuid.uuid4().hex[:6]}", Role.DISPATCHER.value, "org-alpha")
    uid_b, tok_b = _create_user_token(f"disp_b_{uuid.uuid4().hex[:6]}", Role.DISPATCHER.value, "org-beta")
    uid_v, tok_v = _create_user_token(f"view_a_{uuid.uuid4().hex[:6]}", Role.VIEWER.value, "org-alpha")

    now = int(time.time())
    inc_id = f"inc-{uuid.uuid4().hex[:8]}"
    resp_id = f"resp-{uuid.uuid4().hex[:8]}"

    with SessionLocal() as db:
        db.add(
            IncidentModel(
                id=inc_id,
                title="North Ridge Collapse",
                description="Trapped hiker",
                category="RESCUE",
                priority=1,
                severity=5,
                status="REPORTED",
                organization_id="org-alpha",
                source="MANUAL",
                created_at=now,
                updated_at=now,
            )
        )
        db.add(
            ResponderModel(
                id=resp_id,
                callsign=f"SAR-{uuid.uuid4().hex[:4]}",
                responder_type="SAR",
                skills=["MEDICAL"],
                organization_id="org-alpha",
                availability="AVAILABLE",
                created_at=now,
            )
        )
        db.commit()

    # Viewer lacks INCIDENT_TRIAGE permission
    r_forbidden = client.post(
        "/api/v1/admin/shift-handover",
        headers={"Authorization": f"Bearer {tok_v}"},
        json={"shift_label": "Alpha->Bravo", "summary": "Should be denied"},
    )
    assert r_forbidden.status_code == 403

    # Whitespace-only summary rejected with 422
    r_invalid = client.post(
        "/api/v1/admin/shift-handover",
        headers={"Authorization": f"Bearer {tok_a}"},
        json={"shift_label": "Alpha->Bravo", "summary": "    "},
    )
    assert r_invalid.status_code == 422

    # Valid handover creation computes live counts & writes audit entry
    r_create = client.post(
        "/api/v1/admin/shift-handover",
        headers={"Authorization": f"Bearer {tok_a}"},
        json={
            "shift_label": "Day->Night 1800 UTC",
            "summary": "North Ridge active rescue; Team Alpha en route with medkit.",
            "critical_notes": "Battery relay #3 at 19% — monitor solar recharge.",
        },
    )
    assert r_create.status_code == 201, r_create.text
    created = r_create.json()
    assert created["shift_label"] == "Day->Night 1800 UTC"
    assert created["open_incidents_count"] >= 1
    assert created["active_responders_count"] >= 1

    # Visible to org-alpha, completely invisible to org-beta
    r_list_a = client.get("/api/v1/admin/shift-handover", headers={"Authorization": f"Bearer {tok_a}"})
    assert r_list_a.status_code == 200
    ids_a = {row["id"] for row in r_list_a.json()}
    assert created["id"] in ids_a

    r_list_b = client.get("/api/v1/admin/shift-handover", headers={"Authorization": f"Bearer {tok_b}"})
    assert r_list_b.status_code == 200
    ids_b = {row["id"] for row in r_list_b.json()}
    assert created["id"] not in ids_b

    with SessionLocal() as db:
        audit = (
            db.query(AuditLogModel)
            .filter(
                AuditLogModel.event_type == "SHIFT_HANDOVER_LOGGED",
                AuditLogModel.target_id == created["id"],
            )
            .first()
        )
        assert audit is not None
        assert audit.organization_id == "org-alpha"

        # Cleanup
        db.query(AuditLogModel).filter(AuditLogModel.target_id == created["id"]).delete()
        db.query(ShiftHandoverModel).filter(ShiftHandoverModel.id == created["id"]).delete()
        db.query(ResponderModel).filter(ResponderModel.id == resp_id).delete()
        db.query(IncidentModel).filter(IncidentModel.id == inc_id).delete()
        db.query(UserModel).filter(UserModel.id.in_([uid_a, uid_b, uid_v])).delete(synchronize_session=False)
        db.commit()


def test_incident_ack_audit_trail_and_tenant_isolation():
    client = TestClient(app)
    uid_a, tok_a = _create_user_token(f"ack_a_{uuid.uuid4().hex[:6]}", Role.DISPATCHER.value, "org-alpha")
    uid_b, tok_b = _create_user_token(f"ack_b_{uuid.uuid4().hex[:6]}", Role.DISPATCHER.value, "org-beta")

    now = int(time.time())
    sos_id = f"sos-ack-{uuid.uuid4().hex[:8]}"

    with SessionLocal() as db:
        db.add(
            IncidentModel(
                id=sos_id,
                title="MEDICAL Alert from Field Node 99",
                description="Need medical triage",
                category="MEDICAL",
                priority=1,
                severity=4,
                status="REPORTED",
                organization_id="org-alpha",
                source="MESH_GATEWAY",
                origin_channel="MESH_RELAY",
                reporter_name="Field Node 99",
                latitude=37.775,
                longitude=-122.418,
                created_at=now,
                updated_at=now,
            )
        )
        db.commit()

    # Cross-org ack must fail with 404
    r_cross = client.post(
        f"/api/v1/incidents/{sos_id}/ack",
        headers={"Authorization": f"Bearer {tok_b}"},
        json={"note": "Cross-tenant attempt"},
    )
    assert r_cross.status_code == 404

    # Same-org ack succeeds & transitions REPORTED -> TRIAGED + Event + AuditLog
    r_ack = client.post(
        f"/api/v1/incidents/{sos_id}/ack",
        headers={"Authorization": f"Bearer {tok_a}"},
        json={"note": "Dispatcher acknowledged over VHF"},
    )
    assert r_ack.status_code == 200, r_ack.text
    ack_data = r_ack.json()
    assert ack_data["incident_id"] == sos_id
    assert ack_data["status"] == "TRIAGED"
    assert ack_data["acknowledged_by"].startswith("ack_a_")

    # Verify status-chain now exposes timeline event & audit record
    r_chain = client.get(
        f"/api/v1/admin/incidents/{sos_id}/status-chain",
        headers={"Authorization": f"Bearer {tok_a}"},
    )
    assert r_chain.status_code == 200

    with SessionLocal() as db:
        ev = (
            db.query(IncidentEventModel)
            .filter(
                IncidentEventModel.incident_id == sos_id,
                IncidentEventModel.event_type == "INCIDENT_ACKNOWLEDGED",
            )
            .first()
        )
        assert ev is not None
        assert ev.reason == "Dispatcher acknowledged over VHF"

        audit = (
            db.query(AuditLogModel)
            .filter(
                AuditLogModel.event_type == "INCIDENT_ACKNOWLEDGED",
                AuditLogModel.target_id == sos_id,
            )
            .first()
        )
        assert audit is not None
        assert audit.organization_id == "org-alpha"

        # Cleanup
        db.query(AuditLogModel).filter(AuditLogModel.target_id == sos_id).delete()
        db.query(IncidentEventModel).filter(IncidentEventModel.incident_id == sos_id).delete()
        db.query(IncidentModel).filter(IncidentModel.id == sos_id).delete()
        db.query(UserModel).filter(UserModel.id.in_([uid_a, uid_b])).delete(synchronize_session=False)
        db.commit()
