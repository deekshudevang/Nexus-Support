# Nexus Support — Full Independent Project Audit (`2026-11-28`)

## Audit Metadata & Scope
- **Repository:** `Nexus-Support` (`c:\Users\deeks\NEXUS SUPPORT`)
- **Branch:** `m3-15-to-m3-24-production`
- **Commit Hash (Start & End):** `49bf7a9e9fb64a97b094eca0e5281cfeccf76c94`
- **Audit Window:** 2026-11-28T15:04:56+05:30 through 2026-11-30T17:15+05:30 (`READ-ONLY` against all source, tests, configs, and existing docs; artifacts written strictly under `docs/audit/`)
- **Host Environment (`01_environment.txt`, `05_gradle_secret_scan.txt`):**
  - **OS:** Windows 11 (`Microsoft Windows NT 10.0.26300.0`, `amd64`)
  - **JDK / Gradle:** Gradle `8.14.5`, Kotlin `2.0.21`, Microsoft OpenJDK `21.0.12.1` (`+1-LTS` via Gradle Daemon)
  - **Python:** `Python 3.14.6`
  - **Node / npm:** `Node v26.13.1`, `npm 11.4.1`
  - **Docker / Compose:** `Docker 29.8.0`, `Docker Compose v5.5.1`
- **Physical Devices Attached:** **None** (`adb.exe devices -l` returned empty `List of devices attached` at audit start).
- **Limitations of This Audit:**
  1. No physical Android phones were connected during the audit, so Nearby Connections RF discovery, multi-hop relay across devices, Airplane Mode offline map tile rendering, GPS hardware lock, OEM Doze survival, and TalkBack screen-reader checks could not be executed (`[NOT-VERIFIED]`).
  2. No physical LoRa/Meshtastic radio hardware was present (`[NOT-VERIFIED]`).
  3. No production release keystore was supplied, so `assembleRelease` / ProGuard R8 shrinking behavior was not executed (`[NOT-VERIFIED]`).
  4. Backend `pytest` executed against SQLite (dev default), not against a live PostgreSQL/PostGIS instance in the pytest harness itself (PostgreSQL migration + `/health` + `/health/ready` verified separately inside `docker compose`).
  5. Android Compose UI / ViewModel / WorkManager tests ran on Robolectric (`SDK 34`) with MockWebServer and MockK fakes rather than full instrumentation (`connectedAndroidTest`).

---

## Executive Summary
Nexus Support is an offline-first emergency mesh, SOS gateway, command dashboard, and offline mapping prototype spanning Android (Kotlin/Compose), FastAPI/PostgreSQL, and React/Leaflet. `[VERIFIED-RUN]` Automated checks largely pass across the stack: Android builds cleanly with `435/435` JVM/Robolectric/Room tests passing and `0` Lint errors; the React console passes `25/25` Vitest specs, production Vite build, and `npm audit` (`0` issues); Docker Compose brings up PostgreSQL/PostGIS, Redis, FastAPI, Map-Generator, and Nginx-served Frontend. `[VERIFIED-RUN]` However, full `pytest cloud/backend` hit **1 failure (`141 passed, 1 failed`)** in `test_ws_realtime_broadcast_delivery` due to a race between outbox `"event"` and `"sos_alert"` WebSocket broadcasts (passing `1/1` when isolated). `[CODE-ONLY]` Inspection also identified load-bearing gaps: no physical multi-device mesh/LoRa/offline-map hardware tests exist in this audit, `init_db()` seeds a default `"op_token_valid_1"` `admin` password on empty DBs, `RELEASE_CHECKLIST.md` names the wrong keystore variable (`MESHLINK_KEYSTORE_FILE` vs `MESHLINK_KEYSTORE_PATH`), PostGIS `geom` columns and the Compose `redis` container are unused at runtime, `PushNotificationFallbackService` is an in-memory stub with no FCM/APNs integration, and `SosViewModel` ignores the UI `LORA_RF` uplink toggle. **Verdict: `PILOT READY (limited, supervised)` — `NOT READY` for unsupervised emergency deployment.**

---

## Phase 1: Inventory & Verification Baseline

### 1.1 Repository Structure & Stack
- **Android (`:app`, `:core:domain`, `:core:data`, `:core:mesh`, `:core:crypto`):** AGP `8.10.1`, Kotlin `2.0.21`, Jetpack Compose BOM `2026.02.01`, Hilt `2.51.1`, Room `2.6.1` + SQLCipher `4.9.0`, Google Tink `1.15.0`, Play Services Nearby `19.3.0` & Location `21.3.0`, osmdroid `6.1.18`, Mapsforge `0.20.0`, Retrofit `2.11.0`, Protobuf JavaLite `4.26.1` (`gradle/libs.versions.toml`).
- **Cloud Backend (`cloud/backend`):** Python, FastAPI `>=0.110.0`, SQLAlchemy `>=2.0.0`, Alembic `>=1.13.0` (`10` revision scripts, head `d4f1a2b3c4e5`), Pydantic `>=2.0.0`, Uvicorn (`cloud/backend/requirements.txt`).
- **Map Generator (`cloud/map-generator`):** Debian Bookworm-slim container running `osmium-tool 1.15.0`, `osmosis 0.48.3`, `openjdk-17-jre-headless`, `mapsforge-map-writer 0.20.0` (`mapgen` uid 1000).
- **Web Console (`cloud/frontend`):** React `18.3.1`, Vite `8.3.4`, Tailwind CSS `4.3.5`, Leaflet `1.9.4` + React-Leaflet `4.2.1`, Vitest `5.0.5`.
- **Docker Services:** `docker-compose.yml` defines `db` (`postgis/postgis:16-3.4-alpine`), `redis` (`redis:7-alpine`), `backend`, `map-generator`, `frontend` (host port `5173`). `docker-compose.prod.yml` adds `caddy:2-alpine` (`80/443`), `read_only: true` root filesystems, and `internal` Docker network isolation.
- **External Services Used / Configured:** Google Play Services Nearby & Fused Location (`[CODE-ONLY]`), geofabrik.de (`india-latest.osm.pbf`, `[CODE-ONLY]`), download.mapsforge.org India zone fallback (`[CODE-ONLY]`), OpenStreetMap/OpenTopoMap/Esri XYZ web tiles (`[CODE-ONLY]`). No Firebase/FCM, Sentry, or cloud telemetry backend exists.
- **CI Workflows (`.github/workflows/ci.yml`, `codeql.yml`, `release.yml`):** Triggers on `master`, `main`, `m3-15-to-m3-24-production`; runs `scripts/verify-docs.sh`, Android unit tests, `assembleDebug`, `lintDebug`, backend `pytest`, frontend Vitest/build + bundle secret grep, and `npm audit`.

### 1.2 Fresh Baseline Execution Results (All Re-Run Now)

