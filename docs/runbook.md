# GSD Runbook

> Operational procedures for debugging, validation, and recovery.

---

## Quick Commands

### Status Check

**PowerShell:**
```powershell
# Current git status
git status

# Recent commits
git log --oneline -10

# Current branch
git branch --show-current
```

**Bash:**
```bash
# Current git status
git status

# Recent commits
git log --oneline -10

# Current branch
git branch --show-current
```

---

## Wave Validation

### Verify Wave Completion

**Before marking a wave complete:**

1. All tasks have commits:
   ```powershell
   git log --oneline -N  # N = number of tasks in wave
   ```

2. All verifications passed (documented in SUMMARY.md)

3. STATE.md updated with current position

4. State snapshot created

### Wave Rollback

**If a wave needs to be reverted:**

```powershell
# Find commit before wave started
git log --oneline -20

# Reset to that commit (keeps changes staged)
git reset --soft <commit-hash>

# Or hard reset (discards changes)
git reset --hard <commit-hash>
```

---

## Debugging Procedures

### 3-Strike Rule

After 3 consecutive failed debug attempts:

1. **Stop** — Don't try a 4th approach in same session

2. **Document** in STATE.md:
   ```markdown
   ## Debug Session
   
   **Problem:** {description}
   
   **Attempts:**
   1. {approach 1} → {result}
   2. {approach 2} → {result}
   3. {approach 3} → {result}
   
   **Hypothesis:** {current theory}
   
   **Recommended next:** {suggested approach}
   ```

3. **Fresh session** — Start new conversation with documented context

### Log Inspection

**Find relevant logs:**

```powershell
# Search for error patterns
Select-String -Path "*.log" -Pattern "error|exception|failed" -CaseSensitive:$false
```

```bash
# Search for error patterns
grep -ri "error\|exception\|failed" *.log
```

---

## Verification Commands

### Build Verification

```powershell
# Node.js
npm run build
if ($LASTEXITCODE -eq 0) { Write-Host "✅ Build passed" }

# Python
python -m py_compile src/**/*.py
```

### Test Verification

```powershell
# Node.js
npm test

# Python
pytest -v

# Go
go test ./...
```

### Lint Verification

```powershell
# Node.js
npm run lint

# Python
ruff check .

# Go
golangci-lint run
```

---

## State Recovery

### From STATE.md

When resuming work:

1. Read STATE.md for current position
2. Check "Last Action" for context
3. Follow "Next Steps" to continue
4. Verify recent commits match documented progress

### From Git History

If STATE.md is outdated:

```powershell
# See recent work
git log --oneline -20

# Check specific commit details
git show <commit-hash> --stat

# View file at specific commit
git show <commit-hash>:path/to/file
```

### Context Pollution Recovery

If quality is degrading mid-session:

1. Create state snapshot immediately
2. Update STATE.md with full context
3. Commit any pending work
4. Start fresh session
5. Run `/resume` to reload context

---

## Search Commands

### Find in Codebase

**PowerShell:**
```powershell
# Find pattern in files
Select-String -Path "src/**/*.ts" -Pattern "TODO" -Recurse

# Find files by name
Get-ChildItem -Recurse -Filter "*.config.*"
```

**Bash:**
```bash
# Find pattern in files (with ripgrep)
rg "TODO" --type ts

# Find pattern in files (with grep)
grep -r "TODO" src/

# Find files by name
find . -name "*.config.*"
```

### Search-First Workflow

Before reading any file:

1. Search for relevant terms:
   ```powershell
   Select-String -Path "**/*.md" -Pattern "architecture" -Recurse
   ```

2. Identify candidate files from results

3. Read only relevant sections:
   ```powershell
   Get-Content file.md | Select-Object -Skip 49 -First 20  # Lines 50-70
   ```

---

## Common Issues

### "SPEC.md not FINALIZED"

**Cause:** Planning lock prevents implementation

**Fix:**
1. Open `.gsd/SPEC.md`
2. Complete all required sections
3. Change status to `Status: FINALIZED`
4. Retry command

### "Context degrading"

**Symptoms:** Shorter responses, skipped steps, inconsistency

**Fix:**
1. Create state snapshot
2. Commit current work
3. Start fresh session
4. Run `/resume`

### "Commit failed"

**Causes:** Staged conflicts, hook failures

**Debug:**
```powershell
git status
git diff --staged
```

---

## Checklist Templates

### Pre-Execution Checklist

- [ ] SPEC.md is FINALIZED
- [ ] ROADMAP.md has current phase
- [ ] STATE.md loaded and understood
- [ ] Previous wave verified complete

### Post-Wave Checklist

