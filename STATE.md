# STATE.md — Nexus Support System State

**Phase:** PHASE 3 COMPLETE (Next: Phase 4 — awaiting `"go"`)  
**Branch:** `m3-15-to-m3-24-production`  
**Baseline Commit (pre-Phase 0 docs):** `c367b65` (`Phase 0 baseline`: `1ccb65c`)  
**Roadmap:** `.gsd/ROADMAP.md` | **Spec:** `.gsd/SPEC.md` | **Gap Report:** `docs/evidence/v1_0_beta_gap_report.md`  
**Classification:** `HOLD FOR PHASE 4–9 LAUNCH GATES (Phase 3 complete — 569 Android XML keys + 194 Web i18next keys across en/hi/kn/ta/te/bn/mr, synthetic pseudo-locale + verifyComposeStringsLint + lintDebug gates, WCAG AA DARK/LIGHT/SUNLIGHT contrast, TalkBack/RTL/200% font-scale Compose tests, DRAFT native-review ledger in docs/TRANSLATION_STATUS.md)`

---

## 1. Verified Test Baselines (Updated 2026-12-10 — Phase 3 Exit)

| Suite / Gate | Exact Executed Result | Command | Evidence & Level |
|---|---|---|---|
| Android Debug + Domain JVM Unit, Lint & Staging R8 APK | **554 PASSED, 0 FAILED, 0 SKIPPED** (`:app`: 288, `:core:mesh`: 171, `:core:data`: 38, `:core:crypto`: 31, `:core:domain`: 26) + `verifyComposeStringsLint` + `lintDebug` + non-debuggable R8 `assembleStaging` | `.\gradlew.bat verifyComposeStringsLint testDebugUnitTest testStagingUnitTest :core:domain:test lintDebug assembleStaging --no-daemon --console=plain` | **L1 / L0** — XML test reports after Commit 3.3 (`248af2f`) |
| Android Staging & Release JVM Unit Tests | **288 / 288 PASSED** in `:app:testStagingUnitTest` (`38/38` in `:core:data:testStagingUnitTest`) & **528 / 528 PASSED** across `Release` Android suites (`:app`: 288, `:core:mesh`: 171, `:core:data`: 38, `:core:crypto`: 31; `0 failed, 0 skipped`) | `.\gradlew.bat testReleaseUnitTest -PallowUnsignedRelease --no-daemon --console=plain` | **L1** — XML test reports under `*/build/test-results/` |
| Cloud Backend (`pytest`) | **227 PASSED, 3 SKIPPED, 3 warnings** in `269.52s` *(Phase 2 baseline; unchanged in Phase 3)* (Redis `test_b1:74`, PostGIS `test_b3:35`, Postgres `test_b5:99` skipped on Windows host without local Redis/Postgres; CI `backend-tests` service containers enforce `skipped == 0`) | `python -m pytest cloud/backend -q --tb=short -rs` | **L1 / L2 (SQLite)** — `test_b1_redis_multiworker.py` (22 passed) + full backend suite |
| Web Console (`Vitest` + `Vite` + `npm audit`) | **11 files, 47 / 47 PASSED** (`3.78s`) + production `vite build` (`772ms`; `index.js` chunk `672.57 kB > 500 kB` warning; fail-closed without env confirmed) + `npm audit --audit-level=high` (`0 vulnerabilities`) | `npm --prefix cloud/frontend test -- --run`, `npm --prefix cloud/frontend run build`, `npm --prefix cloud/frontend audit --audit-level=high` | **L1 / L0** — Phase 3 Exit (`248af2f`) |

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