| Check | Exact Command / Scope | Result & Counts | Evidence Artifact |
|---|---|---|---|
| **Android Build, Test & Lint** | `.\gradlew.bat :core:domain:test testDebugUnitTest assembleDebug lintDebug --console=plain` | **PASS** (`GRADLE_EXIT=0`, `46s`); JUnit XML: **435 tests, 0 failures, 0 errors, 0 skipped** across `72` files; `lintDebug`: **0 errors, 73 warnings** (`app`: 61, `crypto`: 7, `data`: 3, `mesh`: 2) | [02_gradle_build_test_lint.txt](file:///c:/Users/deeks/NEXUS%20SUPPORT/docs/audit/evidence_2026-11-28/02_gradle_build_test_lint.txt), [05_gradle_secret_scan.txt](file:///c:/Users/deeks/NEXUS%20SUPPORT/docs/audit/evidence_2026-11-28/05_gradle_secret_scan.txt) |
| **Backend Pytest** | `python -m pytest cloud/backend -v` | **FAIL (1 flaky test)**: **141 passed, 1 failed**, `3` warnings in `74.86s` (`FAILED test_backend.py::test_ws_realtime_broadcast_delivery`: `assert 'event' == 'sos_alert'`). Isolated re-run `-k test_ws_realtime_broadcast_delivery` -> **1 passed**. | [03_backend_pytest_pip.txt](file:///c:/Users/deeks/NEXUS%20SUPPORT/docs/audit/evidence_2026-11-28/03_backend_pytest_pip.txt), [07_alembic_pip_ws_diag.txt](file:///c:/Users/deeks/NEXUS%20SUPPORT/docs/audit/evidence_2026-11-28/07_alembic_pip_ws_diag.txt) |
| **Dependency Integrity (`pip`)** | `python -m pip check` | **PASS** (`PIP_CHECK_EXIT: 0`, `"No broken requirements found."`) | [07_alembic_pip_ws_diag.txt](file:///c:/Users/deeks/NEXUS%20SUPPORT/docs/audit/evidence_2026-11-28/07_alembic_pip_ws_diag.txt) |
| **Alembic Round-Trip** | `alembic upgrade head` -> `downgrade base` -> `upgrade head` (`cwd=cloud/backend`) | **PASS** (`ALEMBIC_ROUNDTRIP_CODES: 0 0 0`) | [07_alembic_pip_ws_diag.txt](file:///c:/Users/deeks/NEXUS%20SUPPORT/docs/audit/evidence_2026-11-28/07_alembic_pip_ws_diag.txt) |
| **Frontend Vitest, Build & Audit** | `npm --prefix cloud/frontend test -- --run`, `vite build`, `npm audit` | **PASS**: `5 files, 25 tests passed`; `vite build` `3.19s` (`118.35 kB` gzipped JS); `npm audit`: **0 vulnerabilities** | [04_frontend_vitest_build_audit.txt](file:///c:/Users/deeks/NEXUS%20SUPPORT/docs/audit/evidence_2026-11-28/04_frontend_vitest_build_audit.txt) |
| **Secret Scan (`git ls-files`)** | Regex scan across tracked non-test source/config | **0 real PEM/AWS secrets**. `10` dev placeholder hits (`meshlink_gw_dev_secret`, `meshlink_jwt_dev_secret_do_not_use_in_prod` in `.env.example`, `config.py`, `core/data/build.gradle.kts:16`, `docker-compose.yml:49`, `ci.yml`, `e2e_*.py`) | [05_gradle_secret_scan.txt](file:///c:/Users/deeks/NEXUS%20SUPPORT/docs/audit/evidence_2026-11-28/05_gradle_secret_scan.txt) |
| **Docker Compose Bring-Up** | `docker compose up -d --build` + health checks + `down` | **PARTIAL PASS**: Postgres, Redis, Backend (`/health` `200`, `/health/ready` `200` `postgresql`, head `d4f1a2b3c4e5`), Map-Generator, and Frontend (`5173` `200 OK`) healthy; `127.0.0.1:3000` refused (`README` mismatch). Clean teardown. | [06_docker_compose_health.txt](file:///c:/Users/deeks/NEXUS%20SUPPORT/docs/audit/evidence_2026-11-28/06_docker_compose_health.txt) |

### 1.3 Claims Register
Full 20-claim register is maintained in [CLAIMS_REGISTER_2026-11-28.md](file:///c:/Users/deeks/NEXUS%20SUPPORT/docs/audit/CLAIMS_REGISTER_2026-11-28.md). Key contradictions found: outdated hardware validation marks in `DEVICE_TEST_MATRIX.md` & `FINAL_AUDIT.md`, `RELEASE_CHECKLIST.md` wrong keystore env var name, non-existent `TinkCryptoManager`/`OfflineRagManager` filenames in `SECURITY.md`/`ARCHITECTURE.md`, and unimplemented runtime PostGIS queries and Redis usage.

---

## Phase 2: Feature-by-Feature Audit

### Component 1: Android App (`:app`)
- **a) What it does:** Jetpack Compose emergency communicator supporting hold-to-send SOS alerts, encrypted/routed peer chat, nearby peer discovery, responder assignment management, theme switching (`Dark`/`Light`/`Sunlight`), offline medical/emergency guide + local AI assistant shell, debug diagnostics, and offline vector maps.
- **b) Architecture & Key Files:** Single-activity Compose navigation (`MainActivity.kt`, `MeshLinkNavHost.kt`), Hilt DI, WorkManager periodic tasks (`MeshLinkApp.kt`), pure-Kotlin message parser/timeline (`MessageContentMapper.kt`, `ChatTimelineBuilder.kt`), Material 3 themes (`Theme.kt`), and MediaPipe GenAI wrapper (`MediaPipeLocalAiEngine.kt`, `OfflineAiCoordinatorImpl.kt`).
- **c) Feature Status:**

| Feature | Status | Evidence Level | Source / Test |
|---|---|---|---|
| SOS Hold-to-Send (>500ms), haptics, GPS timeout (3s), 5x backoff retry | Working (JVM) | `[VERIFIED-TEST]` / `[CODE-ONLY]` | `SosScreen.kt:574-589`, `SosViewModel.kt:236-368`, `SosViewModelTest` |
| UI `LORA_RF` connection switcher on SOS screen | Missing / Unwired | `[CODE-ONLY]` | `SosScreen.kt:249-256` updates `_activeUplink`, never checked in `SosViewModel.kt:331-368` |
| Typed message bubbles & deterministic ordered timeline | Working (Robolectric) | `[VERIFIED-TEST]` | `MessageContentMapper.kt`, `MessageContentMapperTest`, `ChatTimelineScreenTest` |
| Peer Discovery + manual SAS/digit approval dialog | Partial (no live HW test) | `[VERIFIED-TEST]` / `[NOT-VERIFIED]` | `DiscoveryScreen.kt:119`, `DiscoveryViewModelTest` |
| Assignments accept/status sync + heads-up notification | Working (JVM) | `[VERIFIED-TEST]` | `AssignmentsViewModel.kt`, `AssignmentsViewModelTest`, `AssignmentNotificationHelperTest` |
| Settings, Themes (`DARK`/`LIGHT`/`SUNLIGHT`), Debug Diagnostics | Working (Robolectric) | `[VERIFIED-TEST]` | `SettingsViewModelTest`, `ThemeAndContrastUiTest`, `DiagnosticsScreen.kt` (debug-gated in `MeshLinkNavHost.kt:114`) |
| Offline AI Assistant (MediaPipe Gemma + SHA-256 import + Kill switch) | Partial (runtime unbundled) | `[VERIFIED-TEST]` / `[NOT-VERIFIED]` | `OfflineAiCoordinatorImpl.kt`, `ModelAssetManagerImpl.kt`, `MediaPipeLocalAiEngine.kt` |

- **d) Drawbacks & Limitations:**
  - `[P1, Likely]` On-device LLM (`MediaPipeLocalAiEngine`) requires user to manually side-load a `.task`/`.litertlm`/`.bin` model via SAF (`SettingsScreen.kt:337`); out-of-the-box state is `NOT_INSTALLED` (`OfflineAiCoordinatorImpl.kt:85`).
  - `[P2, Medium]` `SosScreen`'s `Nearby Direct` vs `LoRa RF` selector updates `_activeUplink` only in UI and does not alter `SosViewModel.broadcastSos()`.
  - `[P2, Medium]` `MainActivity` asks permissions and starts `NearbyService` on launch (`MainActivity.kt:87-90`), **but** there is no `BOOT_COMPLETED` receiver (`AndroidManifest.xml`), so mesh scanning stops permanently after reboot until user launches the app.
- **e) Failure Modes & Fallbacks:** No GPS falls back to sending `lat=null, lon=null` (`SosViewModel.kt:248`); missing permissions block `NearbyService` cleanly and display checklist banner via `MeshEnvironmentChecker`; Play Services missing displays `firstBlockingIssue` (`MeshEnvironmentChecker.kt:39`).
- **f) Security Notes:** Debug `DiagnosticsScreen` gated behind `BuildConfig.DEBUG` (`MeshLinkNavHost.kt:114`); cleartext HTTP allowed in `debug` (`network_security_config.xml`) and blocked in `release`; no certificate pinning in `NetworkModule.kt`.
- **g) Test Coverage:** Strong unit/Robolectric coverage (`39` test files in `app/src/test`, including `OfflineMapsUiTest`, `ChatTimelineScreenTest`, `ThemeAndContrastUiTest`, `SosViewModelTest`), **zero** live connected device instrumentation runs verified here.

### Component 2: Mesh / Networking Layer (`:core:mesh` + `:core:crypto` + `:core:data`)
- **a) What it does:** Connects nearby Android devices without internet via Google Play Services Nearby Connections (`Strategy.P2P_CLUSTER`), exchanges ECDH P-256 keys, verifies identity via TOFU + manual SAS tokens, encrypts direct chat and SOS/ACK envelopes with AES-256-GCM and multi-hop routed chat with ECIES, relays up to `maxHops = 7`, and persists unrouted messages up to 48 hours in SQLCipher Room.
- **b) Architecture & Key Files:** `NearbyClient` (`GoogleNearbyClient` production wrapper vs test `FakeNearbyClient`), `NearbyRepositoryImpl.kt`, `MeshRouter.kt`, `RoutingTable.kt`, `SeenMessageCache.kt`, `HandshakeManager.kt`, `EncryptionService.kt`, `EciesService.kt`, `MeshtasticBleTransport` (`MeshtasticTransport.kt`), `SosBeaconAdvertiser.kt`, `SecureDbPassphraseProvider.kt`.
- **c) Feature Status:**

