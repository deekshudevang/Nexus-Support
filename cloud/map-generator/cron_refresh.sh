#!/bin/sh
set -eu
echo "[map-generator] Running extract refresh check at $(date -u +%Y-%m-%dT%H:%M:%SZ)"
exec python3 /app/seed_extract.py --country "${MAPS_COUNTRY:-india}" "$@"
