"""Interoperability API endpoints (OASIS CAP 1.2 XML export & import)."""

from typing import Optional

from fastapi import APIRouter, Depends, HTTPException, Query, Request, Response, status
from sqlalchemy.orm import Session

from app.core.database import get_db_session
from app.core.rbac import AuthenticatedActor, Permission, require_permission
from app.models.incident import IncidentModel
from app.services.cap_service import (
    MAX_CAP_XML_BYTES,
    import_cap_xml,
    incident_to_cap_xml,
    incidents_to_cap_bundle_xml,
)

router = APIRouter(prefix="/interop", tags=["Interoperability"])


@router.get("/cap")
def export_cap_feed(
    incident_id: Optional[str] = Query(None),
    status_filter: Optional[str] = Query(None, alias="status"),
    limit: int = Query(50, ge=1, le=200),
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_READ)),
    db: Session = Depends(get_db_session),
):
    """Export one incident (<alert>) or tenant incident bundle (<capBundle>) in OASIS CAP 1.2 XML."""
    if incident_id:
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
        return Response(content=incident_to_cap_xml(inc), media_type="application/xml; charset=utf-8")

    query = db.query(IncidentModel).filter(IncidentModel.organization_id == actor.organization_id)
    if status_filter:
        query = query.filter(IncidentModel.status == status_filter.strip().upper())
    rows = query.order_by(IncidentModel.created_at.desc()).limit(limit).all()
    return Response(content=incidents_to_cap_bundle_xml(rows), media_type="application/xml; charset=utf-8")


@router.get("/cap/{incident_id}")
def export_single_cap_alert(
    incident_id: str,
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_READ)),
    db: Session = Depends(get_db_session),
):
    """Export a single tenant-scoped incident as an XSD-validated OASIS CAP 1.2 <alert> XML."""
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
    return Response(content=incident_to_cap_xml(inc), media_type="application/xml; charset=utf-8")


@router.post("/cap")
async def import_cap_alert(
    request: Request,
    response: Response,
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_CREATE)),
    db: Session = Depends(get_db_session),
):
    """Validate and idempotently ingest an XXE-checked OASIS CAP 1.2 <alert> XML payload."""
    raw_body = await request.body()
    if len(raw_body) > MAX_CAP_XML_BYTES:
        raise HTTPException(
            status_code=status.HTTP_413_CONTENT_TOO_LARGE,
            detail="CAP XML payload exceeds 512 KiB size limit",
        )
    try:
        inc, deduplicated = import_cap_xml(db, raw_body, actor)
    except ValueError as exc:
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_CONTENT, detail=str(exc)) from exc

    response.status_code = status.HTTP_200_OK if deduplicated else status.HTTP_201_CREATED
    return {
        "status": "ok",
        "deduplicated": deduplicated,
        "incident": {
            "id": inc.id,
            "title": inc.title,
            "category": inc.category,
            "priority": inc.priority,
            "severity": inc.severity,
            "status": inc.status,
            "organization_id": inc.organization_id,
            "source": inc.source,
            "latitude": inc.latitude,
            "longitude": inc.longitude,
        },
    }
