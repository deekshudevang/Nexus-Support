# Production Release, Staged Rollout & Sign-Off Checklist

## 1. Environment & Secrets (Fail-Closed)
- [ ] Copy `.env.production.example` to `.env.production` and replace **all** placeholder credentials (`GATEWAY_API_KEYS`, `OPERATOR_TOKENS`, `JWT_SECRET`, `POSTGRES_PASSWORD`, `REDIS_PASSWORD`, `GRAFANA_ADMIN_PASSWORD`).
- [ ] Set `ENVIRONMENT=production` (or `staging`) and set `CORS_ORIGINS` strictly to explicit `https://` command console origin(s) (no localhost, no wildcard `*`).
- [ ] Configure frontend build-time endpoints explicitly:
  - `VITE_API_URL=https://api.<your-domain>`
  - `VITE_WS_URL=wss://api.<your-domain>`
- [ ] Verify secret scan passes (`git ls-files` clean of PEM keys and hardcoded tokens).

## 2. TLS / HTTPS Termination & Real SPKI Pin Extraction
- [ ] Configure `cloud/Caddyfile` with your real public domain (`<your-domain>`) so Caddy serves automatic Let's Encrypt HTTPS/WSS (`443`) and proxies to `backend:8000` / `frontend`.
- [ ] Compute **two distinct non-placeholder SPKI SHA-256 pins** (active leaf/intermediate + offline backup CSR key) using:
  ```bash
  ./scripts/compute_spki_pin.sh --host api.<your-domain>
  ./scripts/compute_spki_pin.sh --cert /secure/path/backup-leaf.pem
  ```
- [ ] Store GitHub Actions repository configuration before running `.github/workflows/release.yml`:
  - Vars: `MESHLINK_PROD_URL=https://api.<your-domain>/`, `MESHLINK_TLS_HOST=api.<your-domain>`, `PROD_VITE_API_URL`, `PROD_VITE_WS_URL`
  - Secrets: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`, `MESHLINK_TLS_PIN_PRIMARY`, `MESHLINK_TLS_PIN_BACKUP`
  - *(Real signed `assembleRelease`/`bundleRelease` builds fail closed at Gradle configuration time if placeholder `unconfigured.meshlink.invalid` or `sha256/AAAA...`/`sha256/BBBB...` remain unless `-PallowUnsignedRelease` / `-PallowPlaceholderTlsPins` is explicitly passed for CI dry runs.)*
- [ ] Keep PostgreSQL (`5432`) and Redis (`6379`) strictly on internal Docker network (`docker-compose.prod.yml`).
- [ ] Run Alembic database migrations on PostgreSQL before traffic:
  ```bash
  alembic upgrade head
  ```
- [ ] Verify `/health` returns `200 ok` and `/readyz` returns `200 READY`.

## 3. Signed Android Release APK & AAB Verification
- [ ] Generate or load dedicated upload/release `.jks` keystore outside git (`NEVER` commit `.jks` or passwords).
- [ ] Build & verify release APK, AAB, vital lint, and 16 KB ELF alignment:
  ```bash
  ./gradlew :app:lintVitalRelease :app:assembleRelease :app:bundleRelease --no-daemon
  python3 scripts/inspect_elf_alignment.py app/build/outputs/apk/release/app-release.apk
  ```
- [ ] Verify `.github/workflows/release.yml` generated `app-release.aab`, `app-release.apk`, `mapping.txt`, `SHA256SUMS.txt`, and build provenance attestation.

## 4. Staged Google Play Rollout Plan (`internal -> closed -> open -> production`)
1. **Internal Testing (`play_track=internal`, `rollout_fraction=1.0`, soak >= 24h):**
   - Smoke-test signed AAB on 2+ physical Android phones (`docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md`) and 3+ phone multi-hop (`docs/testing/MULTI_HOP_CHECKLIST.md`).
   - Verify emergency `112` disclaimer banner, Lock-Screen SOS, Quick Settings tile, `/api/v1/app/version` update check, and pinned TLS gateway sync against staging/prod.
2. **Closed Beta (`play_track=alpha`, `rollout_fraction=1.0`, soak >= 72h):**
   - Invite responder/operator cohort (`<= 100` testers). Confirm crash-free sessions `>= 99.5%`, ANR rate `< 0.25%`, and zero `GatewaySyncWorker` auth/TLS pin failures.
3. **Open Beta (`play_track=beta`, `rollout_fraction=0.25 -> 1.0`, soak >= 5 days):**
   - Promote prior closed bundle only after zero Sev-1/Sev-2 emergency delivery defects; monitor Prometheus `meshlink_sos_ingest_p95` (`< 250ms`), `ws_delivery_p95` (`< 500ms`), and Play Vitals.
4. **Production Staged Rollout (`play_track=production`, `0.05 -> 0.25 -> 0.50 -> 1.0`):**
   - Wait at least 24 hours per step.
   - **Automatic Halt Triggers:** any silent SOS drop/loss, TLS pin rejection spike against live gateway, crash-free rate `< 99.0%`, ANR rate `> 0.5%`, or `p95` backend ingest SLO breach.

## 5. Mandatory On-Hardware Gate Before Public Field Rollout
- [ ] Execute 2-phone offline Nearby Connections SOS + ACK checklist: `docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md` (status: `NOT TESTED` until owner executes).
- [ ] Execute 3+ phone multi-hop relay checklist: `docs/testing/MULTI_HOP_CHECKLIST.md` (status: `NOT RUN` until owner executes).
- [ ] Execute LoRa/Meshtastic hardware checklist (if LoRa radios deployed): `docs/testing/LORA_HARDWARE_CHECKLIST.md` (status: `NOT RUN` until owner executes).
- [ ] Capture physical ADB evidence bundle with `scripts/hw_validation/capture_mesh_logs.sh` / `.ps1`.
- [ ] Keep `docs/ROLLBACK_PROCEDURE.md` open during every production cutover.
