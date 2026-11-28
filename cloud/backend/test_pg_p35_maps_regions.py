"""TDD suite for Phase 2: Map Region Generation, Snapping, Security, Quotas, Range Download & LRU Eviction."""

import hashlib
import os
import sys
import tempfile
import time
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from main import app  # noqa: E402
from app.core.database import SessionLocal  # noqa: E402
from app.services import map_region_service  # noqa: E402


GW_HEADERS = {
    "Authorization": "Bearer meshlink_gw_dev_secret",
    "X-Gateway-Key": "meshlink_gw_dev_secret",
    "X-Device-Id": "android-dev-map-01",
}


def test_grid_snapping_covers_every_point_inside_cell_by_full_radius():
    lat, lon = 12.9716, 77.5946
    cell = map_region_service.snap_to_cell(lat, lon)
    assert cell.startswith("cell_")
    lat_idx, lon_idx = map_region_service.parse_cell_id(cell)
    bbox = map_region_service.compute_cell_bbox(lat_idx, lon_idx, radius_km=20)
    min_lat, min_lon, max_lat, max_lon = bbox

    # Cell corners must sit at least ~20km inside bbox
    c_min_lat = lat_idx * map_region_service.GRID_STEP_DEG
    c_max_lat = (lat_idx + 1) * map_region_service.GRID_STEP_DEG
    c_min_lon = lon_idx * map_region_service.GRID_STEP_DEG
    c_max_lon = (lon_idx + 1) * map_region_service.GRID_STEP_DEG

    assert min_lat < c_min_lat
    assert max_lat > c_max_lat
    assert min_lon < c_min_lon
    assert max_lon > c_max_lon
    # Lat margin >= 20 / 111.0 deg on both N and S edges of the cell
    assert (c_min_lat - min_lat) * 110.5 >= 20.0
    assert (max_lat - c_max_lat) * 110.5 >= 20.0


def test_input_validation_and_privacy_rejects_raw_coords_and_bad_radius():
    client = TestClient(app)

    # Unauthenticated rejected
    r_unauth = client.post("/api/v1/maps/regions", json={"cell": "cell_162_969", "radius_km": 20})
    assert r_unauth.status_code == 401

    # Raw coordinates forbidden for privacy (extra fields rejected)
    r_raw = client.post(
        "/api/v1/maps/regions",
        headers=GW_HEADERS,
        json={"cell": "cell_162_969", "radius_km": 20, "latitude": 12.97, "longitude": 77.59},
    )
    assert r_raw.status_code == 422

    # Out-of-range radius (must be 5..30 km)
    for bad_r in [4, 31, -5, 100]:
        r_bad = client.post(
            "/api/v1/maps/regions",
            headers=GW_HEADERS,
            json={"cell": "cell_162_969", "radius_km": bad_r},
        )
        assert r_bad.status_code == 422

    # Malformed / traversal cell rejected
    for bad_cell in ["../etc/passwd", "cell_abc_123", "cell_999999_1", ""]:
        r_cell = client.post(
            "/api/v1/maps/regions",
            headers=GW_HEADERS,
            json={"cell": bad_cell, "radius_km": 20},
        )
        assert r_cell.status_code == 422


def test_path_traversal_rejected_on_status_and_download():
    client = TestClient(app)
    for malicious in ["..%2F..%2Fetc%2Fpasswd", "bad..id", "cell_1_1_r20/../secret"]:
        r_dl = client.get(f"/api/v1/maps/regions/{malicious}/download", headers=GW_HEADERS)
        assert r_dl.status_code in (400, 404, 422)


def test_idempotent_creation_and_http_range_resume_download(tmp_path, monkeypatch):
    monkeypatch.setenv("MAPS_CACHE_DIR", str(tmp_path))
    monkeypatch.setattr(map_region_service, "MAPS_CACHE_DIR", str(tmp_path))
    client = TestClient(app)

    sample_payload = b"mapsforge binary OSM\x00\x00\x00\x05" + (b"TILE_DATA_0123456789" * 50)
    expected_sha = hashlib.sha256(sample_payload).hexdigest()

    def fake_build_runner(region_id: str, bbox, dest_path: Path):
        dest_path.parent.mkdir(parents=True, exist_ok=True)
        dest_path.write_bytes(sample_payload)
        return len(sample_payload), expected_sha

    monkeypatch.setattr(map_region_service, "_execute_generator_job", fake_build_runner)

    r1 = client.post(
        "/api/v1/maps/regions",
        headers=GW_HEADERS,
        json={"cell": "cell_162_969", "radius_km": 20},
    )
    assert r1.status_code in (200, 202)
    body1 = r1.json()
    region_id = body1["region_id"]
    assert region_id == "cell_162_969_r20"

    # Trigger background worker tick explicitly in test
    with SessionLocal() as db:
        map_region_service.process_next_map_job(db)

    r_status = client.get(f"/api/v1/maps/regions/{region_id}", headers=GW_HEADERS)
    assert r_status.status_code == 200
    st = r_status.json()
    assert st["status"] == "ready"
    assert st["size_bytes"] == len(sample_payload)
    assert st["sha256"] == expected_sha

    # Duplicate request is idempotent
    r2 = client.post(
        "/api/v1/maps/regions",
        headers=GW_HEADERS,
        json={"cell": "cell_162_969", "radius_km": 20},
    )
    assert r2.status_code == 200
    assert r2.json()["status"] == "ready"

    # Full download
    r_full = client.get(f"/api/v1/maps/regions/{region_id}/download", headers=GW_HEADERS)
    assert r_full.status_code == 200
    assert r_full.content == sample_payload
    assert r_full.headers.get("etag")
    assert int(r_full.headers["content-length"]) == len(sample_payload)

    # HTTP Range resume
    r_part = client.get(
        f"/api/v1/maps/regions/{region_id}/download",
        headers={**GW_HEADERS, "Range": "bytes=10-49"},
    )
    assert r_part.status_code == 206
    assert r_part.content == sample_payload[10:50]
    assert r_part.headers["content-range"] == f"bytes 10-49/{len(sample_payload)}"


