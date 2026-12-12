# STATE.md — Nexus Support System State

**Phase:** PHASE 9 COMPLETE (Next: Phase 10 — awaiting `"go"`; owner L4 hardware checklists & release secrets remain pending)  
**Branch:** `m3-15-to-m3-24-production`  
**Baseline Commit (pre-Phase 0 docs):** `c367b65` (`Phase 0 baseline`: `1ccb65c`)  
**Roadmap:** `.gsd/ROADMAP.md` | **Spec:** `.gsd/SPEC.md` | **Gap Report:** `docs/evidence/v1_0_beta_gap_report.md`  
**Classification:** `HOLD FOR PHASE 10 & OWNER L4 HARDWARE/SECRET GATES (Phase 9 complete — fail-closed SPKI pin & AAB release pipeline, staged rollout & rollback docs, /api/v1/app/version + offline-safe Settings update checker across 7 locales, visible 112 disclaimer in SosScreen/Settings & Play readiness audit, and 2-device/multi-hop/LoRa hardware validation kit marked NOT RUN)`

---

## 1. Verified Test Baselines (Updated 2026-12-12 — Phase 9 Exit)

| Suite / Gate | Exact Executed Result | Command | Evidence & Level |
|---|---|---|---|
| Android + Domain JVM Unit, Lint, Kover & Staging/Release APK + AAB | **595 PASSED, 0 FAILED, 0 SKIPPED** across `103` Debug+JVM suites (`:app`: `311/53`, `:core:mesh`: `189/32`, `:core:data`: `38/7`, `:core:crypto`: `31/7`, `:core:domain`: `26/4`), **569 PASSED** across `99` Release Android suites, `verifyComposeStringsLint` (`614` keys x 7 locales), `ktlintCheck`, `detekt`, `koverVerifyDebug`, `:core:domain:koverVerifyJvm`, `lintDebug`, `assembleStaging`, `assembleRelease` & `bundleRelease` (`-PallowUnsignedRelease`) | `.\gradlew.bat verifyComposeStringsLint ktlintCheck detekt testDebugUnitTest testStagingUnitTest :core:domain:test koverVerifyDebug :core:domain:koverVerifyJvm lintDebug assembleStaging testReleaseUnitTest assembleRelease -PallowUnsignedRelease` & `.\gradlew.bat :app:bundleRelease -PallowUnsignedRelease` | **L1 / L0 (Unsigned AAB/APK)** — Phase 9 (`00c0c1d`) |
| Perf Budgets & Hardware Validation Script Gates | **6 / 6 PASSED** (`scripts/test_hw_validation_scripts.py` + `scripts/test_check_perf_budgets.py`) & `PERF BUDGET CHECK PASSED` on `app-staging.apk` (`assets/dexopt/baseline.prof`) | `python -m unittest scripts/test_hw_validation_scripts.py scripts/test_check_perf_budgets.py -v` & `python scripts/check_perf_budgets.py --verify-config --apk app/build/outputs/apk/staging/app-staging.apk` | **L1 / L0** — Phase 9 (`c084f08`) |
| Cloud Backend (`pytest` + `ruff` + `mypy`) | **273 PASSED, 3 SKIPPED, 3 warnings** in `309.70s` (`test_b1`, `test_b3`, `test_b5` Postgres/Redis skipped locally while Docker Desktop was offline; all 270 prior tests passed with `0` skipped in CI `48833400295`, plus new `test_release_engineering_contracts.py` & `test_app_version.py` added in Phase 9), `ruff` clean, `mypy` `0` issues in `63` files | `python -m pytest cloud/backend -q --tb=short; ruff check ...; mypy cloud/backend/main.py cloud/backend/app cloud/cot-bridge` | **L1 / L2 (SQLite; Live PG/Redis on CI)** — Phase 9 (`00c0c1d`) |
| Cloud Backend Load & Soak Baseline | **0 ERRORS (`200` seq SOS p95 `75.33ms`, `160` @8-conc SOS p95 `3397.70ms` SQLite WAL, `20.365s` soak `288` HTTP + `288` WS RSS `+10.41 MiB`)** | `python cloud/backend/benchmark_load_capacity.py --num-sos 200 --num-acks 100 --num-incidents 50 --concurrent-sos 160 --concurrency 8 --soak-seconds 20 --ws-subscribers 25 --ws-samples 50 --output cloud/backend/benchmark_results.json` | **L1 / L2 (SQLite WAL)** — `docs/CAPACITY_AND_SLOS.md` & `docs/evidence/backend_load_soak_2026-12-10.json` |
| Web Console (`TypeScript` + `ESLint` + `Prettier` + `Vitest` + `Vite` + `npm audit` + `Playwright`) | **12 files, 52 / 52 PASSED**, `prettier --check` clean, `tsc --noEmit` (`0` errors, `@types/node` declared), `eslint . --max-warnings 0` (`0` warnings), production `vite build`, `npm audit --audit-level=high` (`0` vulnerabilities), **Playwright Chromium E2E against live Compose green in CI (`48833400295`)** | CI `Cloud Frontend Tests & Build` & `Web Console Playwright E2E` (`014d249`) | **L1 / L2 (Live Compose + Chromium)** — Phase 8 Exit (`014d249`) |

---

## 2. Unverified Hardware / Ops Gates (Require Live Infra or Owner L4 Execution)
- **Live Docker Compose Postgres+PostGIS+Redis Re-Check for Phase 9:** Docker Desktop stopped after host restart, so Phase 9's final local pytest skipped `test_b1`/`test_b3`/`test_b5` (already proven `27/27` in Compose & CI `48833400295`); pushing triggers CI zero-skip verification automatically.
- **Physical Android Two-Phone (`TWO_DEVICE_TEST_CHECKLIST.md`: `NOT TESTED`), Multi-Hop (`MULTI_HOP_CHECKLIST.md`: `NOT RUN`), LoRa RF (`LORA_HARDWARE_CHECKLIST.md`: `NOT RUN`) & TalkBack/Live NPU:** Run `scripts/hw_validation/capture_mesh_logs.sh` or `.ps1` with physical devices attached.
- **Production Release Keystore, Real SPKI Pins & Play Upload Secrets (`5.2`):** Requires `ANDROID_KEYSTORE_*`, real non-placeholder `MESHLINK_PROD_URL` / `MESHLINK_TLS_HOST` / `MESHLINK_TLS_PIN_PRIMARY` / `MESHLINK_TLS_PIN_BACKUP` (`scripts/compute_spki_pin.sh`), and optional `PLAY_SERVICE_ACCOUNT_JSON`.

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