| Feature | Status | Evidence Level | Source / Test |
|---|---|---|---|
| Google Nearby Connections (`P2P_CLUSTER`) transport | Partial (live RF unverified) | `[VERIFIED-TEST]` (Fake) / `[NOT-VERIFIED]` | `NearbyRepositoryImpl.kt:144`, `FakeNearbyClientProtocolTest` |
| ECDH P-256 + HKDF-SHA256 + AES-256-GCM session crypto & ECIES | Working (JVM) | `[VERIFIED-TEST]` | `HandshakeManager.kt:66-108`, `EncryptionServiceTest`, `HandshakeManagerTest` |
| Zero-trust gate dropping unauthenticated Nearby packets | Working (JVM) | `[VERIFIED-TEST]` | `NearbyRepositoryImpl.kt:479-489`, `MeshSecurityHardeningTest` |
| Deduplication, TTL (`maxHops=7`), P10 SOS priority & 48h store-and-forward | Working (Simulated) | `[VERIFIED-TEST]` | `MeshRouter.kt:42-52,134`, `LargeScaleMeshSimTest`, `SafetyInvariant7MeshPriorityQueueTest` |
| Passive BLE SOS beacon advertising & scanning | Partial (Security gap) | `[CODE-ONLY]` / `[NOT-VERIFIED]` | `SosBeaconAdvertiser.kt:55-92`, `NearbyRepositoryImpl.kt:602-620` |
| Meshtastic BLE GATT protobuf bridge | Partial (HW unverified) | `[VERIFIED-TEST]` (Proto) / `[NOT-VERIFIED]` | `MeshtasticTransport.kt:123`, `MeshtasticProtoSerializationTest` |

- **d) Drawbacks & Limitations:**
  - `[P0, High if unverified in field]` Physical 2-phone Nearby Connections, Wi-Fi Direct group negotiation issues on Android 12–16, and BLE packet loss under interference are `[NOT-VERIFIED]`.
  - `[P1, Medium]` **Unauthenticated BLE Beacon Injection:** `SosBeaconAdvertiser` broadcasts plaintext emergency type/GPS/CRC32 manufacturer bytes and `NearbyRepositoryImpl.kt:602-620` converts scanned beacons directly into `MeshPacket.PacketType.SOS` without any cryptographic signature (bounded only by global/per-source rate limits `MAX_BEACONS_PER_MINUTE_GLOBAL = 30`).
  - `[P2, Low]` Hardcoded `SERVICE_ID = "com.meshlink.app"` and single-network discovery; no mesh fragmentation protocol above `MAX_PACKET_BYTES` if JSON message + metadata grows large.
- **e) Failure Modes & Fallbacks:** When no peers exist, `MeshRouter` queues `ROUTED_CHAT` into `PendingMessageDao` (`PENDING_TTL_MS = 48h`) and `SosViewModel` queues SOS into `SosPacketDao`; `AdaptiveScanController` pauses scanning on critical battery (`NearbyRepositoryImpl.kt:579-588`); Google Play Services unavailability breaks `GoogleNearbyClient` cleanly via `onFailure`/`NearbyErrorMapper`.
- **f) Security Notes:** Keystore-unavailable fallback in `SecureDbPassphraseProvider.kt:66-74` stores SQLCipher passphrase encrypted only with a software keyset in SharedPreferences (`meshlink_keyset_prefs`). TOFU pinning stops silent public key replacement once seen, but first-contact MITM relies strictly on manual user verification of auth digits (`DiscoveryScreen`).
- **g) Test Coverage:** Extensive JVM + Robolectric coverage (`19` test files in `core/mesh/src/test`, `6` in `core/crypto/src/test`, `4` in `core/data/src/test`), including deterministic 20-node simulator (`LargeScaleMeshSimTest`); zero multi-device RF measurements in this audit.

### Component 3: Gateway / Cloud Sync (`GatewaySyncWorker.kt`, `NetworkModule.kt`)
- **a) What it does:** `GatewaySyncWorker` (WorkManager) periodically (`15 min`) and on-demand uploads unsynced local SOS packets (`cloudSynced == false`), sends responder assignment transitions, reconciles backend receipts, and pulls server-to-device downlinks into local Room tables.
- **b) Architecture & Key Files:** `GatewaySyncWorker.kt`, `NetworkModule.kt`, `MeshBackendService.kt`, `SettingsRepositoryImpl.kt`, `GatewaySecretStore.kt`, `AssignmentNotificationHelper.kt`.
- **c) Feature Status:**

