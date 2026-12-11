# STATE.md — Nexus Support System State

**Phase:** PHASE 8 COMPLETE (Next: Phase 9 — awaiting `"go"`; Task 8.5 skipped by owner)  
**Branch:** `m3-15-to-m3-24-production`  
**Baseline Commit (pre-Phase 0 docs):** `c367b65` (`Phase 0 baseline`: `1ccb65c`)  
**Roadmap:** `.gsd/ROADMAP.md` | **Spec:** `.gsd/SPEC.md` | **Gap Report:** `docs/evidence/v1_0_beta_gap_report.md`  
**Classification:** `HOLD FOR PHASE 9–10 LAUNCH GATES (Phase 8 complete — ktlint/detekt/Kover/ruff/mypy CI gates active, DTO camelCase cleanup verified on Gson + R8 + unchanged Room schema, MeshRouter & NearbyRepositoryImpl characterized & split cleanly with 0 detekt baseline in :core:mesh/:core:crypto, Compose exec -T Postgres DR fixed, and 10/10 GitHub CI jobs green on 014d249)`

---

## 1. Verified Test Baselines (Updated 2026-12-11 — Phase 8 Exit)

| Suite / Gate | Exact Executed Result | Command | Evidence & Level |
|---|---|---|---|
| Android + Domain JVM Unit, Lint, Kover & Staging/Release R8 APK | **586 PASSED, 0 FAILED, 0 SKIPPED** across `101` suites (`:app`: `302/51`, `:core:mesh`: `189/32`, `:core:data`: `38/7`, `:core:crypto`: `31/7`, `:core:domain`: `26/4`), `ktlintCheck`, `detekt` (`0` issues in `:core:mesh`/`:core:crypto`), Kover floors (`:app 47%`, `:core:domain 60%`, `:core:crypto 72%`, `:core:data 21%`, `:core:mesh 60%`), `verifyComposeStringsLint`, `lintDebug`, `assembleStaging` & `assembleRelease` R8 (`-PallowUnsignedRelease`), plus **2-CPU Linux Step 6** (`277` tasks `BUILD SUCCESSFUL in 7m 14s`) and **CI Run `48833400295` (`014d249`) green** | `./gradlew testDebugUnitTest testStagingUnitTest :core:domain:test koverVerifyDebug :core:domain:koverVerifyJvm` & CI `Android Unit & Migration Tests` / `Android Build & Lint` | **L1 / L2 (Linux CI)** — Phase 8 Exit (`014d249`) |
| Perf Budgets & ART Baseline Profile Script Gate | **3 / 3 PASSED** (`scripts/test_check_perf_budgets.py`) & `PERF BUDGET CHECK PASSED` on `app-staging.apk` (`assets/dexopt/baseline.prof`) | CI `Android Build & Lint` (`python3 -m unittest scripts/test_check_perf_budgets.py -v` & `check_perf_budgets.py --verify-config`) | **L1 / L2 (Linux CI)** — `014d249` |
| Cloud Backend (`pytest` + Compose `db`/`redis` + `ruff` + `mypy` + `pip-audit`) | **270 / 270 PASSED, 0 SKIPPED** in CI `Cloud Backend Pytest` (`48833400295`: includes live Compose `test_b1`/`test_b3`/`test_b5`, `alembic upgrade head`, PostGIS `EXPLAIN ANALYZE`, `docker compose exec -T db` `backup_restore_drill.py` + `backup_postgres.sh`/`restore_postgres.sh` + `/readyz` `200 READY`), `ruff` clean, `mypy` `0` issues in `62` files, `pip-audit --require-hashes` clean | CI `Cloud Backend Pytest` & local `docker compose` drill (`task-14065`) | **L1 / L2 (Live Postgres+PostGIS+Redis)** — `1df3071`, `014d249` |
| Cloud Backend Load & Soak Baseline | **0 ERRORS (`200` seq SOS p95 `75.33ms`, `160` @8-conc SOS p95 `3397.70ms` SQLite WAL, `20.365s` soak `288` HTTP + `288` WS RSS `+10.41 MiB`)** | `python cloud/backend/benchmark_load_capacity.py --num-sos 200 --num-acks 100 --num-incidents 50 --concurrent-sos 160 --concurrency 8 --soak-seconds 20 --ws-subscribers 25 --ws-samples 50 --output cloud/backend/benchmark_results.json` | **L1 / L2 (SQLite WAL)** — `docs/CAPACITY_AND_SLOS.md` & `docs/evidence/backend_load_soak_2026-12-10.json` |
| Web Console (`TypeScript` + `ESLint` + `Prettier` + `Vitest` + `Vite` + `npm audit` + `Playwright`) | **12 files, 52 / 52 PASSED**, `prettier --check` clean, `tsc --noEmit` (`0` errors, `@types/node` declared), `eslint . --max-warnings 0` (`0` warnings), production `vite build`, `npm audit --audit-level=high` (`0` vulnerabilities), **Playwright Chromium E2E against live Compose green in CI (`48833400295`)** | CI `Cloud Frontend Tests & Build` & `Web Console Playwright E2E` (`014d249`) | **L1 / L2 (Live Compose + Chromium)** — `014d249` |