- [ ] All tasks committed
- [ ] Verifications documented
- [ ] STATE.md updated
- [ ] State snapshot created
- [ ] No uncommitted changes

### Session End Checklist

- [ ] Current work committed
- [ ] STATE.md has "Next Steps"
- [ ] JOURNAL.md updated (if milestone)
- [ ] No loose ends

---

## Connectivity, Sync & Deployment Operations Runbook

### 1. Environment & Single-Source Configuration
- **Root Compose Stack:** Use root `docker-compose.yml` (single canonical compose file). Copy `.env.example` -> `.env` and set non-dev `GATEWAY_API_KEYS`, `OPERATOR_TOKENS`, `JWT_SECRET` (>= 32 chars), HTTPS `CORS_ORIGINS`, `VITE_API_URL`, and `VITE_WS_URL`.
- **Backend Single Config Source (`cloud/backend/app/core/config.py`):** Production (`ENVIRONMENT=production`) fails closed on SQLite URLs, default dev secrets, insecure CORS (`*`, `http://`, or `localhost`), or weak/missing `JWT_SECRET`.
- **Frontend Production Build Guard (`cloud/frontend/vite.config.js`):** `npm run build` fails cleanly unless `VITE_API_URL` and `VITE_WS_URL` are explicitly supplied.

### 2. Android Connectivity & Field Provisioning
- **Build Types (`core/data/build.gradle.kts`, `app/build.gradle.kts`):**
  - `debug`: defaults to `http://10.0.2.2:8000/` (`ALLOW_CLEARTEXT_HTTP = true`), overridable via `MESHLINK_BACKEND_URL` / `meshlink.backend.url` and debug `network_security_config.xml` (permits LAN/Tailscale HTTP).
  - `staging` / `release`: `ALLOW_CLEARTEXT_HTTP = false`; release manifest (`app/src/main/res/xml/network_security_config.xml`) blocks all cleartext HTTP.
  - Release Gateway Key: supply `-PMESHLINK_GATEWAY_KEY=<key>` at build time or provision at runtime in **App Settings -> Cloud Gateway Connectivity** (stored encrypted via Google Tink AES-256-GCM).
- **Live Verification in App:** Open **Settings -> Cloud Gateway Connectivity**, enter the backend URL + Gateway API Key, tap **Test Connection** (verifies `/health` and `/health/ready` DB + migration head), and **Sync Now** to flush pending SOS (`GatewaySyncWorker`) and location events (`CloudSyncWorker`).

### 3. Docker Compose, PostGIS & Backup/Restore Operations
- **Canonical Stack (`docker-compose.yml`):** Starts `rescuemesh-postgres` (`postgis/postgis:16-3.4-alpine`), `rescuemesh-redis` (`redis:7-alpine`), `rescuemesh-backend` (port `8000`), and `rescuemesh-frontend` (port `5173`).
- **Production Stack (`docker-compose.prod.yml`):** Uses `.env.production.example` as template, terminates TLS via `cloud/Caddyfile` (`caddy:2-alpine`), binds DB/Redis internally only (no published Postgres/Redis ports), enforces healthchecks, memory/CPU limits, `no-new-privileges:true`, and non-root backend execution.
- **Database Backup & Restore Drill (Tested against PostGIS 16):**
  ```powershell
  # Backup custom-format dump
  docker compose exec -T db pg_dump -U rescuemesh -Fc rescuemesh > rescuemesh_backup.dump

  # Restore into clean PostGIS DB (run DROP/CREATE outside transaction block)
  docker compose exec -T db psql -U rescuemesh -d postgres -c "CREATE DATABASE rescuemesh_restore;"
  docker compose exec -T db psql -U rescuemesh -d rescuemesh_restore -c "CREATE EXTENSION IF NOT EXISTS postgis;"
  Get-Content -Encoding Byte -Raw rescuemesh_backup.dump | docker compose exec -T db pg_restore -U rescuemesh -d rescuemesh_restore --no-owner --no-privileges
  ```

### 4. Remote Field Access (Tailscale / Cloudflare Tunnel) & Firewall
- **Windows Firewall (LAN Wi-Fi Access):** If physical phones on the same Wi-Fi time out reaching host port `8000`, run in an **Administrator PowerShell**:
  ```powershell
  netsh advfirewall firewall add rule name="MeshLink Backend 8000" dir=in action=allow protocol=TCP localport=8000 profile=private
  ```
