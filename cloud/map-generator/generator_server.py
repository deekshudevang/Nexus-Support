"""Non-root HTTP & CLI Mapsforge .map region builder microservice.

Runs osmium-tool 1.15.0 + osmosis 0.48.3 + mapsforge-map-writer 0.20.0
exclusively via strict argument lists (shell=False) with timeouts & path confinement.
"""

import hashlib
import json
import math
import os
import re
import subprocess
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Tuple

MAPS_DATA_DIR = Path(os.getenv("MAPS_DATA_DIR", "/app/maps_data")).resolve()
CACHE_DIR = (MAPS_DATA_DIR / "cache").resolve()
EXTRACT_DIR = (MAPS_DATA_DIR / "extracts").resolve()
COUNTRY = os.getenv("MAPS_COUNTRY", "india").strip().lower()
BUILD_TIMEOUT_SEC = int(os.getenv("MAPS_BUILD_TIMEOUT_SEC", "600"))
PORT = int(os.getenv("PORT", "8090"))

_REGION_RE = re.compile(r"^cell_(-?\d{1,5})_(-?\d{1,5})_r(\d{1,2})$")
MAPSFORGE_MAGIC = b"mapsforge binary OSM"


def build_map_from_pbf(region_id: str, bbox: Tuple[float, float, float, float], extract_path: Path, dest_path: Path) -> Tuple[int, str]:
    if not _REGION_RE.match(region_id):
        raise ValueError("Invalid region_id")
    if len(bbox) != 4:
        raise ValueError("bbox must contain 4 numbers [minLat, minLon, maxLat, maxLon]")

    min_lat, min_lon, max_lat, max_lon = [float(v) for v in bbox]
    if not all(math.isfinite(v) for v in (min_lat, min_lon, max_lat, max_lon)):
        raise ValueError("bbox values must be finite")
    if not (-90.0 <= min_lat < max_lat <= 90.0 and -180.0 <= min_lon < max_lon <= 180.0):
        raise ValueError("Invalid bbox bounds")

    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    resolved_dest = dest_path.resolve()
    if not resolved_dest.is_relative_to(CACHE_DIR):
        raise ValueError("Path traversal rejected")

    if not extract_path.exists():
        raise FileNotFoundError(f"Missing OSM extract: {extract_path}")

    job_token = uuid.uuid4().hex[:10]
    clipped_pbf = CACHE_DIR / f"{region_id}.{job_token}.tmp.osm.pbf"
    tmp_map = CACHE_DIR / f"{region_id}.{job_token}.tmp.map"
    for p in (clipped_pbf, tmp_map):
        if p.exists():
            p.unlink()

    try:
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
                    str(extract_path),
                ],
            ),
            (
                "osmosis",
                [
                    "osmosis",
                    "--read-pbf",
                    f"file={clipped_pbf}",
                    "--mapfile-writer",
                    f"file={tmp_map}",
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
                    timeout=BUILD_TIMEOUT_SEC,
                    capture_output=True,
                    text=True,
                )
            except subprocess.TimeoutExpired as exc:
                raise TimeoutError(f"{cmd_name} timed out after {BUILD_TIMEOUT_SEC}s") from exc
            except subprocess.CalledProcessError as exc:
                err_tail = (exc.stderr or exc.stdout or "").strip()[-300:]
                raise RuntimeError(f"{cmd_name} failed (exit {exc.returncode}): {err_tail}") from exc
        raw_head = tmp_map.read_bytes()[: len(MAPSFORGE_MAGIC)]
        if raw_head != MAPSFORGE_MAGIC:
            raise RuntimeError("Generated file failed Mapsforge magic header check")
        h = hashlib.sha256()
        with tmp_map.open("rb") as f:
            while True:
                chunk = f.read(65536)
                if not chunk:
                    break
                h.update(chunk)
        sha = h.hexdigest()
        size = tmp_map.stat().st_size
        os.replace(tmp_map, resolved_dest)
        return size, sha
    finally:
        for p in (clipped_pbf, tmp_map):
            if p.exists():
                try:
                    p.unlink()
                except OSError:
                    pass


class Handler(BaseHTTPRequestHandler):
    def log_message(self, format, *args):
        # Suppress verbose access logs containing region metadata
        pass

    def _send_json(self, code: int, payload: dict):
        body = json.dumps(payload).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/health":
            extract_file = EXTRACT_DIR / f"{COUNTRY}-latest.osm.pbf"
            meta_file = EXTRACT_DIR / "extract_meta.json"
            data_version = None
            if meta_file.exists():
                try:
                    data_version = json.loads(meta_file.read_text(encoding="utf-8")).get("data_version")
                except Exception:
                    data_version = None
            self._send_json(
                200,
                {
                    "status": "ok",
                    "country": COUNTRY,
                    "extract_present": extract_file.exists(),
                    "data_version": data_version,
                },
            )
            return
        self._send_json(404, {"detail": "Not found"})

    def do_POST(self):
        if self.path != "/build":
            self._send_json(404, {"detail": "Not found"})
            return
        try:
            raw_len = int(self.headers.get("Content-Length", "0"))
            if raw_len <= 0 or raw_len > 16384:
                self._send_json(400, {"detail": "Invalid Content-Length"})
                return
            req = json.loads(self.rfile.read(raw_len).decode("utf-8"))
            region_id = str(req["region_id"])
            bbox = tuple(float(x) for x in req["bbox"])
            extract_file = EXTRACT_DIR / f"{COUNTRY}-latest.osm.pbf"
            dest = CACHE_DIR / f"{region_id}.map"
            size, sha = build_map_from_pbf(region_id, bbox, extract_file, dest)
            self._send_json(200, {"region_id": region_id, "size_bytes": size, "sha256": sha})
        except FileNotFoundError as e:
            self._send_json(503, {"detail": str(e)[:400]})
        except TimeoutError as e:
            self._send_json(504, {"detail": str(e)[:400]})
        except ValueError as e:
            self._send_json(400, {"detail": str(e)[:400]})
        except Exception as e:
            self._send_json(500, {"detail": str(e)[:400]})


if __name__ == "__main__":
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    EXTRACT_DIR.mkdir(parents=True, exist_ok=True)
    ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
