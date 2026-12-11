# STATE.md — Nexus Support System State

**Phase:** PHASE 7 COMPLETE (Next: Phase 8 — awaiting `"go"`)  
**Branch:** `m3-15-to-m3-24-production`  
**Baseline Commit (pre-Phase 0 docs):** `c367b65` (`Phase 0 baseline`: `1ccb65c`)  
**Roadmap:** `.gsd/ROADMAP.md` | **Spec:** `.gsd/SPEC.md` | **Gap Report:** `docs/evidence/v1_0_beta_gap_report.md`  
**Classification:** `HOLD FOR PHASE 8–9 LAUNCH GATES (Phase 7 complete — OASIS CAP 1.2 offline XSD export/import with defusedxml XXE guard, isolated off-by-default CoT 2.0 bridge container under Compose interop profile, nginx.conf CSP parity fix, and CoT lockfile/SBOM/Compose CI integration)`

---

## 1. Verified Test Baselines (Updated 2026-12-11 — Phase 7 Exit)

| Suite / Gate | Exact Executed Result | Command | Evidence & Level |
|---|---|---|---|
| Android Debug + Domain JVM Unit, Lint, Benchmark & Staging R8 APK | **568 PASSED, 0 FAILED, 0 SKIPPED** *(Phase 4 baseline; untouched in Phase 5)* (`:app`: 300, `:core:mesh`: 173, `:core:data`: 38, `:core:crypto`: 31, `:core:domain`: 26) + `verifyComposeStringsLint` (`604` keys x 7 locales) + `:benchmark:compileBenchmarkKotlin` + `lintDebug` + non-debuggable R8 `assembleStaging` (`assets/dexopt/baseline.prof` packaged) | `.\gradlew.bat verifyComposeStringsLint testDebugUnitTest testStagingUnitTest :core:domain:test :benchmark:compileBenchmarkKotlin lintDebug assembleStaging --no-daemon --console=plain` | **L1 / L0** — Phase 4 Exit (`7aa05df`) |
| Android Staging & Release JVM Unit Tests | **300 / 300 PASSED** in `:app:testStagingUnitTest` (`38/38` in `:core:data:testStagingUnitTest`) & **542 / 542 PASSED** across `Release` Android suites *(Phase 4 baseline; untouched in Phase 5)* | `.\gradlew.bat testReleaseUnitTest -PallowUnsignedRelease --no-daemon --console=plain` | **L1** — Phase 4 Exit (`15388bb`) |
| Perf Budgets & ART Baseline Profile Script Gate | **3 / 3 PASSED** (`scripts/test_check_perf_budgets.py`) & `PERF BUDGET CHECK PASSED` inspecting `app-staging.apk` (`assets/dexopt/baseline.prof`) *(Phase 4 baseline; untouched in Phase 5)* | `python -m unittest scripts/test_check_perf_budgets.py -v` & `python scripts/check_perf_budgets.py --verify-config --apk app/build/outputs/apk/staging/app-staging.apk` | **L1 / L0** — Phase 4 Exit (`7aa05df`) |
| Cloud Backend (`pytest` + `pip-audit`) | **266 PASSED, 3 SKIPPED, 3 warnings** in `292.45s` (`4m 52s`) (includes CAP 1.2 + CoT bridge contract tests; Redis `test_b1:74`, PostGIS `test_b3:35`, Postgres `test_b5:99` skipped on Windows host without local Redis/Postgres; CI `backend-tests` enforces `skipped == 0`) + `pip-audit --require-hashes` (`0` vulnerabilities across `backend/requirements.lock`, `requirements-dev.lock`, `cot-bridge/requirements.lock`) | `python -m pytest cloud/backend -q --tb=short` | **L1 / L2 (SQLite)** — Phase 7 (`b49edfd`, `7b2de9e`, `8b070b9`) |
| Cloud Backend Load & Soak Baseline | **0 ERRORS (`200` seq SOS p95 `75.33ms`, `160` @8-conc SOS p95 `3397.70ms` SQLite WAL, `20.365s` soak `288` HTTP + `288` WS RSS `+10.41 MiB`)** | `python cloud/backend/benchmark_load_capacity.py --num-sos 200 --num-acks 100 --num-incidents 50 --concurrent-sos 160 --concurrency 8 --soak-seconds 20 --ws-subscribers 25 --ws-samples 50 --output cloud/backend/benchmark_results.json` | **L1 / L2 (SQLite WAL)** — `docs/CAPACITY_AND_SLOS.md` & `docs/evidence/backend_load_soak_2026-12-10.json` |
| Web Console (`TypeScript` + `ESLint` + `Prettier` + `Vitest` + `Vite` + `npm audit` + `Playwright`) | **12 files, 52 / 52 PASSED** (`3.84s`), `tsc --noEmit` (`0` errors), `eslint . --max-warnings 0` (`0` warnings), `prettier --check` clean, production `vite build` (`489ms`, max chunk `242.49 kB` < `500 kB`), `npm audit --audit-level=high` (`0` vulnerabilities), **Playwright Chromium E2E `1/1 PASSED`** (`7.95s`, `5` screenshots captured) | `npm --prefix cloud/frontend run format:check; npm --prefix cloud/frontend run typecheck; npm --prefix cloud/frontend run lint; npm --prefix cloud/frontend test -- --run; npm --prefix cloud/frontend run build; npm --prefix cloud/frontend audit --audit-level=high; python -m pytest cloud/frontend/tests/e2e/test_console_playwright.py -v` | **L1 / L2 (Chromium)** — Phase 6 (`b7d51bf`..`0d8b91c`) |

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
