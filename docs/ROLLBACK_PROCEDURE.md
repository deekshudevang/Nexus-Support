# Production Rollback Procedure

Execute immediately if any halt trigger fires during a staged Play rollout, backend deployment, or TLS key rotation.

---

## 1. Android App Rollback (Google Play Console / Staged Rollout)
1. **Halt Staged Rollout Immediately:**
   - Open Google Play Console -> **Release overview** (or target track: `Production` / `Open testing` / `Closed testing`).
   - Click **Halt rollout** (`status=halted` via Play Developer API) so zero new users receive the faulty `versionCode`.
2. **Prevent Re-Entry & Promote Previous Known-Good Build:**
   - Because Android `versionCode` must increase monotonically (`allowBackup=false`, Room migrations cannot downgrade schema), publish a hotfix rebuild tagged with `versionCode > faulty_versionCode` from the last known-good release tag, **or** resume the prior clean release if fewer than 100% of users upgraded and no newer version is active.
   - Keep `ANDROID_MIN_SUPPORTED_VERSION_CODE` on `/api/v1/app/version` at or below the fallback `versionCode` so recovered devices do not get stuck on a forced-update prompt.
3. **Notify Field Operators via In-App Version Endpoint:**
   - Set `ANDROID_LATEST_VERSION_NAME`, `ANDROID_LATEST_VERSION_CODE`, and `ANDROID_UPDATE_URL` to point operators to the clean hotfix release in Settings -> **Check for updates**.

## 2. TLS SPKI Pin Rotation Failure Recovery
1. Every production release APK/AAB compiles **both** `MESHLINK_TLS_PIN_PRIMARY` and `MESHLINK_TLS_PIN_BACKUP` (`NetworkModule.buildCertificatePinner`).
2. If Caddy/TLS leaf renewal breaks connectivity against `MESHLINK_TLS_PIN_PRIMARY`:
   - Switch Caddy's TLS certificate to the pre-pinned **backup keypair** whose SPKI hash matches `MESHLINK_TLS_PIN_BACKUP` (`scripts/compute_spki_pin.sh --cert backup.pem`), restoring gateway sync for all installed clients without an app update.
   - Generate a fresh replacement backup keypair, update `MESHLINK_TLS_PIN_PRIMARY`/`BACKUP` in GitHub Secrets, and cut a hotfix release.

## 3. Cloud Backend & Web Console Container Rollback (`docker-compose.prod.yml`)
1. Identify the previous good release tag `<prev-tag>` (e.g. `v1.0.1`) and verify image digest in GHCR attestation.
2. Restore containers to `<prev-tag>` without deleting persistent volumes (`postgres_data`, `redis_data`, `maps_data`):
   ```bash
   export RELEASE_TAG=<prev-tag>
   docker compose -f docker-compose.prod.yml pull backend frontend cot-bridge
   docker compose -f docker-compose.prod.yml up -d --no-deps backend frontend
   ```
3. Verify `/health` (`200`), `/readyz` (`200 READY`), WebSocket `/ws/alerts`, and Grafana SLO panels (`ops/grafana/dashboards/meshlink-slo-overview.json`).

## 4. Database Schema & State Rollback (Non-Destructive First)
- All migrations are additive by policy; verify whether `<prev-tag>` backend runs cleanly against current schema before running any Alembic downgrade.
- Only if a migration introduced a broken constraint or index:
  1. Take an immediate pre-rollback snapshot using container-matched tools (`COMPOSE_FILE=docker-compose.prod.yml POSTGRES_SERVICE=db bash scripts/backup_postgres.sh`).
  2. Test `alembic downgrade -1` in a scratch database restore first (`scripts/restore_postgres.sh <dump> rescuemesh_rollback_verify`).
  3. Apply `alembic downgrade <target_rev>` against production only if zero SOS rows are dropped, then restart `backend` and verify `/readyz`.

## 5. Offline On-Device LLM Model Rollback
- Operators experiencing model compatibility or memory issues can revert in the Android app under **Settings -> AI Engine -> Rollback to bundled/previous model** without affecting mesh SOS or E2EE messaging.
