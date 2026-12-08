"""Snapped Grid Cell Math, Privacy-Safe Map Region Queue, LRU Eviction, and Generator Integration."""

import datetime
import hashlib
import json
import logging
import math
import os
import re
import shutil
import subprocess
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import Dict, List, Optional, Tuple

from fastapi import HTTPException, status
from sqlalchemy.orm import Session

from app.core.config import (
    MAPS_BUILD_TIMEOUT_SEC,
    MAPS_CACHE_DIR,
    MAPS_CACHE_MAX_BYTES,
    MAPS_COUNTRY,
    MAPS_DEVICE_DAILY_QUOTA,
    MAPS_EXTRACT_DIR,
    MAPS_GENERATOR_URL,
    MAPS_PBF_SOURCE_URL,
    MAPS_TTL_SEC,
)
from app.models.map_region import MapDeviceQuotaModel, MapRegionModel

logger = logging.getLogger("meshlink.maps")

GRID_STEP_DEG = 0.08  # ~8.89 km N-S cell resolution (~5-10 km privacy cell)
CELL_MARGIN_KM = 1.5
MIN_RADIUS_KM = 5
MAX_RADIUS_KM = 30
MAX_BUILD_ATTEMPTS = 2
MAPSFORGE_MAGIC = b"mapsforge binary OSM"

_CELL_PATTERN = re.compile(r"^cell_(-?\d{1,5})_(-?\d{1,5})$")
_REGION_ID_PATTERN = re.compile(r"^cell_(-?\d{1,5})_(-?\d{1,5})_r(\d{1,2})$")

INDIA_PRESET_CITIES: Dict[str, Tuple[float, float]] = {
    "bengaluru": (12.9716, 77.5946),
    "mumbai": (19.0760, 72.8777),
    "delhi": (28.6139, 77.2090),
    "chennai": (13.0827, 80.2707),
    "hyderabad": (17.3850, 78.4867),
    "kolkata": (22.5726, 88.3639),
    "pune": (18.5204, 73.8567),
}


def clamp_lat(lat: float) -> float:
    return max(-85.0, min(85.0, float(lat)))


def clamp_lon(lon: float) -> float:
    return max(-180.0, min(179.999999, float(lon)))


def snap_to_cell(lat: float, lon: float) -> str:
    """Snap coordinates to ~8.9 km privacy grid cell. Used only server-side for CLI/admin helpers."""
    c_lat = clamp_lat(lat)
    c_lon = clamp_lon(lon)
    lat_idx = math.floor(c_lat / GRID_STEP_DEG)
    lon_idx = math.floor(c_lon / GRID_STEP_DEG)
    return f"cell_{lat_idx}_{lon_idx}"


def parse_cell_id(cell: str) -> Tuple[int, int]:
    """Strictly validate snapped grid cell identifier without logging raw user coordinates."""
    if not isinstance(cell, str):
        raise ValueError("Invalid cell identifier")
    m = _CELL_PATTERN.match(cell.strip())
    if not m:
        raise ValueError(f"Malformed cell identifier '{cell}'")
    lat_idx = int(m.group(1))
    lon_idx = int(m.group(2))
    # Ensure snapped cell corners fall within valid Earth/Mercator coordinates [-85..85, -180..180]
    min_lat_idx = math.floor(-85.0 / GRID_STEP_DEG)
    max_lat_idx = math.floor(85.0 / GRID_STEP_DEG)
    if lat_idx < min_lat_idx or lat_idx > max_lat_idx:
        raise ValueError("Cell latitude index out of range [-85, 85]")
    if lon_idx * GRID_STEP_DEG < -180.0 or (lon_idx + 1) * GRID_STEP_DEG > 180.08:
        raise ValueError("Cell longitude index out of range [-180, 180]")
    return lat_idx, lon_idx


def validate_radius_km(radius_km: int) -> int:
    if not isinstance(radius_km, int) or isinstance(radius_km, bool):
        raise ValueError("radius_km must be an integer")
    if radius_km < MIN_RADIUS_KM or radius_km > MAX_RADIUS_KM:
        raise ValueError(f"radius_km must be between {MIN_RADIUS_KM} and {MAX_RADIUS_KM}")
    return radius_km