- **Private Field Pilot via Tailscale:** Install Tailscale on host/server + field phones and enable Tailscale HTTPS MagicDNS (`tailscale serve https / http://127.0.0.1:8000`) or use Tailscale IP `http://100.x.y.z:8000/` in debug builds (`allow_cleartext_http=true`).
- **Quick HTTPS Pilot via Cloudflare Tunnel:** `cloudflared tunnel --url http://127.0.0.1:8000` provides an immediate `https://<random>.trycloudflare.com/` endpoint compatible with release APKs (`cleartextTrafficPermitted="false"`).
- **Android Release Signing:** Provide `MESHLINK_KEYSTORE_PATH`, `MESHLINK_KEYSTORE_PASSWORD`, `MESHLINK_KEY_ALIAS`, `MESHLINK_KEY_PASSWORD` (or `meshlink.keystore.*` Gradle properties) plus `-PMESHLINK_PROD_URL=https://...` and `-PMESHLINK_GATEWAY_KEY=...`:
  ```powershell
  keytool -genkeypair -v -keystore meshlink-release.jks -alias meshlink_release -keyalg RSA -keysize 4096 -validity 3650
  ```

### 5. Troubleshooting Checklist
| Symptom | Root Cause | Resolution |
|---|---|---|
| Connection timeout (`failed to connect ... after 15000ms`) | Wrong IP/port, backend stopped, or Windows Firewall blocking port `8000` | Check `docker compose ps`, curl `http://127.0.0.1:8000/health`, open Private Firewall rule on port `8000`, or use Tailscale/Cloudflare URL. |
| Android HTTP 401/403 on sync | Missing/mismatched `X-Gateway-Key` | Check `GATEWAY_API_KEYS` on backend vs Settings -> Gateway API Key; `GatewaySyncWorker` stops retries cleanly (`Result.failure()`) with explicit error. |
| Cleartext HTTP blocked in release APK | `network_security_config.xml` forbids `http://` in release builds | Serve backend behind TLS (`cloud/Caddyfile`, Cloudflare Tunnel, or Tailscale HTTPS) and configure `https://...` URL. |
| `/health` returns `200` but `/health/ready` returns `503` | Database unreachable, pending Alembic migrations, or Postgres schema mismatch | Run `docker compose exec -T backend alembic upgrade head` and inspect `docker compose logs backend db`. |
| Frontend `WSS OFFLINE (RETRY nS)` | Backend unreachable or WS ticket expired | Verify `/health/ready`, `CORS_ORIGINS`, and `VITE_WS_URL`; client retries with exponential backoff up to 30s (stops on 401/403). |
| Physical phone cannot reach `10.0.2.2` | Emulator-only host IP | Set LAN IP (`http://192.168.1.4:8000/`), Tailscale IP, or HTTPS tunnel URL in Settings -> Cloud Gateway Connectivity. |

---

## Production Alerts & SLO Runbook