| Feature | Status | Evidence Level | Source / Test |
|---|---|---|---|
| Runtime URL & Tink-encrypted `X-Gateway-Key` configuration | Working | `[VERIFIED-TEST]` | `NetworkModule.kt:30-69`, `NetworkModuleTest`, `SettingsRepositoryTest` |
| Offline SOS queue + explicit receipt reconciliation | Working (MockWebServer) | `[VERIFIED-TEST]` | `GatewaySyncWorker.kt:165-234`, `GatewaySyncWorkerTest` |
| Backoff retries (`5xx`/`IO`) vs immediate stop (`401`/`403`) | Working | `[VERIFIED-TEST]` | `GatewaySyncWorker.kt:285-319`, `GatewaySyncWorkerTest` |
| Assignment downlinks + Android heads-up notification | Working | `[VERIFIED-TEST]` | `GatewaySyncWorker.kt:237-273`, `AssignmentNotificationHelperTest` |

- **d) Drawbacks & Limitations:**
  - `[P1, Medium]` Pre-shared `X-Gateway-Key` (`core/data/build.gradle.kts:16` defaults debug builds to `"meshlink_gw_dev_secret"`) grants gateway write authority across any `x_organization_id` header passed by caller (`main.py:515`) unless ECDSA device auth is strictly enforced instead of legacy key auth.
  - `[P2, Low]` Batch SOS sync posts all unsynced packets (`GatewaySyncWorker.kt:166`) up to backend cap `500`; if >500 packets accumulate locally, one call exceeds `main.py:512` (`HTTP 400`).
- **e) Failure Modes & Fallbacks:** `.invalid` production URL or blank key returns `Result.failure()` immediately without spinning (`GatewaySyncWorker.kt:131-141`); HTTP `401/403` fails cleanly; network timeouts / TLS / `429` return `Result.retry()` with exponential backoff (`15s` on-demand, `30s` periodic).
- **f) Security Notes:** Debug build permits cleartext HTTP (`network_security_config.xml`), release blocks cleartext HTTP; OkHttp lacks certificate pinning (`NetworkModule.kt:25-72`), trusting all system CAs.
- **g) Test Coverage:** `GatewaySyncWorkerTest` & `NetworkModuleTest` exercise HTTP `401`, `403`, `429`, `MockWebServer` SOS upload/receipt/downlink, and assignment sync `[VERIFIED-TEST]`.

### Component 4: Cloud Backend (`cloud/backend`)
- **a) What it does:** FastAPI REST + WebSocket server managing gateway SOS ingestion, incident triage/lifecycle (`REPORTED` -> `TRIAGED` -> `DISPATCHED` -> `ON_SCENE` -> `RESOLVED` -> `CLOSED`), responder/team dispatch, outbox event streaming, multi-tenant user/device RBAC, audit logs, and on-demand offline map regions.
- **b) Architecture & Key Files:** `main.py` (`1242` lines), routers under `app/api/v1/{admin,auth,devices,dispatch,events,incidents,maps}.py` (`28+` v1 routes + legacy routes + `/ws/alerts`, `/ws/events`), SQLAlchemy models (`16` models), Alembic migrations (`10` scripts, head `d4f1a2b3c4e5`), `app/core/{config,rbac,security,device_auth,database}.py`, `app/services/*`.
- **c) Feature Status:**

| Feature | Status | Evidence Level | Source / Test |
|---|---|---|---|
| Gateway SOS & location sync (`/api/v1/sync/*`, `/api/sync/*`) | Working | `[VERIFIED-TEST]` | `main.py:498-980`, `test_pg_p29`, `test_pg_p31` |
| Incident & dispatch state machines + partial-unique lock | Working | `[VERIFIED-TEST]` | `incident_service.py`, `dispatch_service.py`, `test_pg_p17` |
| JWT + RBAC (`admin/commander/dispatcher/responder/viewer/device`) + tenant scoping | Working | `[VERIFIED-TEST]` | `rbac.py`, `admin.py`, `devices.py`, `test_pg_p2`, `test_pg_p25` |
| Admin health, status chain, reassign, escalate, close, users, CSV audit logs | Working | `[VERIFIED-TEST]` | `admin.py`, `test_pg_p34_admin_dispatch_features.py` |
| WebSocket ticket auth, origin check, replay (`since_seq`) | Partial (1 flaky broadcast order test) | `[VERIFIED-RUN]` | `main.py:1101-1239`, `03_backend_pytest_pip.txt:153` (`test_ws_realtime_broadcast_delivery`) |
| PostGIS spatial queries in runtime dispatch | Missing (DDL only) | `[CODE-ONLY]` | `3b9a1f28e05c` adds columns; runtime uses Python Haversine (`incident_service.py:29`) |
| Push notification fallback (`push_notification_service.py`) | Prototype / Mock only | `[CODE-ONLY]` | No FCM/APNs/WebPush; in-memory `delivery_records` & `_push_provider_failing` hook |
| Redis distributed rate limits / WS state | Missing (Unused) | `[CODE-ONLY]` | Redis container in Compose; zero Python references in `cloud/backend` |

- **d) Drawbacks & Limitations:**
  - `[P0, High in misconfigured prod]` `main.py:173-185` (`init_db()`) seeds `admin` with hardcoded password `"op_token_valid_1"` whenever `users` table is empty.
  - `[P1, High]` Legacy gateway key auth (`verify_gateway_write`) trusts caller-supplied `X-Organization-Id` (`main.py:515`), allowing any gateway key holder to inject into `"org-default"` or another known org ID unless ECDSA per-device auth is enforced.
  - `[P1, Medium]` `test_ws_realtime_broadcast_delivery` failed in full suite (`assert 'event' == 'sos_alert'`) because `main.py:774` runs `process_outbox_batch` (scheduling `"type": "event"`) before `await alert_manager.broadcast_sos` (`line 784`).
  - `[P2, Medium]` `_ip_request_history` (`main.py:82`), `_ws_tickets` (`security.py`), `push_fallback_service`, and `CORS`/WS cap (`50` max connections) live in single-process memory, breaking multi-worker Uvicorn scaling.
- **e) Failure Modes & Fallbacks:** DB outage fails `/health/ready` with `HTTP 503` and triggers SQL rollback + `500` on writes; production startup blocks dev credentials/origins/SQLite (`config.py:91-120`); SQLite dev mode runs additive `ALTER TABLE` helper `_ensure_additive_columns_sqlite`.
- **f) Security Notes:** Constant-time `secrets.compare_digest` used for API keys/JWT HMAC; PBKDF2/scrypt hashing via `security.py`; CSV audit export (`admin.py:410`) returns sanitized rows. See Phase 3 Security for pentest findings.
- **g) Test Coverage:** `24` test files (`142` cases): `141` passed + `1` order-dependent fail in full run; `test_alembic_migrations_roundtrip` and CLI `alembic upgrade/downgrade/upgrade` both passed `[VERIFIED-RUN]`.

