"""Versioned Offline Map Region Endpoints (/api/v1/maps/*)."""

import re
import time
from pathlib import Path
from typing import List, Optional, Tuple

from fastapi import APIRouter, BackgroundTasks, Depends, Header, HTTPException, Request, Response, status
from fastapi.responses import StreamingResponse
from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy.orm import Session

from app.core.config import MAPS_CACHE_DIR, MAPS_CACHE_MAX_BYTES, MAPS_COUNTRY
from app.core.database import get_db_session
from app.core.rbac import AuthenticatedActor, get_current_actor
from app.models.map_region import MapRegionModel
from app.services import map_region_service

router = APIRouter(tags=["Offline Maps"])

_RANGE_RE = re.compile(r"^bytes=(\d*)-(\d*)$")


def verify_map_client(
    actor: AuthenticatedActor = Depends(get_current_actor),
) -> str:
    """Authenticate map client via ECDSA device signature, operator JWT, or dev-only gateway key."""
    return (actor.device_id or actor.actor_id)[:128]


class MapRegionRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")  # Reject raw latitude/longitude fields for privacy
    cell: str = Field(..., min_length=6, max_length=32)
    radius_km: int = Field(20, ge=5, le=30)


class MapRegionResponse(BaseModel):
    region_id: str
    cell: str
    radius_km: int
    status: str
    bbox: List[float]
    size_bytes: int = 0
    sha256: Optional[str] = None
    data_version: str
    updated_at: int
    expires_at: Optional[int] = None
    error_message: Optional[str] = None


def _to_response(model: MapRegionModel) -> MapRegionResponse:
    return MapRegionResponse(
        region_id=model.id,
        cell=model.cell_id,
        radius_km=int(model.radius_km),
        status=model.status,
        bbox=[model.bbox_min_lat, model.bbox_min_lon, model.bbox_max_lat, model.bbox_max_lon],
        size_bytes=int(model.size_bytes or 0),
        sha256=model.sha256,
        data_version=model.data_version,
        updated_at=int(model.updated_at),
        expires_at=int(model.expires_at) if model.expires_at else None,
        error_message=model.error_message,
    )


def _parse_range_header(range_header: str, file_size: int) -> Tuple[int, int]:
    m = _RANGE_RE.match(range_header.strip())
    if not m:
        raise HTTPException(status_code=status.HTTP_416_RANGE_NOT_SATISFIABLE, detail="Malformed Range header")
    start_s, end_s = m.group(1), m.group(2)
    if not start_s and not end_s:
        raise HTTPException(status_code=status.HTTP_416_RANGE_NOT_SATISFIABLE, detail="Empty byte range")
    if start_s and not end_s:
        start = int(start_s)
        end = file_size - 1
    elif not start_s and end_s:
        suffix = int(end_s)
        start = max(0, file_size - suffix)
        end = file_size - 1
    else:
        start = int(start_s)
        end = min(int(end_s), file_size - 1)
    if start >= file_size or start > end or start < 0:
        raise HTTPException(
            status_code=status.HTTP_416_RANGE_NOT_SATISFIABLE,
            detail="Requested range not satisfiable",
            headers={"Content-Range": f"bytes */{file_size}"},
        )
    return start, end


def _process_queued_background():
    from app.core.database import SessionLocal
    with SessionLocal() as db:
        for _ in range(5):
            if map_region_service.process_next_map_job(db) is None:
                break


@router.post("/maps/regions", response_model=MapRegionResponse)
def request_map_region(
    req: MapRegionRequest,
    response: Response,
    background_tasks: BackgroundTasks,
    device_key: str = Depends(verify_map_client),
    db: Session = Depends(get_db_session),
):
    try:
        map_region_service.parse_cell_id(req.cell)
        map_region_service.validate_radius_km(req.radius_km)
    except ValueError as e:
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_CONTENT, detail=str(e))

    region, created = map_region_service.enqueue_or_get_region(
        db=db,
        cell=req.cell,
        radius_km=req.radius_km,
        device_key=device_key,
    )
    if (created or region.status == "queued") and (
        map_region_service.MAPS_GENERATOR_URL or map_region_service.local_extract_available()
    ):
        background_tasks.add_task(_process_queued_background)
    response.status_code = status.HTTP_202_ACCEPTED if region.status in ("queued", "building") or created else status.HTTP_200_OK
    return _to_response(region)


