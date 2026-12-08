# STATE.md — Nexus Support System State

**Phase:** PHASE 1 — Task 1.3 Complete (Next: Task 1.4)  
**Branch:** `m3-15-to-m3-24-production`  
**Baseline Commit (pre-Phase 0 docs):** `c367b65` (`Phase 0 baseline`: `1ccb65c`)  
**Roadmap:** `.gsd/ROADMAP.md` | **Spec:** `.gsd/SPEC.md` | **Gap Report:** `docs/evidence/v1_0_beta_gap_report.md`  
**Classification:** `HOLD FOR PHASE 1–9 LAUNCH GATES (Tasks 1.5a, 1.5b, 1.1, and 1.3 complete: runtime/dev split lockfiles with SHA-256 --require-hashes, pytest removed from prod Dockerfile, CycloneDX SBOMs + pip/npm audit in CI, and SLSA release provenance attestations verified; next task: 1.4 Parser fuzz & property tests)`

---

## 1. Verified Pre-Phase 1 / Phase 0 Test Baselines (2026-12-08)

| Suite / Gate | Exact Executed Result | Command | Evidence & Level |
|---|---|---|---|
| Android Debug + Domain JVM Unit, Lint & Staging R8 APK | **495 PASSED, 0 FAILED, 0 SKIPPED** (`:app`: 264, `:core:mesh`: 144, `:core:data`: 31, `:core:crypto`: 30, `:core:domain`: 26) + `lintDebug` + non-debuggable R8 `assembleStaging`; `:app:testDebugUnitTest` **5/5 consecutive runs PASSED** at default workers | `.\gradlew.bat :app:cleanTestDebugUnitTest :app:testDebugUnitTest --no-daemon --console=plain` (5x) & `lintDebug assembleStaging` | **L1 / L0** — `docs/evidence/v1_0_beta_baseline_2026-12-08.md` |
| Android Staging & Release JVM Unit Tests | **264 / 264 PASSED** in `:app:testStagingUnitTest` (`0 failed, 0 skipped`) & **264 / 264 PASSED** in `:app:testReleaseUnitTest` (`0 failed, 0 skipped`) | `.\gradlew.bat :app:cleanTestStagingUnitTest :app:testStagingUnitTest :app:cleanTestReleaseUnitTest :app:testReleaseUnitTest -PallowUnsignedRelease --no-daemon --console=plain` | **L1** — XML test reports under `app/build/test-results/` |
| Cloud Backend (`pytest`) | **227 PASSED, 3 SKIPPED, 3 warnings** in `269.52s` (Redis `test_b1:74`, PostGIS `test_b3:35`, Postgres `test_b5:99` skipped on Windows host without local Redis/Postgres; CI `backend-tests` service containers enforce `skipped == 0`) | `python -m pytest cloud/backend -q --tb=short -rs` | **L1 / L2 (SQLite)** — `test_b1_redis_multiworker.py` (22 passed) + full backend suite |
| Web Console (`Vitest` + `Vite`) | **10 files, 45 / 45 PASSED** (`5.38s`) + production `vite build` (`1.24s`; `index.js` chunk `509.18 kB > 500 kB` warning; fail-closed without env confirmed) | `npm --prefix cloud/frontend test -- --run` & `npm --prefix cloud/frontend run build` | **L1 / L0** — `docs/evidence/v1_0_beta_baseline_2026-12-08.md` |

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
| **F7** | 3s GPS window, boot recovery (`EXTRA_BOOT_RECOVERY`), BT OFF->ON beacon restart | `DEFERRED` | Phase 4 | Deferred to Phase 4 field lifecycle & reboot hardening |
| **F8a** | `GatewaySyncWorker` attributing gateway ID to `packetsToSync.first().senderId` | `FIXED` | `027534a` | Use `keyProvider.deviceId` for `gatewayDeviceId` and `X-Device-Id` on relayed uploads |
| **F8b/c** | Backend `RELAYED` (`409`), LoRa `uuid`/`ROUTED_CHAT`, responder-ACK downlink, v18 | `FIXED` | **Task 1.5b** | Backend `"RELAYED"` -> `"REPORTED"` fix, `sos_acks` Responder-ACK downlink, Room v18, and LoRa SOS/UUID fix |