### Component 5: Web Admin / Dispatch Console (`cloud/frontend`)
- **a) What it does:** React + Leaflet tactical dashboard displaying live SOS queue, interactive map (`RF MESH` / `TERRAIN` / `SATELLITE` / `LOCAL OFFLINE` XYZ tiles), unmapped incident drawer, dispatch/reassign/close modals, formatted incident timeline, system health, RBAC device/user administration, and audit log viewer/CSV export.
- **b) Architecture & Key Files:** `App.jsx` (`483` lines), `api.js`, `sound.js`, `utils/payloadFormatter.js`, `components/{LoginTerminal,TopHUD,IncidentQueue,TacticalMap,DispatchPanel,EventTimeline,AdminOperationsPanel}.jsx`.
- **c) Feature Status:**

| Feature | Status | Evidence Level | Source / Test |
|---|---|---|---|
| Operator login + JWT/`sessionStorage` token storage | Working | `[VERIFIED-TEST]` | `LoginTerminal.jsx`, `App.jsx:30,228-249`, `App.test.jsx` |
| Live SOS queue + search/severity filter + audio/browser alerts + `NEW` badge | Working | `[VERIFIED-TEST]` | `IncidentQueue.jsx`, `AdminConsoleUpgrade.test.jsx` |
| Typed `payloadFormatter.js` preventing raw JSON display (`DEV` raw toggle) | Working | `[VERIFIED-TEST]` | `payloadFormatter.js`, `payloadFormatter.test.js` |
| TacticalMap zero-fabrication (`null`/`(0,0)` quarantined) + local XYZ tile toggle | Working | `[VERIFIED-TEST]` | `TacticalMap.jsx:78-135`, `TacticalMap.test.jsx`, `TacticalCommandCenter.test.jsx` |
| WS auto-reconnect + REST backfill + `since_seq` replay dedupe | Working | `[VERIFIED-TEST]` | `App.jsx:114-208`, `AdminConsoleUpgrade.test.jsx` |
| Dispatch / Reassign / Escalate / Close + Admin Devices/Users/Audit CSV | Working | `[VERIFIED-TEST]` | `DispatchPanel.jsx`, `AdminOperationsPanel.jsx` |

- **d) Drawbacks & Limitations:**
  - `[P2, Medium]` Real control-room gaps: no shift-handover logbook, no multi-monitor popout/detachment, no printable SITREP PDF, no automatic audio alert mute-timer/SOP checklist, and default map center starts in San Francisco (`[37.7749, -122.4194]`, `TacticalMap.jsx:126`) despite backend offline maps defaulting to India.
  - `[P2, Medium]` Token held in browser `sessionStorage` (`App.jsx:30`) rather than `HttpOnly` cookies (standard XSS risk if third-party scripts ever added).
- **e) Failure Modes & Fallbacks:** WS close schedules `1s–30s` exponential reconnect + shows warning indicator; `401/403` auto-logs out; offline tiles switch status badge cleanly (`ONLINE TILES` / `OFFLINE TILES` / `NO MAP TILES`); responsive `390px` mobile tab layout (`App.jsx:52`).
- **f) Security Notes:** CI explicitly greps built `dist/` bundle to ensure dev secrets are not bundled (`.github/workflows/ci.yml:170`).
- **g) Test Coverage:** `5` Vitest files (`25/25` passed) + clean `vite build` `[VERIFIED-RUN]`. Live Playwright Chromium tests exist in `docs/evidence/admin_panel_2026-11-28/` from prior commit (`[DOC-ONLY]` in this audit; not re-run here).

### Component 6: Android Admin Dashboard (`app/ui/admin/`)
- **a) What it does:** Mobile command console inside the Android app allowing operators/commanders to sign in, inspect backend/DB/WS/outbox health, view merged cloud + local Room incidents, expand 6-step provenance/status chains, assign responders, and escalate incidents (`AdminDashboardScreen.kt`, `AdminDashboardViewModel.kt`).
- **b) Architecture & Key Files:** `AdminDashboardScreen.kt` (`468` lines), `AdminDashboardViewModel.kt` (`283` lines), `MeshBackendService.kt`.
- **c) Feature Status:**

| Feature | Status | Evidence Level | Source / Test |
|---|---|---|---|
| Operator sign-in + offline local SOS fallback preview + 6-step status chain | Working (JVM) | `[VERIFIED-TEST]` | `AdminDashboardViewModel.kt:69-229`, `AdminDashboardViewModelTest` |
| Responder dispatch & priority escalation actions | Working (JVM) | `[VERIFIED-TEST]` | `AdminDashboardViewModel.kt:232-276`, `AdminDashboardViewModelTest` |
| Device revoke, user RBAC management, audit log filtering, map view | Missing (Web only) | `[CODE-ONLY]` | Present in `AdminOperationsPanel.jsx` / `TacticalMap.jsx`, absent on Android Admin |

- **d) Drawbacks & Limitations:**
  - `[P2, Medium]` No reassign modal, no close-with-notes action, no device revocation/user creation/audit CSV export, and `AdminIncidentCard` displays `incident.message` directly rather than formatting JSON via `MessageContentMapper` (`AdminDashboardViewModel.kt:82,100`).
  - `[P3, Low]` Stored `authHeader` is in-memory only (`AdminDashboardViewModel.kt:59`), lost on process death; HTTP `401` displays error text without clearing `isAuthenticated = false`.
- **e) Failure Modes & Fallbacks:** When unauthenticated or offline, merges local Room `SosPacketDao` items and builds synthetic 6-step local status chains (`AdminDashboardViewModel.kt:195-218`).
- **f) Test Coverage:** Covered by `AdminDashboardViewModelTest` `[VERIFIED-TEST]`; on-device Compose interaction `[NOT-VERIFIED]`.

### Component 7: Offline Maps (On-Demand 20 km Privacy Grid System)
- **a) What it does:** Snaps each user's coordinates locally to an `0.08°` (`~8.9 km`) privacy grid cell, requests a `5–30 km` (default `20 km`) `.map` region from FastAPI -> non-root `map-generator` container (`osmium` + `osmosis` + `mapsforge-map-writer`), downloads via HTTP `Range` resume with SHA-256 + Mapsforge header checks into `filesDir/offline_maps/`, and renders offline in `MeshMapScreen` (`osmdroid` + `MapsforgeTileSource`) alongside live GPS.
- **b) Architecture & Key Files:** `MapGridSnapper.kt`, `OfflineMapRegionEntity.kt`/`Dao.kt` (Room v17 `MIGRATION_16_17`), `MapDataManager.kt`, `OfflineMapSyncWorker.kt`, `MapDownloadScreen.kt`, `MapDownloadViewModel.kt`, `MeshMapScreen.kt`, `MeshMapViewModel.kt`, `cloud/backend/app/api/v1/maps.py`, `cloud/backend/app/services/map_region_service.py`, `cloud/map-generator/{Dockerfile,generator_server.py}`.
- **c) Feature Status:**

