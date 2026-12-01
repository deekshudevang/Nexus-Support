"""Tests for C1 map extract seeding, 503 fail-closed readiness, generator server HTTP contract, and timeout reaping."""

import hashlib
import importlib.util
import json
import os
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from fastapi.testclient import TestClient

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from main import app  # noqa: E402
from app.core.database import SessionLocal  # noqa: E402
from app.models.map_region import MapDeviceQuotaModel, MapRegionModel  # noqa: E402
from app.services import map_region_service  # noqa: E402

MAP_GEN_DIR = Path(__file__).resolve().parent.parent / "map-generator"

GW_HEADERS = {
    "Authorization": "Bearer meshlink_gw_dev_secret",
    "X-Gateway-Key": "meshlink_gw_dev_secret",
    "X-Device-Id": "android-c1-map-dev",
}


def _load_map_gen_module(name: str):
    if str(MAP_GEN_DIR) not in sys.path:
        sys.path.insert(0, str(MAP_GEN_DIR))
    spec = importlib.util.spec_from_file_location(name, str(MAP_GEN_DIR / f"{name}.py"))
    mod = importlib.util.module_from_spec(spec)
    assert spec and spec.loader
    spec.loader.exec_module(mod)
    return mod


def test_missing_extract_returns_503_but_cached_ready_still_serves_200(tmp_path, monkeypatch):
    monkeypatch.setattr(map_region_service, "MAPS_GENERATOR_URL", "")
    monkeypatch.setattr(map_region_service, "MAPS_EXTRACT_DIR", str(tmp_path / "extracts"))
    monkeypatch.setattr(map_region_service, "MAPS_CACHE_DIR", str(tmp_path / "cache"))

    with SessionLocal() as db:
        db.query(MapRegionModel).delete()
        db.query(MapDeviceQuotaModel).delete()
        db.commit()

    client = TestClient(app)

    r_health = client.get("/api/v1/maps/health", headers=GW_HEADERS)
    assert r_health.status_code == 200
    assert r_health.json()["generator_ready"] is False

    r_miss = client.post("/api/v1/maps/regions", headers=GW_HEADERS, json={"cell": "cell_162_969", "radius_km": 10})
    assert r_miss.status_code == 503
    assert "extract" in r_miss.json()["detail"].lower()

    # Pre-cached ready map region still returns 200 OK even while generator is unavailable
    cache_dir = tmp_path / "cache"
    cache_dir.mkdir(parents=True, exist_ok=True)
    cached_file = cache_dir / "cell_162_969_r10.map"
    cached_file.write_bytes(b"mapsforge binary OSM\x00\x00\x00\x05" + b"CACHED" * 16)
    with SessionLocal() as db:
        map_region_service.upsert_ready_region_for_test(
            db, "cell_162_969_r10", cached_file, cached_file.stat().st_size, int(time.time())
        )

    r_cached = client.post("/api/v1/maps/regions", headers=GW_HEADERS, json={"cell": "cell_162_969", "radius_km": 10})
    assert r_cached.status_code == 200
    assert r_cached.json()["status"] == "ready"