def build_region_id(cell: str, radius_km: int) -> str:
    lat_idx, lon_idx = parse_cell_id(cell)
    r = validate_radius_km(radius_km)
    return f"cell_{lat_idx}_{lon_idx}_r{r}"


def validate_region_id(region_id: str) -> Tuple[int, int, int]:
    if not isinstance(region_id, str):
        raise ValueError("Invalid region_id")
    m = _REGION_ID_PATTERN.match(region_id.strip())
    if not m:
        raise ValueError("Invalid region_id format")
    lat_idx, lon_idx = parse_cell_id(f"cell_{m.group(1)}_{m.group(2)}")
    r = validate_radius_km(int(m.group(3)))
    return lat_idx, lon_idx, r


def compute_cell_bbox(lat_idx: int, lon_idx: int, radius_km: int) -> List[float]:
    """Compute [minLat, minLon, maxLat, maxLon] covering radius_km + margin around every corner of cell."""
    r = validate_radius_km(radius_km)
    cell_min_lat = lat_idx * GRID_STEP_DEG
    cell_max_lat = (lat_idx + 1) * GRID_STEP_DEG
    cell_min_lon = lon_idx * GRID_STEP_DEG
    cell_max_lon = (lon_idx + 1) * GRID_STEP_DEG

    center_lat = (cell_min_lat + cell_max_lat) / 2.0
    expand_km = r + CELL_MARGIN_KM
    dlat = expand_km / 110.574
    cos_lat = max(0.2, math.cos(math.radians(center_lat)))
    dlon = expand_km / (111.320 * cos_lat)

    min_lat = round(max(-85.0, cell_min_lat - dlat), 6)
    min_lon = round(max(-180.0, cell_min_lon - dlon), 6)
    max_lat = round(min(85.0, cell_max_lat + dlat), 6)
    max_lon = round(min(180.0, cell_max_lon + dlon), 6)
    return [min_lat, min_lon, max_lat, max_lon]


def safe_resolve_map_path(cache_dir: str, region_id: str) -> Path:
    """Resolve destination .map file path strictly inside cache_dir (blocks any traversal)."""
    validate_region_id(region_id)
    base = Path(cache_dir).resolve()
    candidate = (base / f"{region_id}.map").resolve()
    if not candidate.is_relative_to(base):
        raise ValueError("Path traversal detected")
    return candidate


def current_data_version() -> str:
    """Return active extract data_version tag (YYYY-MM monthly baseline or metadata version)."""
    meta_file = Path(MAPS_EXTRACT_DIR) / "extract_meta.json"
    if meta_file.exists():
        try:
            data = json.loads(meta_file.read_text(encoding="utf-8"))
            if data.get("data_version"):
                return str(data["data_version"])
        except Exception:
            pass
    return datetime.datetime.now(datetime.timezone.utc).strftime("india-%Y-%m")


def verify_mapsforge_file(path: Path) -> Tuple[bool, int, Optional[str]]:
    """Verify file exists, starts with 'mapsforge binary OSM', and compute (size, sha256)."""
    if not path.exists() or not path.is_file():
        return False, 0, None
    size = path.stat().st_size
    if size <= len(MAPSFORGE_MAGIC):
        return False, size, None
    h = hashlib.sha256()
    with path.open("rb") as f:
        header = f.read(len(MAPSFORGE_MAGIC))
        if header != MAPSFORGE_MAGIC:
            return False, size, None
        h.update(header)
        while True:
            chunk = f.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return True, size, h.hexdigest()


def check_and_increment_device_quota(db: Session, device_key: str) -> None:
    """Enforce per-device daily map generation/request quota cleanly via DB."""
    if MAPS_DEVICE_DAILY_QUOTA <= 0:
        return
    day_bucket = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%d")
    now = int(time.time())
    row = (
        db.query(MapDeviceQuotaModel)
        .filter(
            MapDeviceQuotaModel.device_key == device_key[:128],
            MapDeviceQuotaModel.day_bucket == day_bucket,
        )
        .first()
    )
    if row is None:
        row = MapDeviceQuotaModel(
            device_key=device_key[:128],
            day_bucket=day_bucket,
            request_count=1,
            updated_at=now,
        )
        db.add(row)
        db.commit()
        return

    if row.request_count >= MAPS_DEVICE_DAILY_QUOTA:
        raise HTTPException(
            status_code=status.HTTP_429_TOO_MANY_REQUESTS,
            detail=f"Daily map region quota exceeded ({MAPS_DEVICE_DAILY_QUOTA}/day per device)",
        )
    row.request_count += 1
    row.updated_at = now
    db.commit()