def test_per_device_quota_enforced(tmp_path, monkeypatch):
    from app.models.map_region import MapDeviceQuotaModel, MapRegionModel

    monkeypatch.setattr(map_region_service, "MAPS_CACHE_DIR", str(tmp_path))
    monkeypatch.setattr(map_region_service, "MAPS_DEVICE_DAILY_QUOTA", 2)
    monkeypatch.setattr(map_region_service, "_execute_generator_job", lambda *a, **k: (0, ""))

    with SessionLocal() as db:
        db.query(MapRegionModel).delete()
        db.query(MapDeviceQuotaModel).delete()
        db.commit()

    client = TestClient(app)
    hdrs = {**GW_HEADERS, "X-Device-Id": f"quota-dev-{int(time.time())}"}
    assert client.post("/api/v1/maps/regions", headers=hdrs, json={"cell": "cell_160_960", "radius_km": 10}).status_code in (200, 202)
    assert client.post("/api/v1/maps/regions", headers=hdrs, json={"cell": "cell_161_961", "radius_km": 10}).status_code in (200, 202)
    r3 = client.post("/api/v1/maps/regions", headers=hdrs, json={"cell": "cell_162_962", "radius_km": 10})
    assert r3.status_code == 429


def test_lru_cache_eviction_removes_oldest_accessed_region(tmp_path, monkeypatch):
    from app.models.map_region import MapRegionModel

    monkeypatch.setattr(map_region_service, "MAPS_CACHE_DIR", str(tmp_path))
    monkeypatch.setattr(map_region_service, "MAPS_CACHE_MAX_BYTES", 120)

    with SessionLocal() as db:
        db.query(MapRegionModel).delete()
        db.commit()
        f1 = tmp_path / "cell_10_10_r5.map"
        f2 = tmp_path / "cell_11_11_r5.map"
        f1.write_bytes(b"A" * 80)
        f2.write_bytes(b"B" * 80)
        now = int(time.time())
        map_region_service.upsert_ready_region_for_test(db, "cell_10_10_r5", f1, 80, last_accessed_at=now - 500)
        map_region_service.upsert_ready_region_for_test(db, "cell_11_11_r5", f2, 80, last_accessed_at=now - 10)
        evicted = map_region_service.evict_lru_cache_if_needed(db)
        assert "cell_10_10_r5" in evicted
        assert not f1.exists()
        assert f2.exists()


def test_job_failure_retries_cleanly_and_invalid_range_returns_416(tmp_path, monkeypatch):
    from app.models.map_region import MapRegionModel

    monkeypatch.setattr(map_region_service, "MAPS_CACHE_DIR", str(tmp_path))
    client = TestClient(app)

    with SessionLocal() as db:
        db.query(MapRegionModel).delete()
        db.commit()

    def failing_builder(*args, **kwargs):
        raise RuntimeError("osmosis temporary OOM")

    monkeypatch.setattr(map_region_service, "_execute_generator_job", failing_builder)

    r = client.post(
        "/api/v1/maps/regions",
        headers={**GW_HEADERS, "X-Device-Id": "retry-dev-1"},
        json={"cell": "cell_238_966", "radius_km": 15},
    )
    assert r.status_code in (200, 202)
    rid = r.json()["region_id"]

    with SessionLocal() as db:
        # Attempt 1 retries back to queued
        map_region_service.process_next_map_job(db)
        st1 = db.query(MapRegionModel).filter(MapRegionModel.id == rid).first()
        assert st1.status == "queued"
        assert st1.attempts == 1
        # Attempt 2 transitions to failed
        map_region_service.process_next_map_job(db)
        st2 = db.query(MapRegionModel).filter(MapRegionModel.id == rid).first()
        assert st2.status == "failed"
        assert "OOM" in (st2.error_message or "")

        # Verify 416 on bad Range for a ready region
        sample = b"mapsforge binary OSM\x00\x00\x00\x05" + b"X" * 32
        p = tmp_path / "cell_239_966_r5.map"
        p.write_bytes(sample)
        map_region_service.upsert_ready_region_for_test(db, "cell_239_966_r5", p, len(sample), last_accessed_at=int(time.time()))

    r_bad_range = client.get(
        "/api/v1/maps/regions/cell_239_966_r5/download",
        headers={**GW_HEADERS, "Range": "bytes=999999-1000005"},
    )
    assert r_bad_range.status_code == 416
