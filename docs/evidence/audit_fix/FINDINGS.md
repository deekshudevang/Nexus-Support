# Audit Findings & Spot-Check Register (`docs/evidence/audit_fix/FINDINGS.md`)

**Branch / Baseline Commit:** `m3-15-to-m3-24-production` @ `e9737ed`

## Critical Findings (C1–C6 Phase 0 Reproduction)

| ID | Severity | Status | Failing Test | Fix Commit | Notes / Evidence |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **C1** | Critical | `fixed` | `test_audit_phase0_repro.py::test_c1_repro_legacy_token_login_does_not_escalate_viewer_to_commander` | `ec19945` | `POST /api/auth/token` now delegates to `authenticate_user_credentials` and returns signed per-user PyJWT (never static `OPERATOR_TOKEN`); verified in `test_audit_phase0_repro.py` & `test_audit_phase1_security.py`. |
| **C2** | Critical | `fixed` | `test_audit_phase0_repro.py::test_c2_repro_legacy_register_rejects_arbitrary_admin_minting` | `ec19945` | `POST /api/auth/register` now requires `Permission.USER_MANAGE`, `ROLE_HIERARCHY` ceiling, `validate_password_policy` (12+ chars), and `actor.organization_id`. |
| **C3** | Critical | `fixed` | `test_audit_phase0_repro.py::test_c3_repro_static_operator_token_cannot_spoof_org_via_header` | `ec19945` | Static `OPERATOR_TOKENS` pin `organization_id = OPERATOR_TOKEN_ORG` ignoring `X-Organization-Id` across REST (`rbac.py`), key rotation (`devices.py`), and WebSockets (`ws_stream.py`). |
| **C4** | Critical | `fixed` | `test_audit_phase0_repro.py::test_c4_repro_revoked_jwt_rejected_on_legacy_sos_and_websocket` | `ec19945` | Legacy REST routes (`/api/sos`, `/api/nodes`, `/api/v1/sos/{id}/ack`, `/api/v1/push/web-subscribe`, `/api/v1/sos/{id}/delivery-status`, `/api/auth/ws-ticket`), `/api/auth/logout`, and WebSockets now enforce `resolve_jwt_actor` + `require_permission` + `token_version` / `is_active` checks. |
| **C5** | Critical | `fixed` | `test_audit_phase0_repro.py::test_c5_repro_sync_sos_blocks_cross_tenant_uuid_overwrite` | `999ef37` | `sync_sos` blocks cross-tenant UUID overwrites on `SosPacketModel` & `IncidentModel` (`REJECTED` per-packet receipt + audit log), enforces immutable `senderId`, monotonic status/severity/hopCount, valid timestamp bounds, and Zero-Fabrication across both tables; `test_audit_phase2_pipeline.py` adds 7 pipeline regression tests. |
| **C6** | Critical | `fixed` | `test_audit_phase0_repro.py::test_c6_repro_bootstrap_static_operator_password_disabled_outside_dev_and_rotation_checks_token_version` | `ec19945` | `_authorize_device_key_rotation` now uses `resolve_jwt_actor` (enforcing `token_version`); bootstrap static `OPERATOR_TOKENS` login disabled when `IS_DEV=False`. |

## New Findings Discovered in Phase 0 (N1–N7)

| ID | Severity | Status | Evidence Location | Notes |
| :--- | :--- | :--- | :--- | :--- |
| **N1** | Critical | `fixed` (`ec19945`) | `cloud/backend/app/api/v1/devices.py` | `_authorize_device_key_rotation` migrated to `resolve_jwt_actor` and `OPERATOR_TOKEN_ORG` (`test_c3`, `test_c6`). |
| **N2** | High | `fixed` (`ec19945`) | `cloud/backend/app/api/v1/auth.py`, `legacy_auth.py` | Bootstrap `OPERATOR_TOKENS` fallback restricted strictly to `if IS_DEV and clean_user in ("operator", "admin"):` (`test_c6`). |
| **N3** | High | `fixed` (`ec19945`) | `cloud/backend/app/core/security.py` | Removed `OPERATOR_TOKENS` fallback from `verify_password()` (`test_audit_phase1_security.py`). |
| **N4** | High | `fixed` (`ec19945`) | `cloud/backend/app/api/v1/devices.py` | `POST /api/v1/devices/{device_id}/heartbeat` now filters `DeviceModel.organization_id == actor.organization_id` (`test_audit_phase1_authz_matrix.py`). |
| **N5** | Medium | `fixed` (`999ef37`) | `cloud/backend/app/core/legacy_db.py` | Merged duplicate `"sos_packets"` dict entries in `_ensure_additive_columns_sqlite` (`test_audit_phase2_pipeline.py`). |
| **N6** | High | `fixed` (`999ef37`) | `cloud/backend/app/api/gateway_sync.py` | `sync_location_events` now rejects cross-tenant `LocationEventModel.event_id` collisions with HTTP `403` (`test_audit_phase2_pipeline.py`). |
| **N7** | Medium | `open` | `cloud/backend/app/api/health.py`, `main.py:67` | `/metrics` is unauthenticated; `openapi_url` remains enabled (`"/openapi.json"`) even when `ENVIRONMENT=production`; CORS `allow_headers=["*"]` with `allow_credentials=True`. |