def test_map_generator_server_and_seed_extract_end_to_end(tmp_path, monkeypatch):
    gen_mod = _load_map_gen_module("generator_server")
    seed_mod = _load_map_gen_module("seed_extract")

    data_dir = tmp_path / "maps_data"
    cache_dir = data_dir / "cache"
    extract_dir = data_dir / "extracts"
    monkeypatch.setattr(gen_mod, "MAPS_DATA_DIR", data_dir)
    monkeypatch.setattr(gen_mod, "CACHE_DIR", cache_dir)
    monkeypatch.setattr(gen_mod, "EXTRACT_DIR", extract_dir)
    monkeypatch.setattr(gen_mod, "COUNTRY", "india")

    # Start fake Geofabrik HTTP mirror on loopback
    fake_pbf_bytes = b"PBF_TEST_EXTRACT_HEADER_0123456789" * 4

    class MirrorHandler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            if self.headers.get("If-Modified-Since") == "Wed, 01 Jan 2025 00:00:00 GMT":
                self.send_response(304)
                self.end_headers()
                return
            self.send_response(200)
            self.send_header("Last-Modified", "Wed, 01 Jan 2025 00:00:00 GMT")
            self.send_header("Content-Length", str(len(fake_pbf_bytes)))
            self.end_headers()
            self.wfile.write(fake_pbf_bytes)

    mirror = ThreadingHTTPServer(("127.0.0.1", 0), MirrorHandler)
    gen_server = ThreadingHTTPServer(("127.0.0.1", 0), gen_mod.Handler)
    t1 = threading.Thread(target=mirror.serve_forever, daemon=True)
    t2 = threading.Thread(target=gen_server.serve_forever, daemon=True)
    t1.start()
    t2.start()

    try:
        gen_url = f"http://127.0.0.1:{gen_server.server_address[1]}"
        mirror_url = f"http://127.0.0.1:{mirror.server_address[1]}/india-latest.osm.pbf"

        monkeypatch.setattr(map_region_service, "MAPS_GENERATOR_URL", gen_url)
        monkeypatch.setattr(map_region_service, "MAPS_CACHE_DIR", str(cache_dir))
        monkeypatch.setattr(map_region_service, "MAPS_EXTRACT_DIR", str(extract_dir))

        with SessionLocal() as db:
            db.query(MapRegionModel).delete()
            db.query(MapDeviceQuotaModel).delete()
            db.commit()

        client = TestClient(app)

        # Before extract seeding -> 503 Service Unavailable
        r_no_extract = client.post("/api/v1/maps/regions", headers=GW_HEADERS, json={"cell": "cell_162_969", "radius_km": 10})
        assert r_no_extract.status_code == 503
        assert "not seeded" in r_no_extract.json()["detail"].lower()

        # Seed extract + verify 304 conditional refresh
        res_seed = seed_mod.seed_country_extract(extract_dir=extract_dir, country="india", source_url=mirror_url)
        assert res_seed["status"] == "updated"
        res_304 = seed_mod.seed_country_extract(extract_dir=extract_dir, country="india", source_url=mirror_url)
        assert res_304["status"] == "not_modified"

        # Patch only the external osmosis/osmium binary call inside generator_server.subprocess.run
        expected_map = b"mapsforge binary OSM\x00\x00\x00\x05" + b"OSM_VECTOR_TILE" * 32

        def fake_subprocess_run(cmd, **kwargs):
            for arg in cmd:
                if arg.startswith("file=") and arg.endswith(".tmp.map"):
                    Path(arg[5:]).write_bytes(expected_map)
            return None

        monkeypatch.setattr(gen_mod.subprocess, "run", fake_subprocess_run)

        r_ok = client.post("/api/v1/maps/regions", headers=GW_HEADERS, json={"cell": "cell_162_969", "radius_km": 10})
        assert r_ok.status_code in (200, 202)
        with SessionLocal() as db:
            map_region_service.process_next_map_job(db)

        r_st = client.get("/api/v1/maps/regions/cell_162_969_r10", headers=GW_HEADERS)
        assert r_st.status_code == 200
        assert r_st.json()["status"] == "ready"
        assert r_st.json()["sha256"] == hashlib.sha256(expected_map).hexdigest()
    finally:
        mirror.shutdown()
        mirror.server_close()
        gen_server.shutdown()
        gen_server.server_close()


def test_stale_building_job_timeout_reaper_and_retry(tmp_path, monkeypatch):
    monkeypatch.setattr(map_region_service, "MAPS_CACHE_DIR", str(tmp_path))
    monkeypatch.setattr(map_region_service, "_execute_generator_job", lambda *a, **k: (100, "a" * 64))

    now = int(time.time())
    with SessionLocal() as db:
        db.query(MapRegionModel).delete()
        stale_1 = MapRegionModel(
            id="cell_10_10_r10",
            cell_id="cell_10_10",
            radius_km=10,
            status="building",
            bbox_min_lat=0.8,
            bbox_min_lon=0.8,
            bbox_max_lat=1.0,
            bbox_max_lon=1.0,
            attempts=1,
            created_at=now - 2000,
            updated_at=now - 1000,
            last_accessed_at=now - 1000,
        )
        stale_2 = MapRegionModel(
            id="cell_11_11_r10",
            cell_id="cell_11_11",
            radius_km=10,
            status="building",
            bbox_min_lat=0.9,
            bbox_min_lon=0.9,
            bbox_max_lat=1.1,
            bbox_max_lon=1.1,
            attempts=map_region_service.MAX_BUILD_ATTEMPTS,
            created_at=now - 2000,
            updated_at=now - 1000,
            last_accessed_at=now - 1000,
        )
        db.add(stale_1)
        db.add(stale_2)
        db.commit()

        reaped = map_region_service.reap_stale_building_jobs(db, timeout_sec=60)
        assert reaped == 2

        db.refresh(stale_1)
        db.refresh(stale_2)
        assert stale_1.status == "queued"
        assert stale_2.status == "failed"
        assert "timed out" in (stale_2.error_message or "").lower()

    client = TestClient(app)
    try:
        r_retry = client.post("/api/v1/maps/regions/cell_11_11_r10/retry", headers=GW_HEADERS)
        assert r_retry.status_code == 200
        assert r_retry.json()["status"] in ("queued", "ready")
    finally:
        with SessionLocal() as db:
            db.query(MapRegionModel).delete()
            db.query(MapDeviceQuotaModel).delete()
            db.commit()