---

## 2. Unverified Hardware / Ops Gates (Require Live Infra or Owner L4 Execution)
- **Live Docker Compose / PostgreSQL+PostGIS / Redis Integration (`test_b1`, `test_b3`, `test_b5` PG roundtrip, `3.3`, `3.11`):** Host Docker daemon & local DB services are offline; execute CI jobs or `docker compose -f docker-compose.prod.yml config -q` + `scripts/backup_postgres.sh` / `restore_postgres.sh` drill on a live Postgres+Redis host.
- **Physical Android Nearby Connections Two-Phone Offline SOS & TalkBack (`3.23`, `3.29`):** `adb` not present and `0` physical devices connected; execute `docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md` and `docs/evidence/offline_maps_2026-11-28/PHYSICAL_DEVICE_CHECKLIST.md` on two physical phones.
- **Multi-Hop (3+ phones), Physical LoRa RF (`3.28`), Live On-Device AI `.task` NPU (`3.21`):** Multi-hop verified only in JVM simulation (`LargeScaleMeshSimTest`); LoRa hardware and `.task` NPU model not attached on host.
- **Production Release Keystore & HTTPS Domain (`5.2`):** Requires `MESHLINK_KEYSTORE_*` (`assembleRelease` now fails closed without keystore unless `-PallowUnsignedRelease`) and Caddy TLS setup per `docs/RELEASE_CHECKLIST.md`.

---

## 3. Task 1.5a Findings (F1–F8)

| ID | Summary | Status | Commit / Target | Rationale |
|---|---|---|---|---|
| **F1** | Terminal `DELIVERED`/`ACKNOWLEDGED` overwrites & `FAILED` outbox drop | `FIXED` | `0495075` | Guarded DAO `updateStatusIfNotTerminal`; recover & promote unsynced `FAILED` SOS rows |
| **F2** | Premature handshake flush causing `UNAUTHENTICATED_PEER` SOS drops | `FIXED` | `fe7869a` | Wait for reciprocal `ENC1:` confirmation + bounded (`32`) `HANDSHAKING`-only buffer (20x verified) |
| **F3** | Relayed SOS dropped when 0 downstream peers connected | `FIXED` | `599a1be` | Persist relayed SOS to `pending_messages` cleanly for store-and-forward carry to later peers |
| **F4** | Transient transfer failure `disconnect()` clearing `autoReconnectPeerNames` | `DEFERRED` | Phase 1 follow-up / Phase 8 | Keep existing reconnect teardown untouched during 1.5a |
| **F5** | Outbox capacity pruning evicting unsynced/active SOS & P10 queue crowding | `FIXED` | `0d46fcb` | Protect `cloudSynced=0`, active `PENDING`/`SENT`, and P10+ SOS queue entries with overflow warning |
| **F6a** | Premature `pending_messages` removal before `sendPayload` `onSuccess` | `FIXED` | `33990e9` | Remove targeted pending entries only in `onSuccess` via `confirmPendingDispatched` |
| **F6b** | Peer receipt ACK dropped when `SosViewModel` inactive | `FIXED` | **Task 1.5b** | `MeshRouter.decryptAndPersist` calls `sosRepository?.recordHopAck` in Room |
| **F7** | 3s GPS window, boot recovery (`EXTRA_BOOT_RECOVERY`), BT OFF->ON beacon restart | `FIXED` | `71dd7af` (Phase 4) | Late GPS follow-up enrichment, `MainActivity` boot recovery resume+sync, and `SosBeaconAdvertiser` suspended-payload BT resume |
| **F8a** | `GatewaySyncWorker` attributing gateway ID to `packetsToSync.first().senderId` | `FIXED` | `027534a` | Use `keyProvider.deviceId` for `gatewayDeviceId` and `X-Device-Id` on relayed uploads |
| **F8b/c** | Backend `RELAYED` (`409`), LoRa `uuid`/`ROUTED_CHAT`, responder-ACK downlink, v18 | `FIXED` | **Task 1.5b** | Backend `"RELAYED"` -> `"REPORTED"` fix, `sos_acks` Responder-ACK downlink, Room v18, and LoRa SOS/UUID fix |