| Feature | Status | Evidence Level | Source / Test |
|---|---|---|---|
| Privacy grid snapping (`0.08°` cell) + HTTP `422` rejection of raw lat/lon | Working | `[VERIFIED-TEST]` | `MapGridSnapper.kt`, `maps.py:45-48`, `MapGridSnapperTest`, `test_pg_p35_maps_regions.py` |
| Backend DB job queue, quota (`20/day`), LRU eviction, HTTP `Range` (`206`/`416`) | Working | `[VERIFIED-TEST]` | `map_region_service.py`, `maps.py:156-231`, `test_pg_p35_maps_regions.py` |
| Non-root Docker `.map` generation from PBF extract | Working (on cached extract) | `[VERIFIED-RUN]` (`task-1393` / `task-1624` prior to read-only check; image verified in Compose) | `cloud/map-generator/{Dockerfile,generator_server.py}` |
| Android `MapDataManager` + `OfflineMapSyncWorker` (`Range`, SHA-256, `StatFs`, LRU, zone fallback) | Working (Robolectric) | `[VERIFIED-TEST]` | `MapDataManagerTest`, `OfflineMapSyncWorkerTest` |
| Android UI (`Download my area`, `5–30 km` slider, metered prompt, `Outside your downloaded map`, `© OpenStreetMap contributors`) | Working (Robolectric UI) | `[VERIFIED-TEST]` | `MapDownloadScreen.kt`, `MeshMapScreen.kt`, `OfflineMapsUiTest`, `MapDownloadViewModelTest` |
| Live phone Wi-Fi download + Airplane Mode offline render + GPS dot check | **Unverified** | `[NOT-VERIFIED]` | No physical phone attached (`adb devices` empty) |
| Automated monthly Geofabrik download & Compose cron schedule | Missing (Manual CLI only) | `[CODE-ONLY]` | `python -m app.cli maps refresh-extract` exists, but no cron container / lifespan scheduler in `docker-compose*.yml` |

- **d) Drawbacks & Limitations:**
  - `[P1, High]` On a clean `docker compose up`, `india-latest.osm.pbf` (`~1.6 GB`) is NOT automatically downloaded; `POST /api/v1/maps/regions` builds fail until an operator runs `python -m app.cli maps refresh-extract` or seeds the volume (Android then falls back to `117–520 MB` `download.mapsforge.org` zone files if online).
  - `[P1, Medium]` If `MAPS_GENERATOR_URL` is empty (non-Docker backend), `POST /api/v1/maps/regions` leaves jobs `"queued"` indefinitely without running `BackgroundTasks` (`maps.py:133`).
  - `[P2, Medium]` Real 20 km `.map` build takes `~2m 06s` and `~1.36 GB` peak RSS for dense cities (Bengaluru), so concurrent unique-cell requests can queue up behind the single generator worker.
- **e) Security & Attribution:** `shell=False` strictly enforced; `region_id` regex + `is_relative_to` prevent path traversal; `"© OpenStreetMap contributors"` shown on `MeshMapScreen` and `MapDownloadScreen` and documented in `docs/OFFLINE_TILES_GUIDE.md`.

### Component 8: Other Modules & Root Assets
- **`adapters/` (`CLAUDE.md`, `GEMINI.md`, `GPT_OSS.md`):** **Documentation only** (IDE/agent prompt notes).
- **Meshtastic / LoRa Protobuf (`core/mesh/src/main/proto/{mesh,portnums}.proto`, `MeshtasticTransport.kt`):** **Prototype** (BLE GATT & protobuf serialization tested `[VERIFIED-TEST]`, real LoRa hardware `[NOT-VERIFIED]`, UI selector disconnected `[CODE-ONLY]`).
- **`scripts/` (`seed_demo.py`, `verify-docs.sh`, `inspect_elf_alignment.py`, `scan_pii.py`, `validate-*.ps1`, etc.):** **Implemented utility scripts** (`verify-docs.sh` runs in CI; `DEMO_5_MIN.md` & `seed_demo.py` support demos).
- **`cloud/backend/benchmark_load_capacity.py` & `benchmark_results.json`:** **Prototype benchmark artifacts** (`[DOC-ONLY]`/`[NOT-VERIFIED]` in this audit).
- **`paper/` (`nexus_support_ieee_paper.{tex,pdf}`) & `report/` (`Nexus_Support_Project_Report_v2.tex`, `nexus_support_project_report.{tex,pdf}`):** **Documentation / academic deliverables** outside runtime codebase.

---

## Phase 3: Cross-Cutting Assessment

### 3.1 Security & Penetration Findings
- **Assets & Trust Boundaries:** Field plaintext messages, emergency medical profiles (`meshlink_profile` SharedPreferences), ECDSA/ECDH keys, SQLCipher DB passphrase, gateway API key, operator JWT/tokens, and backend PostgreSQL multi-tenant data.
- **Concrete Findings (with Evidence):**
  - **[P0 / High]** Auto-seeded default admin account in `main.py:173-185`: `init_db()` inserts `username="admin"` with password `"op_token_valid_1"` on an empty DB without checking `IS_DEV`. *Pentest risk:* First-boot production takeover if `init_db` runs before custom admin creation.
  - **[P1 / High]** Cross-tenant header trust on legacy `X-Gateway-Key` (`main.py:515`, `rbac.py:326`): Because all legacy gateway devices share a static key, a gateway client passing arbitrary `X-Organization-Id` writes/reads into that tenant unless strict per-device ECDSA auth is mandated.
  - **[P1 / Medium]** Keystore fallback weakens DB-at-rest protection (`SecureDbPassphraseProvider.kt:66-74`): Software Tink keyset in `SharedPreferences` falls back silently if AndroidKeyStore fails. Also `meshlink_profile` (`SosViewModel.kt:259` blood group/allergies/medications) sits in plain unencrypted `SharedPreferences` rather than Tink/SQLCipher!
  - **[P1 / Medium]** Unauthenticated raw BLE SOS spoofing (`SosBeaconAdvertiser.kt:55-64`, `NearbyRepositoryImpl.kt:602-620`): Attacker within BLE range can inject arbitrary unverified SOS alerts (rate-limited only to 30/min globally).
  - **[P2 / Medium]** Missing OkHttp certificate pinning (`NetworkModule.kt:25-72`) and unpruned IP rate-limit dict (`main.py:82-109`).
- **What was tested vs not tested:** RBAC, IDOR (`test_pg_p4`), tenant isolation (`test_pg_p25`), revoked keys, JWT expiry, path traversal, and dev-secret blocking in `production` are tested in `pytest` `[VERIFIED-TEST]`. Dynamic penetration testing against live Compose/Android builds was NOT performed (`[NOT-VERIFIED]`).

### 3.2 Reliability & Data Integrity
- **Delivery Semantics:** Local SOS & chat persistence are durable (Room/SQLCipher); gateway SOS ingestion provides **at-least-once idempotent upload** keyed by `uuid` (`main.py:536`); backend outbox allocates monotonic `stream_seq` for gapless WebSocket/REST replay (`outbox_publisher.py`).
- **Known Gaps:** `test_ws_realtime_broadcast_delivery` outbox-vs-direct-WS ordering race (`main.py:774` vs `784`); single-process memory stores (`_ws_tickets`, `_ip_request_history`, `push_fallback_service`); 500-packet ceiling on `sync_sos`; Android `MessageRepository` lacks delivery acknowledgment across >1 hop when route changes mid-flight (best-effort flooding).

