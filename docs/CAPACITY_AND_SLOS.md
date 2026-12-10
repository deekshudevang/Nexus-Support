# Nexus Support — Service Level Objectives (SLOs) & Measured Capacity

## 1. Service Level Objectives (SLOs)

| SLO Name | Target | Measurement / PromQL Signal | Alert Rule |
|---|---|---|---|
| **SOS Ingest Latency** | `p95 <= 250 ms` over `5m` | `histogram_quantile(0.95, sum(rate(meshlink_sos_ingest_duration_seconds_bucket[5m])) by (le))` | `MeshLinkSosIngestLatencySloBreach` |
| **SOS Ingest Availability** | `>= 99.9%` non-5xx (`error_rate <= 0.1%`) | `sum(rate(meshlink_sos_ingest_total{outcome="error"}[5m])) / clamp_min(sum(rate(meshlink_sos_ingest_total[5m])), 1e-6)` | `MeshLinkSosIngestAvailabilitySloBreach` |
| **WebSocket Alert Delivery** | `p95 <= 500 ms` over `5m` | `histogram_quantile(0.95, sum(rate(meshlink_ws_delivery_duration_seconds_bucket[5m])) by (le))` | `MeshLinkWsDeliveryLatencySloBreach` |
| **Backup Freshness (RPO)** | Verified snapshot `<= 1h` (DR runbook target `<= 15m` during active ops) | `(time() - meshlink_backup_last_success_timestamp_seconds) > 3600` | `MeshLinkBackupStaleOrMissing` |
| **Database / Redis Readiness** | `100%` dependency probe up (`/readyz`) | `meshlink_dependency_up{component=~"postgres|redis"} == 0` | `MeshLinkDependencyDown` |

Dashboards & provisioning live under [`ops/grafana/`](file:///c:/Users/deeks/NEXUS%20SUPPORT/ops/grafana/dashboards/meshlink-slo-overview.json); alert definitions live in [`cloud/monitoring/prometheus-alerts.yml`](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/monitoring/prometheus-alerts.yml) and [`ops/alerts/meshlink-slos.yml`](file:///c:/Users/deeks/NEXUS%20SUPPORT/ops/alerts/meshlink-slos.yml), each linked directly to triage steps in [`docs/runbook.md`](file:///c:/Users/deeks/NEXUS%20SUPPORT/docs/runbook.md#production-alerts--slo-runbook).

---

## 2. Measured Load & Soak Baseline (Evidence)

- **Runner Command:**
  ```bash
  python cloud/backend/benchmark_load_capacity.py --num-sos 200 --num-acks 100 --num-incidents 50 --concurrent-sos 160 --concurrency 8 --soak-seconds 20 --ws-subscribers 25 --ws-samples 50 --output cloud/backend/benchmark_results.json
  ```
- **Artifact:** [`docs/evidence/backend_load_soak_2026-12-10.json`](file:///c:/Users/deeks/NEXUS%20SUPPORT/docs/evidence/backend_load_soak_2026-12-10.json)
- **Measured Environment:**
  - Timestamp: `2026-12-10T16:19:40Z`
  - Host: `Windows-11-10.0.26300-SP0` (`22` logical CPUs, Python `3.14.6`)
  - Runtime Mode: `in_process_asgi` against isolated temporary `sqlite` WAL database (`RATE_LIMIT_REQUESTS=100000`)

### Observed Results

| Workload | Samples | Throughput | p50 (ms) | p95 (ms) | p99 (ms) | Error Rate |
|---|---:|---:|---:|---:|---:|---:|
| Sequential SOS Ingest (`POST /api/sync/sos`) | 200 | `8.06 req/s` | `43.12` | `75.33` | `3087.35` | `0.0%` |
| Concurrent SOS Load (`concurrency=8`, `POST /api/v1/sync/sos`) | 160 | `7.99 req/s` | `387.46` | `3397.70` | `3407.52` | `0.0%` |
| Authenticated SOS ACK (`POST /api/v1/sos/{id}/ack`) | 100 | — | `18.70` | `24.22` | `113.33` | `0.0%` |
| Incident Creation (`POST /api/v1/incidents`) | 50 | — | `10.04` | `17.71` | `1641.21` | `0.0%` |
| Responder Dispatch (`POST /api/v1/incidents/{id}/assignments`) | 50 | — | `11.49` | `16.84` | `24.98` | `0.0%` |
| WebSocket Fan-Out (`25` subscribers, `1,250` deliveries) | 50 | — | `0.113` | `0.135` | `0.205` | `0.0%` |
| Sustained Soak (`20.365s`, mixed SOS ingest + `/healthz` + live WS) | 144 cycles (`288` HTTP + `288` WS) | `14.14 req/s` | `455.03` | `3437.10` | `3441.92` | `0.0%` (`0` errors) |

### Soak Memory Stability (`K32GetProcessMemoryInfo` OS Working Set)
- `start_rss_mb`: `170.30 MiB`
- `peak_rss_mb`: `180.71 MiB`
- `end_rss_mb`: `180.71 MiB`
- `rss_delta_mb`: `+10.41 MiB` across `288` requests and `288` live WS broadcasts (`0` errors)

---

## 3. Honest Boundaries & Production Validation Gate

1. **SQLite WAL vs PostgreSQL 16 + PostGIS:** Sequential SOS ingestion (`p95 = 75.33 ms`) meets the `250 ms` SLO on local SQLite WAL, whereas `8`-worker concurrent writes hit SQLite single-writer lock serialization and periodic `~3.0 s` WAL checkpoint/flush tails (`p95 = 3397.70 ms`, `0` errors). Production enforces `ENVIRONMENT=production` -> PostgreSQL 16 (`pool_size=20`, `max_overflow=10`) + Redis 7.4 (`docker-compose.prod.yml`).
2. **In-Process ASGI vs Multi-Worker Uvicorn:** This local benchmark exercised `in_process_asgi` + local `AlertConnectionManager` fan-out (`no` live Redis/Postgres daemon on the Windows host). Before claiming multi-worker production throughput SLAs, run the same harness against live Uvicorn workers + Postgres + Redis:
   ```bash
   python cloud/backend/benchmark_load_capacity.py --database-url "$DATABASE_URL" --base-url "http://127.0.0.1:8000" --concurrency 16 --soak-seconds 300
   ```