## Unverified / Audit Spot-Check Items (`3.1`–`3.29` Mapped Across Roadmap)

| Spot-Check Item | Area | Phase 0 Assessment | Evidence / Code Observation |
| :--- | :--- | :--- | :--- |
| **3.1** (Rate limit & trusted proxy headers) | Config / Proxy | `confirmed` | `main.py:116` uses `request.client.host` directly; no `UVICORN --proxy-headers` / trusted proxy filter; unused `_ip_lock` at `line 84`. |
| **3.2** (WebSocket caps & live revocation) | WebSocket | `confirmed` | `ws_stream.py:52` uses single global cap (`>= 50`); accepts static `OPERATOR_TOKENS` (`line 106`); never re-checks `token_version` mid-session. |
| **3.3** (Prod compose egress for FCM/Geofabrik) | Deploy | `confirmed` (`needs environment`) | `docker-compose.prod.yml` isolates backend & map-generator to `internal` network only; no outbound egress network. Docker daemon offline on host. |
| **3.4** (Dev compose localhost bind & Redis pass) | Deploy | `confirmed` | `docker-compose.yml:11,25` binds Postgres `5432` and Redis `6379` on `0.0.0.0`; Redis has no `--requirepass`. |
| **3.5** (Import-time `init_db` & migrate job) | Backend Boot | `confirmed` | `main.py:51` executes `init_db()` at module import time rather than Alembic migrate job + lifespan. |
| **3.6** (`openapi.json` & CORS headers) | Backend Config | `confirmed` | `main.py:68-78` sets `docs_url=None` in prod but leaves `/openapi.json` active and `allow_headers=["*"]`. |
| **3.7** (CSP duplication & `connect-src`) | Security Headers | `partial` (CSP aligned across FastAPI/Nginx/Caddy in `e6f85b0`, still lacks single generator & `'unsafe-inline'` styles remain). | `main.py`, `nginx.conf`, `Caddyfile`. |
| **3.8** (Frontend build-time vs `/config.json`) | Frontend Config | `confirmed` | Frontend still requires build-time `VITE_API_URL` / `VITE_WS_URL` rather than runtime `/config.json`. |
| **3.9** (`organizations` table & FKs) | Database Schema | `confirmed` (`needs environment` for PG dry-run) | `organization_id` is an unconstrained `VARCHAR(64)` column; no `organizations` table or quota table exists. |
| **3.10** (Metrics & structured actor/org logs) | Observability | `partial` | `main.py:157` logs `request_id` / `method` / `path` / `status_code` / `duration_ms`, missing `actor` & `org` fields in request log line. |
| **3.11** (PG backup/restore verification) | Ops | `needs environment` | `scripts/backup_postgres.sh`, `restore_postgres.sh`, `backup_restore_drill.py` exist statically; Postgres offline on host. |
| **3.12 / 4.1–4.3** (`App.jsx` split, Router, legacy ws-ticket) | Frontend | `confirmed` | `App.jsx` is `583` lines; no React Router deep links (`/incidents/:id`, `/admin/*`); `can(permission)` helper not centralized. |
| **3.13 / 4.4** (Push deliveries / DLQ / rotation UI) | Frontend | `partial` | Backend `/api/v1/admin/push/deliveries` & `dlq` exist (`admin.py:536`); verify full UI parity in `AdminOperationsPanel.jsx` in Phase 4. |
| **3.14 / 4.5** (ESLint, Prettier, i18n, ARIA live) | Frontend | `confirmed` | No `eslint` or `prettier` config/script in `cloud/frontend/package.json`; no `i18n` EN/HI scaffolding. |
| **3.15 / 4.6** (Playwright E2E coverage) | Frontend | `needs environment` | Prior Playwright scripts exist in `docs/evidence/`, need live browser & backend execution after Phase 4 changes. |
| **3.16 / 5.1** (`BootCompletedReceiver` exported & deep link) | Android Manifest | `confirmed` | `AndroidManifest.xml:112` has `BootCompletedReceiver` `android:exported="true"`; verify `meshlink://chat` deep-link validation in `MainActivity.kt`. |
| **3.17 / 5.2** (Staging debuggable, `versionCode`, release signing, R8 check) | Android Build | `confirmed` (`needs release keystore` for signed R8 check) | `app/build.gradle.kts:18,54,68`: `staging` inherits `debug` (`debuggable = true`), `versionCode = 1`, missing release keystore silently produces unsigned APK. |
| **3.18 / 5.3** (`MapDataManager` static `X-Gateway-Key`) | Android Network | `confirmed` | `MapDataManager.kt:254` sends raw `X-Gateway-Key` header instead of ECDSA-signed headers (`GatewaySyncWorker` path). |
| **3.19 / 5.4** (Android Firebase Messaging stub vs docs) | Android Push | `confirmed` | Zero `FirebaseMessaging` classes in `app/src/main/`; docs must be aligned or FCM wired cleanly (requires user decision). |
| **3.20 / 5.5** (`SeenMessageCache` persistence across restart) | Android Mesh | `confirmed` | `SeenMessageCache.kt` is in-memory `@Singleton` (`200`-entry LRU + `10k` Bloom filter, `isCritical` bypass); does not persist across process kill. Multi-hop tested in JVM sim only. |
| **3.21 / 5.6** (On-device AI safety guardrails) | Android AI | `refuted` (already mitigated in `b1dd43c`, keep regression tests green) | Repetition-loop fallback, `1,800`-char cap, XML delimiter escaping (`escapeFenceContent`), and medical disclaimer implemented & tested in `AiSafetyGuardTest` / `RagEvaluationHarnessTest`. Live NPU `.task` inference remains `needs environment`. |
| **3.22 / 5.7** (`NearbyRepositoryImpl` / `MeshRouter` / Screen splits) | Android Refactor | `confirmed` | `NearbyRepositoryImpl.kt` (`1,211` lines) & `MeshRouter.kt` (`1,100+` lines) remain large. |
| **3.23 / 5.8** (TalkBack & edge-to-edge SOS flow) | Android A11y | `partial` (`needs device` for manual TalkBack) | `ThemeAndContrastUiTest` passes in Robolectric; manual TalkBack run on device `UNVERIFIED`. |
| **3.24 / 6.1** (CI jobs: `pip-audit`, `trivy`, `ruff`, `eslint`, SBOM, perf) | CI/CD | `confirmed` | `.github/workflows/ci.yml` lacks `pip-audit`, `trivy`, `ruff`, `eslint`, SBOM generation, and PostGIS `EXPLAIN ANALYZE` smoke gate. |
| **3.25 / 6.2** (Repo hygiene: `.idea/`, `benchmark_results.json`, `.agents/`, `.gsd/`, PDF) | Repo Hygiene | `confirmed` | `.idea/`, `.agents/`, `.gsd/`, `benchmark_results.json`, and `synopsis_left_aligned_headings.pdf` are tracked in Git. |
| **3.26 / 6.3** (`STATE.md` / `README.md` / `API_CONTRACTS.md` sync) | Documentation | `partial` (`README.md` synced in `d2eb48d`, update `STATE.md` & `API_CONTRACTS.md` after Phases 1–5). | Exact final counts must match real post-fix test runs. |
| **3.27** (`meshlink_profile` medical SharedPreferences encryption) | Android Privacy | `confirmed` (prior audit finding `3.1` noted plaintext `SharedPreferences`) | Spot-check `MedicalProfileStore.kt` during Phase 5. |
| **3.28** (`SosScreen` `LORA_RF` toggle vs `SosViewModel`) | Android UX/Mesh | `confirmed` (`docs/audit/FULL_PROJECT_AUDIT_2026-11-28.md` P2) | UI uplink toggle checked in Phase 5; physical LoRa HW `UNVERIFIED`. |
| **3.29** (Two-phone offline Nearby SOS & physical device checklist) | Physical QA | `needs environment` | `0` physical Android phones attached (`adb` missing); marked `NOT YET RUN`. |
