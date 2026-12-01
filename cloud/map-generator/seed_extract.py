"""Seed & monthly-refresh OSM country extract (.osm.pbf) with atomic swap and preset prebuilding."""

import argparse
import datetime
import json
import os
import sys
import urllib.error
import urllib.request
from pathlib import Path

from generator_server import COUNTRY, EXTRACT_DIR, MAPS_DATA_DIR, CACHE_DIR, build_map_from_pbf


DEFAULT_PBF_URLS = {
    "india": "https://download.geofabrik.de/asia/india-latest.osm.pbf",
}

PRESET_CELL_BBOXES = {
    "bengaluru": ("cell_162_969_r20", (12.76, 77.38, 13.24, 77.82)),
    "mumbai": ("cell_238_910_r20", (18.88, 72.64, 19.36, 73.12)),
    "delhi": ("cell_357_965_r20", (28.40, 76.98, 28.88, 77.46)),
}


def seed_country_extract(
    extract_dir: Path = EXTRACT_DIR,
    country: str = COUNTRY,
    source_url: str = "",
    force: bool = False,
) -> dict:
    extract_dir.mkdir(parents=True, exist_ok=True)
    c_slug = country.strip().lower()
    url = source_url or os.getenv(
        "MAPS_PBF_SOURCE_URL",
        DEFAULT_PBF_URLS.get(c_slug, f"https://download.geofabrik.de/asia/{c_slug}-latest.osm.pbf"),
    )
    target = extract_dir / f"{c_slug}-latest.osm.pbf"
    temp = extract_dir / f"{c_slug}-latest.osm.pbf.tmp"
    meta_file = extract_dir / "extract_meta.json"

    prev_meta = {}
    if meta_file.exists():
        try:
            prev_meta = json.loads(meta_file.read_text(encoding="utf-8"))
        except Exception:
            prev_meta = {}

    headers = {"User-Agent": "NexusSupport-OfflineMaps/1.0"}
    if target.exists() and not force and prev_meta.get("last_modified"):
        headers["If-Modified-Since"] = str(prev_meta["last_modified"])

    req = urllib.request.Request(url, headers=headers, method="GET")
    try:
        with urllib.request.urlopen(req, timeout=600) as resp:
            if temp.exists():
                temp.unlink()
            with temp.open("wb") as out:
                while True:
                    chunk = resp.read(1024 * 1024)
                    if not chunk:
                        break
                    out.write(chunk)
            if temp.stat().st_size == 0:
                raise RuntimeError(f"Downloaded empty PBF file from {url}")
            os.replace(temp, target)
            last_mod = resp.headers.get("Last-Modified") or datetime.datetime.now(datetime.timezone.utc).isoformat()
            data_version = datetime.datetime.now(datetime.timezone.utc).strftime(f"{c_slug}-%Y-%m-%d")
            meta = {
                "country": c_slug,
                "data_version": data_version,
                "last_modified": last_mod,
                "source_url": url,
                "size_bytes": target.stat().st_size,
            }
            meta_file.write_text(json.dumps(meta, indent=2), encoding="utf-8")
            return {"status": "updated", **meta}
    except urllib.error.HTTPError as exc:
        if exc.code == 304:
            return {"status": "not_modified", **prev_meta}
        raise
    finally:
        if temp.exists():
            try:
                temp.unlink()
            except OSError:
                pass


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description="Seed or refresh country OSM PBF extract.")
    parser.add_argument("--country", default=COUNTRY)
    parser.add_argument("--url", default="")
    parser.add_argument("--force", action="store_true")
    parser.add_argument("--prebuild-presets", action="store_true")
    args = parser.parse_args(argv)

    result = seed_country_extract(
        extract_dir=MAPS_DATA_DIR / "extracts",
        country=args.country,
        source_url=args.url,
        force=args.force,
    )
    print(json.dumps(result))
    if args.prebuild_presets:
        extract_file = (MAPS_DATA_DIR / "extracts") / f"{args.country.strip().lower()}-latest.osm.pbf"
        for name, (region_id, bbox) in PRESET_CELL_BBOXES.items():
            dest = CACHE_DIR / f"{region_id}.map"
            size, sha = build_map_from_pbf(region_id, bbox, extract_file, dest)
            print(json.dumps({"preset": name, "region_id": region_id, "size_bytes": size, "sha256": sha}))
    return 0


if __name__ == "__main__":
    sys.exit(main())