Every alert rule in [prometheus-alerts.yml](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/monitoring/prometheus-alerts.yml) and [meshlink-slos.yml](file:///c:/Users/deeks/NEXUS%20SUPPORT/ops/alerts/meshlink-slos.yml) links directly to one of the sections below.

#### Alert: MeshLinkBackendDown
- **Severity:** critical (`up{job="meshlink-backend"} == 0` for `1m`)
- **Impact:** Cloud gateway sync (`POST /api/v1/sync/sos`) and dispatch console APIs are unreachable; Android field nodes buffer packets in local SQLCipher outbox and mesh relays continue offline.
- **Triage:** Run `docker compose ps`, inspect `docker compose logs --tail=200 backend`, and test `curl -f http://127.0.0.1:8000/healthz`.
- **Mitigation:** Restart the unhealthy container (`docker compose up -d backend`), verify `GET /readyz` returns `200 READY`, and confirm queued outbox packets drain.

#### Alert: MeshLinkDependencyDown
- **Severity:** critical (`meshlink_dependency_up == 0` for `1m`)
- **Impact:** PostgreSQL/PostGIS or Redis readiness probe failed; strict environments refuse WS tickets and persistence.
- **Triage:** Identify `component` label (`postgres` or `redis`), check `docker compose ps db redis`, and query `GET /readyz`.
- **Mitigation:** Restore the failing `db` or `redis` container, verify disk space and credentials, and run `alembic upgrade head` if schema startup was interrupted.

#### Alert: MeshLinkHighHttp5xxRate
- **Severity:** critical (HTTP 5xx ratio > 5% over `5m` for `3m`)
- **Impact:** API clients and field gateways are receiving unexpected server errors.
- **Triage:** Query structured JSON logs filtered by `"status_code":500` and inspect linked OpenTelemetry `trace_id` and `request_id` fields across spans.
- **Mitigation:** Check recent deployment changes, DB connection pool exhaustion, or invalid config; roll back if error rate remains elevated after restarting workers.

#### Alert: MeshLinkHighAverageLatency
- **Severity:** warning (mean HTTP duration > 1.0s over `5m`)
- **Impact:** Console UI and gateway sync requests are experiencing degraded response times.
- **Triage:** Inspect Grafana API latency panels by normalized `path`, check Postgres `pg_stat_activity` locks, and review OTel spans for slow DB/Redis calls.
- **Mitigation:** Verify PostGIS GiST indexes (`ix_incidents_spatial_geog`) are active via `EXPLAIN ANALYZE` and scale backend workers (`UVICORN_WORKERS`) if CPU-bound.

#### Alert: MeshLinkPushDlqBacklog
- **Severity:** warning (`meshlink_push_dlq_pending > 10` for `5m`)
- **Impact:** Fallback push notifications for offline responders failed delivery and are waiting in `push_dead_letter_queue`.
- **Triage:** Inspect `push_dead_letter_queue` error reasons (`last_error`, `attempts`) and verify FCM/WebPush credentials and outbound TLS connectivity.
- **Mitigation:** Fix upstream push credentials/connectivity and replay pending DLQ entries once upstream recovers.

#### Alert: MeshLinkOutboxBacklog
- **Severity:** warning (`meshlink_outbox_unpublished > 25` for `3m`)
- **Impact:** Domain outbox events are queuing faster than `process_outbox_batch` is publishing them to `stream_events` / WebSockets.
- **Triage:** Query `SELECT COUNT(*), MIN(created_at) FROM outbox_events WHERE published_at IS NULL;` and inspect Redis Pub/Sub connectivity.
- **Mitigation:** Trigger a `/api/v1/sync/sos` or worker publish cycle, clear DB locks, and verify Redis Pub/Sub subscriber count across Uvicorn workers.

#### Alert: MeshLinkSosIngestLatencySloBreach
- **Severity:** critical (`histogram_quantile(0.95, sum(rate(meshlink_sos_ingest_duration_seconds_bucket[5m])) by (le)) > 0.25` for `3m`)
- **Impact:** SOS gateway ingestion p95 exceeded the 250ms SLO budget, risking Android `GatewaySyncWorker` timeouts on poor links.
- **Triage:** Inspect OTel `sos.ingest` spans in your trace backend, check `meshlink_sos_ingest_duration_seconds` buckets in Grafana, and check Postgres write contention.
- **Mitigation:** Reduce synchronous batch size (`<= 100` packets), inspect slow spatial triggers or locks, and increase backend worker concurrency if CPU-saturated.

#### Alert: MeshLinkSosIngestAvailabilitySloBreach
- **Severity:** critical (SOS ingest handler error ratio > 0.1% over `5m` for `2m`, violating 99.9% SLO)
- **Impact:** Field SOS packets failed server persistence with HTTP 5xx.
- **Triage:** Filter logs for `Failed to sync SOS packets` with matching `trace_id`, check `system_errors` table, and verify database schema health.
- **Mitigation:** Restore DB connectivity or roll back faulty release; Android gateways will retry persisted SQLCipher outbox rows idempotently once fixed.

#### Alert: MeshLinkWsDeliveryLatencySloBreach
- **Severity:** warning (`histogram_quantile(0.95, sum(rate(meshlink_ws_delivery_duration_seconds_bucket[5m])) by (le)) > 0.5` for `3m`)
- **Impact:** Dispatcher WebSocket fan-out p95 exceeded the 500ms SLO target.
- **Triage:** Check `meshlink_ws_active_connections`, Redis Pub/Sub round-trip health, and `ws.broadcast` / `ws.deliver` OpenTelemetry spans.
- **Mitigation:** Verify Redis latency (`redis-cli --latency`), check slow/stalled dashboard WebSocket consumers, and scale horizontally with Redis Pub/Sub enabled.

#### Alert: MeshLinkBackupStaleOrMissing
- **Severity:** warning (no verified Postgres backup recorded or last backup > 3600s old)
- **Impact:** RPO target (`<= 15m` / hourly automated snapshot) is breached.
- **Triage:** Check systemd timer / cron logs for [`scripts/backup_postgres.sh`](file:///c:/Users/deeks/NEXUS%20SUPPORT/scripts/backup_postgres.sh) and inspect `./backups/postgres/` `.sha256` artifacts.
- **Mitigation:** Run [`scripts/backup_postgres.sh`](file:///c:/Users/deeks/NEXUS%20SUPPORT/scripts/backup_postgres.sh) immediately, export `MESHLINK_LAST_BACKUP_TIMESTAMP`, and test recovery with [`scripts/restore_postgres.sh`](file:///c:/Users/deeks/NEXUS%20SUPPORT/scripts/restore_postgres.sh).

---

*See PROJECT_RULES.md for canonical rules.*
*See docs/model-selection-playbook.md for model guidance.*