### 3.3 Performance & Scale
- **Measured in This Audit:**
  - `[VERIFIED-RUN]` Android Gradle full build + `435` unit tests + `lintDebug`: `46s` (warm daemon), `2m 29s` (clean full compile earlier).
  - `[VERIFIED-RUN]` Frontend Vitest: `9.54s`; Vite prod build: `3.19s` (`118.35 kB` gzip JS).
  - `[VERIFIED-RUN]` Backend Pytest: `74.86s` (`142` cases).
  - `[VERIFIED-RUN]` 20 km `.map` generation (Bengaluru): `2m 06.34s` (`osmium` + `osmosis`), `~1.36 GB` peak RSS, `34 MB` output; 5 km cell E2E: `~1m 39s`, `22.1 MB`.
- **Not Measured:** Real Nearby Connections multi-phone latency/throughput, battery drain per hour on phones, PostgreSQL load throughput (`benchmark_results.json` was not re-run — `[NOT-VERIFIED]`). Suggested method: instrumented `MeshPerformanceTest` on 2–3 physical phones + `locust`/k6 against `docker-compose.prod.yml` Postgres.
- **Design Limits:** `MAX_HOPS = 7`, `PENDING_TTL_MS = 48h`, `MAX_UNVERIFIED_BEACONS = 100`, backend WS connection cap `50`, `sync_sos` batch `500`, map radius hard cap `30 km`, map daily device quota `20`, map cache cap `5 GiB`.

### 3.4 Privacy, Safety & Legal
- **Location & Medical Privacy:** Offline map requests snap locally (`~8.9 km` cells) and backend rejects raw lat/lon (`extra="forbid"`, HTTP `422`). SOS beacons intentionally transmit GPS/medical summary when user enables toggles; **gap:** `meshlink_profile` medical fields sit in plaintext `SharedPreferences` instead of encrypted storage.
- **Safety Disclaimer:** Codebase & README properly frame this as an academic/operational prototype, **not** certified replacement for `112`/`911`. `docs/PRIVACY.md` contains a dead Windows `file:///` path (`line 3`) that violates portability/store compliance!
- **Licences & Attribution:** Repo license MIT (`LICENSE`); Android OSM & Offline Maps display `"© OpenStreetMap contributors"` (`ODbL` / `TacticalMap.jsx` / `MeshMapScreen.kt` / `MapDownloadScreen.kt`).

### 3.5 Operability & Code Quality
- **Operability Gaps:** No `map-generator` healthcheck in `docker-compose.yml`; no automated monthly PBF download cron; `RELEASE_CHECKLIST.md` wrong keystore variable (`MESHLINK_KEYSTORE_FILE`); `README.md` port `3000` vs Compose `5173`.
- **Code & Test Quality (`OPINION`):** Modular architecture (`:core:domain` pure Kotlin, typed `MessageContentMapper`, explicit state machines) and real `MockWebServer`/Robolectric/Room migration tests are solid engineering strengths. However, `NearbyRepositoryImpl.kt` (`1425` lines) and `main.py` (`1242` lines) are oversized god files; `test_ws_realtime_broadcast_delivery` exhibits async timing coupling; and many mesh/AI/push tests verify mocked wrappers rather than hardware reality.

---