@router.post("/maps/regions/{region_id}/retry", response_model=MapRegionResponse)
def retry_map_region(
    region_id: str,
    background_tasks: BackgroundTasks,
    _device_key: str = Depends(verify_map_client),
    db: Session = Depends(get_db_session),
):
    try:
        map_region_service.validate_region_id(region_id)
    except ValueError as e:
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_CONTENT, detail=str(e))

    row = db.query(MapRegionModel).filter(MapRegionModel.id == region_id).first()
    if not row:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Map region not found")
    if row.status == "ready":
        return _to_response(row)

    ok, reason = map_region_service.check_map_generator_readiness()
    if not ok:
        raise HTTPException(status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail=reason)

    row.status = "queued"
    row.attempts = 0
    row.error_message = None
    row.updated_at = int(time.time())
    db.commit()
    db.refresh(row)
    background_tasks.add_task(_process_queued_background)
    return _to_response(row)


@router.get("/maps/regions/{region_id}", response_model=MapRegionResponse)
def get_map_region_status(
    region_id: str,
    _device_key: str = Depends(verify_map_client),
    db: Session = Depends(get_db_session),
):
    try:
        map_region_service.validate_region_id(region_id)
    except ValueError as e:
        raise HTTPException(status_code=status.HTTP_422_UNPROCESSABLE_CONTENT, detail=str(e))

    row = db.query(MapRegionModel).filter(MapRegionModel.id == region_id).first()
    if not row:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Map region not found")
    return _to_response(row)


@router.get("/maps/regions/{region_id}/download")
def download_map_region(
    region_id: str,
    request: Request,
    range_header: Optional[str] = Header(None, alias="Range"),
    if_none_match: Optional[str] = Header(None, alias="If-None-Match"),
    _device_key: str = Depends(verify_map_client),
    db: Session = Depends(get_db_session),
):
    try:
        map_path = map_region_service.safe_resolve_map_path(map_region_service.MAPS_CACHE_DIR, region_id)
    except ValueError as e:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(e))

    row = db.query(MapRegionModel).filter(MapRegionModel.id == region_id).first()
    if not row or row.status != "ready" or not map_path.exists():
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Map region file not ready")

    file_size = map_path.stat().st_size
    etag = row.etag or f'"{(row.sha256 or region_id)[:16]}"'

    row.last_accessed_at = int(time.time())
    db.commit()

    if if_none_match and if_none_match.strip() == etag:
        return Response(status_code=status.HTTP_304_NOT_MODIFIED, headers={"ETag": etag})

    base_headers = {
        "Accept-Ranges": "bytes",
        "ETag": etag,
        "Content-Disposition": f'attachment; filename="{region_id}.map"',
        "X-Checksum-Sha256": row.sha256 or "",
        "X-Map-Data-Version": row.data_version,
    }

    if range_header:
        start, end = _parse_range_header(range_header, file_size)
        chunk_len = (end - start) + 1

        def iter_range():
            with map_path.open("rb") as f:
                f.seek(start)
                remaining = chunk_len
                while remaining > 0:
                    data = f.read(min(65536, remaining))
                    if not data:
                        break
                    remaining -= len(data)
                    yield data

        return StreamingResponse(
            iter_range(),
            status_code=status.HTTP_206_PARTIAL_CONTENT,
            media_type="application/octet-stream",
            headers={
                **base_headers,
                "Content-Range": f"bytes {start}-{end}/{file_size}",
                "Content-Length": str(chunk_len),
            },
        )

    def iter_full():
        with map_path.open("rb") as f:
            while True:
                data = f.read(65536)
                if not data:
                    break
                yield data

    return StreamingResponse(
        iter_full(),
        status_code=status.HTTP_200_OK,
        media_type="application/octet-stream",
        headers={**base_headers, "Content-Length": str(file_size)},
    )


@router.get("/maps/health")
def get_maps_health(
    _device_key: str = Depends(verify_map_client),
    db: Session = Depends(get_db_session),
):
    map_region_service.reap_stale_building_jobs(db)
    queued = db.query(MapRegionModel).filter(MapRegionModel.status == "queued").count()
    building = db.query(MapRegionModel).filter(MapRegionModel.status == "building").count()
    ready = db.query(MapRegionModel).filter(MapRegionModel.status == "ready").all()
    failed = db.query(MapRegionModel).filter(MapRegionModel.status == "failed").count()
    used_bytes = sum(int(r.size_bytes or 0) for r in ready)
    generator_ready, generator_reason = map_region_service.check_map_generator_readiness()
    return {
        "country": MAPS_COUNTRY,
        "data_version": map_region_service.current_data_version(),
        "generator_ready": generator_ready,
        "generator_reason": generator_reason,
        "queued": queued,
        "building": building,
        "ready": len(ready),
        "failed": failed,
        "cache_used_bytes": used_bytes,
        "cache_max_bytes": MAPS_CACHE_MAX_BYTES,
    }
