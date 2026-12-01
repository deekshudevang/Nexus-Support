# MeshLink Sustained HTTP + WebSocket Load Benchmark (C6)

Reproducible load harness testing SOS ingest (`POST /api/v1/sync/sos` w/ PostGIS spatial dedup), incident reads (`GET /api/v1/incidents`), and live WebSocket alert fan-out (`/ws/alerts` w/ Redis Pub/Sub).

## Usage
```bash
# Against local Docker Postgres + Redis (spawns Uvicorn automatically)
python tests/load/load_test.py --spawn-server --duration 15 --concurrency 8 --ws-clients 8

# Against staging/deployed backend
python tests/load/load_test.py --base-url https://staging.example.org --duration 30 --concurrency 16 --ws-clients 20
```

## Measured Baseline (2026-12-01, live Postgres+PostGIS + Redis)
- Duration: `12.39s` | Concurrency: `8 HTTP` + `8 WS clients`
- Requests: `308` (`24.86 req/s`), HTTP errors: `0` (`0.0%`)
- Latency: `p50=310.74ms`, `p95=527.79ms`, `p99=640.73ms`
- WebSocket broadcasts received across connected clients: `1616` (`0` WS errors)