def enqueue_or_get_region(
    db: Session,
    cell: str,
    radius_km: int,
    device_key: str,
) -> Tuple[MapRegionModel, bool]:
    """
    Idempotently look up or enqueue a snapped map region build.
    Returns (region_model, newly_created_or_requeued).
    Never logs raw user coordinates.
    """
    lat_idx, lon_idx = parse_cell_id(cell)
    r = validate_radius_km(radius_km)
    region_id = f"cell_{lat_idx}_{lon_idx}_r{r}"
    now = int(time.time())
    version = current_data_version()

    existing = db.query(MapRegionModel).filter(MapRegionModel.id == region_id).first()
    if existing is not None:
        if existing.status == "ready" and existing.data_version == version:
            map_path = safe_resolve_map_path(MAPS_CACHE_DIR, region_id)
            if map_path.exists():
                existing.last_accessed_at = now
                existing.updated_at = now
                db.commit()
                db.refresh(existing)
                return existing, False
        elif existing.status in ("queued", "building"):
            return existing, False

    check_and_increment_device_quota(db, device_key)
    ok, reason = check_map_generator_readiness()
    if not ok:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail=reason,
        )
    bbox = compute_cell_bbox(lat_idx, lon_idx, r)
    expires_at = now + MAPS_TTL_SEC

    if existing is None:
        existing = MapRegionModel(
            id=region_id,
            cell_id=f"cell_{lat_idx}_{lon_idx}",
            radius_km=r,
            status="queued",
            bbox_min_lat=bbox[0],
            bbox_min_lon=bbox[1],
            bbox_max_lat=bbox[2],
            bbox_max_lon=bbox[3],
            file_rel_path=f"{region_id}.map",
            size_bytes=0,
            data_version=version,
            attempts=0,
            requested_by_device_id=device_key[:128],
            created_at=now,
            updated_at=now,
            last_accessed_at=now,
            expires_at=expires_at,
        )
        db.add(existing)
    else:
        existing.status = "queued"
        existing.error_message = None
        existing.bbox_min_lat = bbox[0]
        existing.bbox_min_lon = bbox[1]
        existing.bbox_max_lat = bbox[2]
        existing.bbox_max_lon = bbox[3]
        existing.data_version = version
        existing.attempts = 0
        existing.updated_at = now
        existing.last_accessed_at = now
        existing.expires_at = expires_at

    db.commit()
    db.refresh(existing)
    logger.info("Enqueued map region %s (radius=%dkm, version=%s)", region_id, r, version)
    return existing, True