## Phase 4: Fallback Matrix
See [FALLBACK_MATRIX_2026-11-28.md](file:///c:/Users/deeks/NEXUS%20SUPPORT/docs/audit/FALLBACK_MATRIX_2026-11-28.md) covering all 21 failure scenarios across components with exact code/test evidence and gaps.

---

## Phase 5: Honest Status & Recommendations

### 5.1 Readiness Scorecard (`0–5`; max `3` if `[NOT-VERIFIED]`)

| Area | Score | Evidence Level | One-Line Justification |
|---|---|---|---|
| **SOS Flow (Android)** | **3 / 5** | `[VERIFIED-TEST]` / `[NOT-VERIFIED]` (HW) | Durable queue, hold gesture, GPS fallback, and retry tests pass on JVM/Robolectric, but real device UI/radio flow is unverified and `LORA_RF` toggle is unwired. |
| **Mesh Transport** | **2 / 5** | `[VERIFIED-TEST]` (Sim) / `[NOT-VERIFIED]` (RF) | Nearby/Meshtastic abstractions and 20-node simulator pass, but 0 physical phones tested and no `BOOT_COMPLETED` recovery exists. |
| **Mesh Security** | **3 / 5** | `[VERIFIED-TEST]` / `[CODE-ONLY]` | AES-256-GCM/ECIES/zero-trust tests pass, but unencrypted BLE beacon injection, Keystore software fallback, plaintext `meshlink_profile`, and missing cert pinning remain. |
| **Cloud Sync** | **4 / 5** | `[VERIFIED-TEST]` | `GatewaySyncWorker` retries, 401/403 stopping, idempotency, receipts, and downlinks are thoroughly tested via MockWebServer; legacy shared gateway key limits tenant certainty. |
| **Backend API** | **3 / 5** | `[VERIFIED-RUN]` (1 fail) | Rich RBAC/state-machine/Alembic tests pass (`141/142`), but `test_ws_realtime_broadcast_delivery` failed in full suite, `init_db` seeds default `admin`, and Redis/PostGIS runtime claims are unimplemented. |
| **Web Admin Console** | **4 / 5** | `[VERIFIED-TEST]` / `[VERIFIED-RUN]` | `25/25` Vitest + clean `vite build` + `0` npm vulns + formatted timeline & WS backfill; lacks control-room SOP features and starts centered on US instead of India. |
| **Android Admin** | **3 / 5** | `[VERIFIED-TEST]` | Status chain, dispatch, escalation, and offline Room fallback work in tests; lacks close/reassign/device/user/audit features and `MessageContentMapper` formatting. |
| **Offline Maps** | **3 / 5** | `[VERIFIED-TEST]` / `[NOT-VERIFIED]` (Phone) | Privacy snapping, HTTP `Range`, SHA-256, non-root Docker build, and UI tests pass, but physical Airplane Mode check and auto extract refresh cron are missing. |
| **UX / Accessibility** | **3 / 5** | `[VERIFIED-TEST]` / `[NOT-VERIFIED]` (TalkBack) | Themes (`Light/Dark/Sunlight`), reduced-motion guards, and `48dp`/`44px` layouts verified in unit tests; live TalkBack/200% device walkthrough unverified. |
| **Testing** | **3 / 5** | `[VERIFIED-RUN]` | Strong 435 Android + 141/142 Pytest + 25 Vitest coverage, downgraded for 1 WS race failure and heavy reliance on mocks over device E2E. |
| **Deployment** | **2 / 5** | `[VERIFIED-RUN]` / `[CODE-ONLY]` | Compose stack boots healthily, but `RELEASE_CHECKLIST.md` has wrong keystore env var, `3000` vs `5173` port mismatch, unused Redis, and manual 1.6 GB OSM seeding. |
| **Documentation** | **2 / 5** | `[CODE-ONLY]` | Thorough operational guides exist, but key docs contain outdated hashes/heads, broken Windows path (`PRIVACY.md`), wrong filenames, and contradicted PostGIS claims. |

### 5.2 Overall Verdict
**VERDICT: `PILOT READY (limited, supervised)`**  
*(Not `PRODUCTION READY`: physical two-phone mesh, multi-hop relay, physical phone offline-map Airplane Mode test, release keystore signing, remediation of `admin` auto-seeding, and fixing the full-suite WS test race are mandatory before production field reliance.)*

### 5.3 Top 10 Ranked Risks & Prioritized Remediation

| Rank | Risk | Sev | Effort | Concrete Fix & Proving Test |
|---|---|---|---|---|
| 1 | `test_ws_realtime_broadcast_delivery` fails (`'event'` != `'sos_alert'`) under full `pytest` run (`main.py:774` vs `784`) | P1 | S | Emit `"sos_alert"` consistently or await explicit event type filtering in `test_backend.py`; prove via `python -m pytest cloud/backend -v` achieving `142/142`. |
| 2 | Zero physical-device verification of 2-phone Nearby SOS, 3-phone multi-hop, or phone Airplane Mode offline maps | P0 | M | Execute `TWO_DEVICE_TEST_CHECKLIST.md` + `offline_maps_2026-11-28/PHYSICAL_DEVICE_CHECKLIST.md` on 2+ Android phones and archive ADB/logcat/screenshot proof. |
| 3 | `main.py:173` auto-seeds `admin` with `"op_token_valid_1"` even when `ENVIRONMENT=production` | P0 | S | Skip auto-seeding whenever `ENVIRONMENT == "production"` (require CLI `create-admin`); prove with `pytest` asserting `users` remains empty in prod mode. |
| 4 | `RELEASE_CHECKLIST.md:23` uses `MESHLINK_KEYSTORE_FILE` while `app/build.gradle.kts:30` reads `MESHLINK_KEYSTORE_PATH` (plus no `assembleRelease` test run) | P1 | S | Fix doc + accept both env vars in Gradle, generate test release keystore in CI, and verify `assembleRelease` produces signed APK (`apksigner verify`). |
| 5 | `SosBeaconAdvertiser` injects unauthenticated raw BLE SOS packets into `NearbyRepositoryImpl:609` | P1 | M | Tag unverified BLE beacons visually/structurally as `"UNVERIFIED_BLE_BEACON"` (separate from AES-GCM authenticated SOS) or add truncated HMAC/Ed25519 signature (`MeshSecurityHardeningTest`). |
| 6 | Unencrypted medical profile (`meshlink_profile` SharedPreferences) & Keystore-unavailable software passphrase fallback | P1 | S | Store `meshlink_profile` via Tink AEAD / Room (`PreferenceManager` migration test) and warn user explicitly when hardware Keystore fails. |
| 7 | `cloud/backend` runs single-process in-memory rate limits, WS tickets, and simulated `PushNotificationFallbackService`, leaving `redis` container unused | P1 | L | Back rate limiter & WS tickets with Redis in `ENVIRONMENT=production` (`docker compose` multi-worker test) or remove unused `redis` service cleanly. |
| 8 | Fresh Compose deployment lacks `india-latest.osm.pbf` (~1.6 GB) and monthly cron refresh, breaking per-cell maps out of the box | P2 | M | Add optional init/cron profile or clear `/maps/health` error banner in Android (`extract_present=false` fallback message) + Compose healthcheck on `map-generator`. |
| 9 | `SosScreen`'s `LORA_RF` radio pill is disconnected from `SosViewModel.broadcastSos()` & `No` TLS cert pinning in `NetworkModule.kt` | P2 | M | Wire `activeUplink` into `MeshRouter`/transport selection (`SosViewModelTest`) and add optional pinset config for prod TLS domains. |
| 10 | Outdated/contradicted documentation (`ARCHITECTURE.md` PostGIS/filenames, `PRIVACY.md` dead C:\ path, `README` port `3000`, `DEVICE_TEST_MATRIX.md` old stamp) | P2 | S | Update docs to match `main.py`/`dispatch_service.py`/Compose ports and run `scripts/verify-docs.sh` in CI. |

### 5.4 Viva / Pitch Talking Points
- **What this project can honestly claim today:**
  - Verified Android clean build (`435` unit/Robolectric/Room migration tests passing, `0` lint errors), clean React dashboard (`25` Vitest tests, Vite build, `0` npm vulns), privacy-snapped offline Mapsforge generation tested in Docker, and enforced RBAC/multi-tenant state machines in FastAPI (`141/142` pytest, `alembic` round-trip clean).
  - Real offline store-and-forward architecture (SQLCipher + WorkManager + typed JSON-safe UI + WebSocket `since_seq` replay) designed and verified through unit/mock integration suites.
- **What it must NOT claim yet:**
  - Live field-tested two-phone or multi-hop wireless mesh delivery on current branch (`[NOT-VERIFIED]`).
  - Working end-to-end LoRa hardware radio transmission (`[NOT-VERIFIED]`), real push notifications (FCM/APNs not implemented), PostGIS spatial SQL queries (unused in Python runtime), or full production deployment readiness.

### 5.5 Anticipated Viva Questions & Honest Short Answers
1. *Why did one backend test fail during your audit?* Because `sync_sos()` schedules an `"event"` via `outbox_publisher` before `await broadcast_sos()`, so under full-suite event loop timing `"event"` occasionally reaches the WebSocket client ahead of `"sos_alert"`.
2. *Did you test two phones communicating without Wi-Fi/internet on this code?* No — zero phones were connected during the audit, so Nearby Connections RF behavior rests on `FakeNearbyClientProtocolTest` and `LargeScaleMeshSimTest`, not physical RF validation.
3. *Why does `docker-compose.yml` start Redis and PostGIS if the code doesn't query them?* PostGIS columns are created by Alembic migration `3b9a1f28e05c` for future spatial queries, while runtime proximity still uses Python Haversine so SQLite tests work; Redis is provisioned as infrastructure scaffolding not yet wired into FastAPI workers.
4. *Is the app safe if a phone with offline maps or medical info is lost?* The Room database uses SQLCipher with a Tink AEAD passphrase, though medical profile prefs (`meshlink_profile`) sit in standard private `SharedPreferences` and should be migrated into Tink/Room.
5. *If internet is off during a disaster, how does the 20 km offline map work?* Only if the user already cached their area map (or pre-loaded `.map` files via USB) before losing internet; offline Mapsforge rendering works without network requests, though this still needs a physical Airplane Mode test on a phone.

---

## Honest Summary (For Non-Technical Readers)
Nexus Support is an early-stage emergency communication system built to help people send SOS distress signals between nearby phones when cell towers fail, pass those alerts through any connected gateway phone to a rescue dispatch website, and keep basic street maps available offline. In our technical inspection on this computer, the Android phone software (`435` automated checks), rescue website (`25` checks), and backend database tools mostly built and passed automated tests cleanly. However, **we had no real phones or LoRa radios connected during this audit**, so wireless phone-to-phone messaging, multi-phone relaying, and Airplane Mode offline map viewing on an actual handset have **not** been proven yet. We also found important gaps before real emergency use: one automated web-alert test failed intermittently when run with the full suite, the server still creates a default `"admin"` password on an empty database unless blocked, the deployment checklist names the wrong signing key variable, real mobile push notifications are only simulated, and a new server starts empty until an operator downloads the `1.6 GB` India map file. Because of this, Nexus Support is ready only for **supervised classroom/lab demonstrations (`PILOT READY (limited, supervised)`)**, not real-world unsupervised disaster response.