def _execute_generator_job(region_id: str, bbox: List[float], dest_path: Path) -> Tuple[int, str]:
    """
    Invoke either the remote map-generator microservice (MAPS_GENERATOR_URL) or local CLI tools
    with strict argument lists (no shell=True) and timeout.
    """
    validate_region_id(region_id)
    dest_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_dest = dest_path.with_suffix(".map.tmp")
    if tmp_dest.exists():
        tmp_dest.unlink()

    if MAPS_GENERATOR_URL:
        payload = json.dumps(
            {
                "region_id": region_id,
                "bbox": [float(x) for x in bbox],
                "output_filename": dest_path.name,
            }
        ).encode("utf-8")
        req = urllib.request.Request(
            f"{MAPS_GENERATOR_URL.rstrip('/')}/build",
            data=payload,
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=MAPS_BUILD_TIMEOUT_SEC) as resp:
                if resp.status != 200:
                    raise RuntimeError(f"map-generator HTTP {resp.status}")
                meta = json.loads(resp.read().decode("utf-8"))
        except urllib.error.HTTPError as exc:
            err_body = exc.read().decode("utf-8", errors="ignore")[:300]
            raise RuntimeError(f"map-generator HTTP {exc.code}: {err_body}") from exc
        ok, size, sha = verify_mapsforge_file(dest_path)
        if not ok or not sha:
            raise RuntimeError("Generator container produced invalid or missing .map file")
        if meta.get("sha256") and meta["sha256"] != sha:
            raise RuntimeError("Generator SHA-256 mismatch")
        return size, sha

    # Local subprocess fallback (uses argument lists ONLY, shell=False)
    extract_file = Path(MAPS_EXTRACT_DIR) / f"{MAPS_COUNTRY}-latest.osm.pbf"
    if not extract_file.exists():
        raise FileNotFoundError(
            f"OSM extract not found at '{extract_file}'. Configure MAPS_GENERATOR_URL or download the {MAPS_COUNTRY} extract."
        )

    clipped_pbf = dest_path.with_suffix(".tmp.osm.pbf")
    try:
        min_lat, min_lon, max_lat, max_lon = [float(x) for x in bbox]
        for cmd_name, cmd in (
            (
                "osmium",
                [
                    "osmium",
                    "extract",
                    "-b",
                    f"{min_lon},{min_lat},{max_lon},{max_lat}",
                    "--strategy=complete_ways",
                    "-O",
                    "-o",
                    str(clipped_pbf),
                    str(extract_file),
                ],
            ),
            (
                "osmosis",
                [
                    "osmosis",
                    "--read-pbf",
                    f"file={clipped_pbf}",
                    "--mapfile-writer",
                    f"file={tmp_dest}",
                    f"bbox={min_lat},{min_lon},{max_lat},{max_lon}",
                    "type=hd",
                ],
            ),
        ):
            try:
                subprocess.run(
                    cmd,
                    check=True,
                    shell=False,
                    timeout=MAPS_BUILD_TIMEOUT_SEC,
                    capture_output=True,
                    text=True,
                )
            except subprocess.TimeoutExpired as exc:
                raise RuntimeError(f"{cmd_name} timed out after {MAPS_BUILD_TIMEOUT_SEC}s") from exc
            except subprocess.CalledProcessError as exc:
                err_tail = (exc.stderr or exc.stdout or "").strip()[-300:]
                raise RuntimeError(f"{cmd_name} failed (exit {exc.returncode}): {err_tail}") from exc
        ok, size, sha = verify_mapsforge_file(tmp_dest)
        if not ok or not sha:
            raise RuntimeError("osmosis produced invalid Mapsforge file")
        os.replace(tmp_dest, dest_path)
        return size, sha
    finally:
        for p in (clipped_pbf, tmp_dest):
            if p.exists():
                try:
                    p.unlink()
                except OSError:
                    pass


_DEFAULT_GENERATOR_RUNNER = _execute_generator_job


def local_extract_available() -> bool:
    """Return True when a country OSM extract is present on local disk."""
    return (Path(MAPS_EXTRACT_DIR) / f"{MAPS_COUNTRY}-latest.osm.pbf").exists()


def check_map_generator_readiness() -> Tuple[bool, str]:
    """Return (ready, reason) for serving new offline map region builds without silent hangs."""
    if _execute_generator_job is not _DEFAULT_GENERATOR_RUNNER:
        return True, "custom_runner"

    if MAPS_GENERATOR_URL:
        health_url = f"{MAPS_GENERATOR_URL.rstrip('/')}/health"
        try:
            with urllib.request.urlopen(urllib.request.Request(health_url, method="GET"), timeout=2.0) as resp:
                if resp.status != 200:
                    return False, f"Map generator unhealthy (HTTP {resp.status})"
                data = json.loads(resp.read().decode("utf-8"))
        except Exception as exc:
            return False, f"Map generator service unreachable at {MAPS_GENERATOR_URL}: {exc}"
        if not data.get("extract_present"):
            return (
                False,
                f"OSM extract '{MAPS_COUNTRY}-latest.osm.pbf' not seeded in map-generator volume. Run seed_extract.py first.",
            )
        return True, "generator_ready"

    extract_file = Path(MAPS_EXTRACT_DIR) / f"{MAPS_COUNTRY}-latest.osm.pbf"
    if not extract_file.exists():
        return (
            False,
            f"OSM extract '{extract_file}' not seeded and MAPS_GENERATOR_URL is not configured.",
        )
    if not shutil.which("osmium") or not shutil.which("osmosis"):
        return (
            False,
            "Map build CLI tools (osmium/osmosis) not installed and MAPS_GENERATOR_URL is not configured.",
        )
    return True, "local_ready"


def reap_stale_building_jobs(db: Session, timeout_sec: Optional[int] = None) -> int:
    """Recover jobs stuck in 'building' beyond MAPS_BUILD_TIMEOUT_SEC by retrying or marking failed."""
    effective_timeout = max(1, int(timeout_sec if timeout_sec is not None else MAPS_BUILD_TIMEOUT_SEC))
    cutoff = int(time.time()) - effective_timeout
    stale_jobs = (
        db.query(MapRegionModel)
        .filter(MapRegionModel.status == "building", MapRegionModel.updated_at < cutoff)
        .all()
    )
    if not stale_jobs:
        return 0
    now = int(time.time())
    for job in stale_jobs:
        try:
            dest_path = safe_resolve_map_path(MAPS_CACHE_DIR, job.id)
            for candidate in (dest_path, dest_path.with_suffix(".map.tmp")):
                if candidate.exists():
                    candidate.unlink()
        except Exception:
            pass
        job.status = "queued" if (job.attempts or 0) < MAX_BUILD_ATTEMPTS else "failed"
        job.error_message = f"Map build timed out after {effective_timeout}s"
        job.size_bytes = 0
        job.sha256 = None
        job.updated_at = now
    db.commit()
    logger.warning("Reaped %d stale map region build job(s)", len(stale_jobs))
    return len(stale_jobs)


def process_next_map_job(db: Session) -> Optional[str]:
    """Claim and build the oldest queued map region job with retries and failed-build cleanup."""
    reap_stale_building_jobs(db)
    job = (
        db.query(MapRegionModel)
        .filter(MapRegionModel.status == "queued")
        .order_by(MapRegionModel.created_at.asc())
        .first()
    )
    if job is None:
        return None

    now = int(time.time())
    claimed = (
        db.query(MapRegionModel)
        .filter(MapRegionModel.id == job.id, MapRegionModel.status == "queued")
        .update(
            {
                "status": "building",
                "attempts": (job.attempts or 0) + 1,
                "updated_at": now,
            },
            synchronize_session=False,
        )
    )
    db.commit()
    if claimed != 1:
        return None
    db.refresh(job)

    dest_path = safe_resolve_map_path(MAPS_CACHE_DIR, job.id)
    bbox = [job.bbox_min_lat, job.bbox_min_lon, job.bbox_max_lat, job.bbox_max_lon]
    try:
        size_bytes, sha256 = _execute_generator_job(job.id, bbox, dest_path)
        finish = int(time.time())
        job.status = "ready"
        job.size_bytes = size_bytes
        job.sha256 = sha256
        job.etag = f'"{sha256[:16]}"'
        job.error_message = None
        job.updated_at = finish
        job.last_accessed_at = finish
        job.expires_at = finish + MAPS_TTL_SEC
        db.commit()
        evict_lru_cache_if_needed(db)
        logger.info("Built map region %s (size=%d bytes)", job.id, size_bytes)
        return job.id
    except Exception as exc:
        err = str(exc)[:500]
        logger.warning("Map region build failed for %s (attempt %d): %s", job.id, job.attempts, err)
        if dest_path.exists():
            try:
                dest_path.unlink()
            except OSError:
                pass
        job.status = "queued" if job.attempts < MAX_BUILD_ATTEMPTS else "failed"
        job.error_message = err
        job.size_bytes = 0
        job.sha256 = None
        job.updated_at = int(time.time())
        db.commit()
        return job.id


def evict_lru_cache_if_needed(db: Session) -> List[str]:
    """Enforce MAPS_CACHE_MAX_BYTES disk budget by evicting oldest-accessed ready regions."""
    evicted: List[str] = []
    if MAPS_CACHE_MAX_BYTES <= 0:
        return evicted

    ready_regions = (
        db.query(MapRegionModel)
        .filter(MapRegionModel.status == "ready")
        .order_by(MapRegionModel.last_accessed_at.asc())
        .all()
    )
    total_bytes = sum(int(r.size_bytes or 0) for r in ready_regions)
    for region in ready_regions:
        if total_bytes <= MAPS_CACHE_MAX_BYTES:
            break
        try:
            p = safe_resolve_map_path(MAPS_CACHE_DIR, region.id)
            if p.exists():
                p.unlink()
        except Exception:
            pass
        total_bytes -= int(region.size_bytes or 0)
        region.status = "evicted"
        region.size_bytes = 0
        region.updated_at = int(time.time())
        evicted.append(region.id)

    if evicted:
        db.commit()
        logger.info("Evicted %d LRU map regions: %s", len(evicted), ", ".join(evicted))
    return evicted


def refresh_india_extract(force: bool = False) -> Dict[str, str]:
    """Download/refresh Geofabrik country extract atomically using If-Modified-Since."""
    extract_dir = Path(MAPS_EXTRACT_DIR)
    extract_dir.mkdir(parents=True, exist_ok=True)
    target = extract_dir / f"{MAPS_COUNTRY}-latest.osm.pbf"
    temp = extract_dir / f"{MAPS_COUNTRY}-latest.osm.pbf.tmp"
    meta_file = extract_dir / "extract_meta.json"

    headers = {"User-Agent": "NexusSupport-OfflineMaps/1.0"}
    prev_meta = {}
    if meta_file.exists():
        try:
            prev_meta = json.loads(meta_file.read_text(encoding="utf-8"))
        except Exception:
            prev_meta = {}
    if target.exists() and not force and prev_meta.get("last_modified"):
        headers["If-Modified-Since"] = prev_meta["last_modified"]

    req = urllib.request.Request(MAPS_PBF_SOURCE_URL, headers=headers, method="GET")
    try:
        with urllib.request.urlopen(req, timeout=300) as resp:
            if temp.exists():
                temp.unlink()
            with temp.open("wb") as out:
                while True:
                    chunk = resp.read(1024 * 1024)
                    if not chunk:
                        break
                    out.write(chunk)
            os.replace(temp, target)
            last_mod = resp.headers.get("Last-Modified") or datetime.datetime.now(datetime.timezone.utc).isoformat()
            ver = datetime.datetime.now(datetime.timezone.utc).strftime(f"{MAPS_COUNTRY}-%Y-%m-%d")
            meta_file.write_text(
                json.dumps({"country": MAPS_COUNTRY, "data_version": ver, "last_modified": last_mod, "size_bytes": target.stat().st_size}),
                encoding="utf-8",
            )
            return {"status": "updated", "data_version": ver, "path": str(target)}
    except urllib.error.HTTPError as e:
        if e.code == 304:
            return {"status": "not_modified", "data_version": prev_meta.get("data_version", current_data_version())}
        raise
    finally:
        if temp.exists():
            try:
                temp.unlink()
            except OSError:
                pass


def upsert_ready_region_for_test(
    db: Session,
    region_id: str,
    file_path: Path,
    size_bytes: int,
    last_accessed_at: int,
) -> MapRegionModel:
    """Helper strictly for deterministic unit tests."""
    lat_idx, lon_idx, r = validate_region_id(region_id)
    bbox = compute_cell_bbox(lat_idx, lon_idx, r)
    now = int(time.time())
    row = db.query(MapRegionModel).filter(MapRegionModel.id == region_id).first()
    if row is None:
        row = MapRegionModel(
            id=region_id,
            cell_id=f"cell_{lat_idx}_{lon_idx}",
            radius_km=r,
            status="ready",
            bbox_min_lat=bbox[0],
            bbox_min_lon=bbox[1],
            bbox_max_lat=bbox[2],
            bbox_max_lon=bbox[3],
            file_rel_path=file_path.name,
            size_bytes=size_bytes,
            sha256="0" * 64,
            etag='"test"',
            data_version=current_data_version(),
            created_at=now,
            updated_at=now,
            last_accessed_at=last_accessed_at,
            expires_at=now + MAPS_TTL_SEC,
        )
        db.add(row)
    else:
        row.status = "ready"
        row.size_bytes = size_bytes
        row.last_accessed_at = last_accessed_at
    db.commit()
    db.refresh(row)
    return row
