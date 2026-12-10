# ROADMAP.md — Nexus Support v1.0 Beta Execution Plan

**Protocol:** `SPEC → PLAN → EXECUTE → VERIFY → COMMIT`  
**Status:** Phase 2 COMPLETE — **Awaiting user `"go"` to execute Phase 3.**  
**Spec Reference:** `.gsd/SPEC.md` | **Evidence Baseline:** `docs/evidence/v1_0_beta_baseline_2026-12-08.md` | **Gap Report:** `docs/evidence/v1_0_beta_gap_report.md`

---

## Phase Overview

| Phase | Title | Status | Gate / Approval |
|---|---|---|---|
| **0** | Baseline & Audit (no feature code) | `DONE` (`c367b65`) | Completed on clean head |
| **1** | Security & Reliability Blockers | `DONE` | All 6 Phase 1 tasks (`1.5a -> 1.5b -> 1.1 -> 1.3 -> 1.4 -> 1.2`) committed & verified |
| **2** | Compact Wire Protocol (Protobuf/CBOR <= 180 B) | `DONE` | Protobuf-lite `0x4E 0x01`, `wireCaps` negotiation, `0x4E 0xF1` fragmentation, ADR-0008 committed & verified |
| **3** | Localization (7+ locales, RTL, web i18n) & A11y | `NEXT` | **Awaiting user `"go"`** |
| **4** | Field UX, Quick Access & Benchmarks | `PENDING` | After Phase 3 sign-off |
| **5** | Backend Ops, OTel, Live CI Postgres/Redis & Soak | `PENDING` | After Phase 4 sign-off |
| **6** | Web Console TS Migration, PWA, ESLint & Compose E2E | `PENDING` | After Phase 5 sign-off |
| **7** | Interop (CAP 1.2 & CoT Bridge Container) | `PENDING` | After Phase 6 sign-off |
| **8** | Code Health & Modular Splits | `PENDING` | After Phase 7 sign-off |
| **9** | Release Engineering, Play Compliance & HW Kit | `PENDING` | After Phase 8 sign-off |
| **10** | Brand Alignment & Academic Archive Hygiene | `PENDING` | User confirms product name |

---

## Detailed Phase Plans

### PHASE 1 — Security & Reliability Blockers (Approved Order: `1.5a` -> `1.5b` -> `1.1` -> `1.3` -> `1.4` -> `1.2`)
1. **1.5a SOS Delivery Durability Proof (Process Death, Reboot, Radio Flap) — `DONE` (`0495075`..`599a1be`):**
   - *Files:* `app/src/test/java/com/meshlink/app/sync/SosDeliveryDurabilityTest.kt`, `core/data/src/test/java/com/meshlink/app/data/repository/SosOutboxDurabilityTest.kt`, `core/mesh/src/test/java/com/meshlink/app/mesh/repository/SosRadioFlapDurabilityTest.kt`, `GatewaySyncWorkerTest.kt`, `MeshRouterTest.kt`.
   - *Outcome:* Guarded terminal SOS statuses, stabilized reciprocal handshake + bounded `HANDSHAKING` replay buffer, protected unsynced/active SOS rows & P10 queue from eviction, deferred targeted pending removal until `sendPayload` `onSuccess`, fixed `GatewaySyncWorker` device attribution, and added zero-peer relay store-and-forward persistence.

#### 1.5a Findings (F1–F8)

| ID | Summary | Status | Target / Commit | Rationale |
|---|---|---|---|---|
| **F1** | `SosViewModel` overwrote `DELIVERED`/`ACKNOWLEDGED` -> `SENT`/`FAILED`; `getActiveLocal` & `GatewaySyncWorker` omitted `FAILED` | `FIXED` | `0495075` | Added DAO `updateStatusIfNotTerminal` guard, included `FAILED` (`cloudSynced=0`) in recovery & cloud promotion |
| **F2** | Premature handshake flush triggered `UNAUTHENTICATED_PEER` drop on SOS and asymmetric `ENC1:` race | `FIXED` | `fe7869a` | Deferred flush until reciprocal `ENC1:` decrypt confirmation (`onPeerSessionConfirmed`) + bounded (`32`) `HANDSHAKING`-only replay buffer (20x stress-verified) |
| **F3** | Relayed SOS not persisted to `pending_messages` when 0 downstream peers were connected | `FIXED` | `599a1be` | `MeshRouter.buildForwardTargets` now calls `enqueuePending` for valid relayed SOS with 0 downstream peers + 3-node mule carry test |
| **F4** | Transient transfer failure calls `disconnect()` and clears in-memory `autoReconnectPeerNames` | `DEFERRED` | Phase 1 follow-up / Phase 8 | Avoid changing reconnect semantics outside 1.5a durability scope; retry recovery verified across explicit reconnect |
| **F5** | `deleteOldest` evicted `cloudSynced=0` / active `PENDING`/`SENT` rows; P10 SOS could evict P10 SOS at queue cap | `FIXED` | `0d46fcb` | Protected `cloudSynced=0` and active `PENDING`/`SENT` rows in `SosPacketDao.deleteOldest` and P10+ SOS entries in `MeshRouter.enqueuePending` with overflow warnings |
| **F6a** | `flushPendingQueue` deleted `pending_messages` before `dispatchToNearby` (`sendPayload`) succeeded | `FIXED` | `33990e9` | Deferred targeted pending removal to `confirmPendingDispatched` on `sendPayload` `onSuccess` with in-flight dedup |
| **F6b** | Peer receipt `ACK` does not update `sos_packets` when `SosViewModel` is inactive | `FIXED` | **Task 1.5b** | `MeshRouter.decryptAndPersist` now calls `sosRepository?.recordHopAck` directly in Room |
| **F7** | 3s GPS window, boot recovery (`EXTRA_BOOT_RECOVERY`), BLE beacon restart on BT OFF->ON | `DEFERRED` | Phase 4 / Reboot hardening | Scoped to field UX & hardware lifecycle hardening outside 1.5a |
| **F8a** | `GatewaySyncWorker` used `packetsToSync.first().senderId` instead of `keyProvider.deviceId` | `FIXED` | `027534a` | Attributed `gatewayDeviceId` and `X-Device-Id` to `keyProvider.deviceId` (`!= senderId` verified on relayed SOS) |
| **F8b/c** | Backend `RELAYED` status transition (`409`), LoRa `uuid`/`ROUTED_CHAT`, responder-ACK downlink, schema v18 | `FIXED` | **Task 1.5b** | Backend `RELAYED` -> `REPORTED` normalization, `sos_acks` Responder-ACK downlink, Room v18, and LoRa `SOS`/UUID decode |
2. **1.5b ACK Stage UI Distinction & Additive Room v18 Migration — `DONE`:**
   - *Files:* [SosPacketData.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/domain/src/main/java/com/meshlink/app/domain/model/SosPacketData.kt), [AppDatabase.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/data/src/main/java/com/meshlink/app/data/local/AppDatabase.kt), [18.json](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/data/schemas/com.meshlink.app.data.local.AppDatabase/18.json), [SosPacketDao.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/data/src/main/java/com/meshlink/app/data/local/dao/SosPacketDao.kt), [MeshRouter.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/main/java/com/meshlink/app/mesh/routing/MeshRouter.kt), [MeshtasticTransport.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/main/java/com/meshlink/app/mesh/transport/MeshtasticTransport.kt), [gateway_sync.py](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/app/api/gateway_sync.py), [GatewaySyncWorker.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/main/java/com/meshlink/app/sync/GatewaySyncWorker.kt), [SosViewModel.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/main/java/com/meshlink/app/ui/sos/SosViewModel.kt), [SosScreen.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/main/java/com/meshlink/app/ui/sos/SosScreen.kt).
   - *Outcome:* Added additive Room v17→v18 migration (`hopAckAt`, `gatewayAckAt`, `responderAckAt`) with schema export `18.json` and `MigrationTest.migrate17To18`, distinguished Queued → Hop-ACK → Gateway-ACK → Responder-ACK in ViewModel and Compose stepper UI, persisted background Hop-ACKs in `MeshRouter` (`F6b`), normalized backend `"RELAYED"` SOS ingestion (`409` fix) + `sos_acks` Responder-ACK downlink (`F8b`), and preserved SOS UUID + `PacketType.SOS` across LoRa frames (`F8c`).
3. **1.1 Environment Allowlist, Fail-Closed Staging/Prod & Redis WS Tickets — `DONE`:**
   - *Files:* [config.py](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/app/core/config.py), [redis_state.py](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/app/core/redis_state.py), [security.py](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/app/core/security.py), [health.py](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/app/api/health.py), [ws_stream.py](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/app/api/ws_stream.py), [observability.py](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/app/core/observability.py), [main.py](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/main.py), [ci.yml](file:///c:/Users/deeks/NEXUS%20SUPPORT/.github/workflows/ci.yml), [test_b1_redis_multiworker.py](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/test_b1_redis_multiworker.py).
   - *Outcome:* Enforced `ENVIRONMENT` allowlist `{development, test, staging, production}` (unknown values refuse startup), applied full production-strict validation + fail-closed Redis/Postgres/CORS/docs checks to `staging`, removed in-memory `_ws_tickets` fallback outside `development`/`test` (fixed latent missing `json` import in `redis_state.py`), added offline multi-worker TTL/single-use & strict-mode tests, and added `TEST_REDIS_URL` + zero-skip enforcement on `test_b1`/`test_b3`/`test_b5` in CI `backend-tests`.
4. **1.3 Backend Lockfile Split, `--require-hashes`, CycloneDX SBOM & Signed Release Provenance — `DONE`:**
   - *Files:* [requirements.txt](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/requirements.txt), [requirements-dev.txt](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/requirements-dev.txt), [requirements.lock](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/requirements.lock), [requirements-dev.lock](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/requirements-dev.lock), [Dockerfile](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/Dockerfile), [ci.yml](file:///c:/Users/deeks/NEXUS%20SUPPORT/.github/workflows/ci.yml), [release.yml](file:///c:/Users/deeks/NEXUS%20SUPPORT/.github/workflows/release.yml), [test_dependency_supply_chain.py](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/test_dependency_supply_chain.py).
   - *Outcome:* Removed `pytest`/`pytest-asyncio` and test-only dependencies from runtime `requirements.txt` and `requirements.lock`, added split `requirements-dev.txt` + `requirements-dev.lock`, pinned SHA-256 hashes (`--require-hashes`) across all runtime (28) and dev (7) packages in `Dockerfile` and CI, replaced flat package lists with verified CycloneDX JSON SBOM generation (`pip-audit -f cyclonedx-json` + `npm sbom --sbom-format=cyclonedx`), and added Sigstore SLSA build provenance (`actions/attest-build-provenance@v2`) + image `provenance: mode=max` / `sbom: true` in `release.yml`.
5. **1.4 Parser Fuzz & Property Tests (Fixed PR Seed + Nightly Job) — `DONE`:**
   - *Files:* [MeshPacketSerializer.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/main/java/com/meshlink/app/mesh/util/MeshPacketSerializer.kt), [SosBeaconCodec.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/main/java/com/meshlink/app/mesh/transport/SosBeaconCodec.kt), [gateway_sync.py](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/app/api/gateway_sync.py), [main.py](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/main.py), [MeshPacketFuzzTest.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/test/java/com/meshlink/app/mesh/util/MeshPacketFuzzTest.kt), [SosBeaconCodecFuzzTest.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/test/java/com/meshlink/app/mesh/transport/SosBeaconCodecFuzzTest.kt), [test_fuzz_sync_payloads.py](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/backend/test_fuzz_sync_payloads.py), [ci.yml](file:///c:/Users/deeks/NEXUS%20SUPPORT/.github/workflows/ci.yml), [nightly-fuzz.yml](file:///c:/Users/deeks/NEXUS%20SUPPORT/.github/workflows/nightly-fuzz.yml).
   - *Outcome:* Guarded `MeshPacketSerializer` against deep JSON nesting bombs (`MAX_JSON_NESTING_DEPTH=64`) and `JSONObject.NULL` leakage, clamped `SosBeaconCodec` decoded severity to `1..5`, enforced `allow_inf_nan=False` + `LocationEventIn` crypto field length bounds, fixed a FastAPI `RequestValidationError` HTTP `500` crash on JSON `NaN`/`Infinity` inputs (`_sanitize_validation_detail`), added HTTP `413` body size cap (`MAX_REQUEST_BODY_BYTES=4MiB`), added property/malformed/bit-flip/oversized fuzz suites on Android (`core:mesh`) and backend (`pytest`), and configured deterministic fixed seeds in PR CI (`500`/`300`) plus a nightly `10k`/`3k` scheduled workflow.
6. **1.2 Visible Peer Verification (QR / SAS) & `"UNVERIFIED PEER"` SOS Warning — `DONE`:**
   - *Files:* [HandshakeManager.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/crypto/src/main/java/com/meshlink/app/crypto/session/HandshakeManager.kt), [VerifyPeerDialog.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/main/java/com/meshlink/app/ui/components/VerifyPeerDialog.kt), [ChatViewModel.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/main/java/com/meshlink/app/ui/chat/ChatViewModel.kt), [ChatScreen.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/main/java/com/meshlink/app/ui/chat/ChatScreen.kt), [ChatMessageComponents.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/main/java/com/meshlink/app/ui/chat/ChatMessageComponents.kt), [SosViewModel.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/main/java/com/meshlink/app/ui/sos/SosViewModel.kt), [SosScreen.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/main/java/com/meshlink/app/ui/sos/SosScreen.kt), [DiscoveryViewModel.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/main/java/com/meshlink/app/ui/discovery/DiscoveryViewModel.kt), [DiscoveryScreen.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/main/java/com/meshlink/app/ui/discovery/DiscoveryScreen.kt), [HandshakeManagerTest.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/crypto/src/test/java/com/meshlink/app/crypto/session/HandshakeManagerTest.kt), [PeerVerificationUiTest.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/test/java/com/meshlink/app/ui/verification/PeerVerificationUiTest.kt).
   - *Outcome:* Added SHA-256 key fingerprint + QR/SAS verification matcher helpers in `HandshakeManager`, built shared `VerifyPeerDialog` with a pure-Kotlin ISO-18004 Version 4-L QR matrix canvas + SAS/fingerprint verification mismatch guard, removed the ambiguous `"Encrypted"` badge for unverified peers in `ChatScreen` and `DiscoveryScreen`, added unmissable `"UNVERIFIED PEER"` warning banners/chips + `>= 48.dp` `"Verify Peer (QR / SAS)"` actions across `ChatScreen`, `SosScreen`, and `DiscoveryScreen` while continuing to receive, display, and relay unverified peers' SOS alerts cleanly.
- *Risks:* Changing `SosViewModel` / `SosScreen` ACK enums must preserve existing UI/unit test contracts and additive Room v17->v18 migration without data loss.

---

### PHASE 2 — Compact Wire Protocol — `DONE`
- *Files:* [nexus_wire.proto](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/main/proto/nexus_wire.proto), [MeshPacketSerializer.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/main/java/com/meshlink/app/mesh/util/MeshPacketSerializer.kt), [WireFragmenter.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/main/java/com/meshlink/app/mesh/util/WireFragmenter.kt), [NearbyHandshakeCoordinator.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/main/java/com/meshlink/app/mesh/repository/NearbyHandshakeCoordinator.kt), [NearbyPacketDispatcher.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/main/java/com/meshlink/app/mesh/repository/NearbyPacketDispatcher.kt), [NearbyRepositoryImpl.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/main/java/com/meshlink/app/mesh/repository/NearbyRepositoryImpl.kt), [MeshtasticTransport.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/main/java/com/meshlink/app/mesh/transport/MeshtasticTransport.kt), [CompactWireProtocolTest.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/test/java/com/meshlink/app/mesh/util/CompactWireProtocolTest.kt), [WireFragmentationTest.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/test/java/com/meshlink/app/mesh/util/WireFragmentationTest.kt), [FakeNearbyClientProtocolTest.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/test/java/com/meshlink/app/mesh/repository/FakeNearbyClientProtocolTest.kt), [MeshPacketFuzzTest.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/core/mesh/src/test/java/com/meshlink/app/mesh/util/MeshPacketFuzzTest.kt), [0008-compact-wire-protocol.md](file:///c:/Users/deeks/NEXUS%20SUPPORT/docs/adr/0008-compact-wire-protocol.md).
- *Outcome:* Shipped Protobuf-lite binary wire format (`0x4E 0x01`) with `wireCaps` handshake negotiation (`WireVersion`), 1-release JSON read compatibility (`decodeWirePacket()`), `<= 180` B encrypted canonical SOS budget verification, bounded MTU fragmentation/out-of-order reassembly (`WireFragmenter` / `WireReassembler`, `0x4E 0xF1`), LoRa transport dual-format decode, untouched Tink/AES-GCM/ECIES envelope semantics, byte-for-byte golden vector tests, and ADR-0008.
- *Risks:* Multi-version mixed field mesh (`JSON_V0` + `PROTO_V1`) should complete physical 2-phone & LoRa hardware tests in Phase 9 before JSON write retirement.

---

### PHASE 3 — Localization & Accessibility — `DONE`
- *Files:* [strings.xml](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/main/res/values/strings.xml), `values-{hi,kn,ta,te,bn,mr}/strings.xml`, [lint.xml](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/lint.xml), [build.gradle.kts](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/build.gradle.kts), [ci.yml](file:///c:/Users/deeks/NEXUS%20SUPPORT/.github/workflows/ci.yml), [TRANSLATION_STATUS.md](file:///c:/Users/deeks/NEXUS%20SUPPORT/docs/TRANSLATION_STATUS.md), [Theme.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/main/java/com/meshlink/app/ui/theme/Theme.kt), [ThemeAndContrastUiTest.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/test/java/com/meshlink/app/ui/theme/ThemeAndContrastUiTest.kt), [AccessibilityAndLocalizationUiTest.kt](file:///c:/Users/deeks/NEXUS%20SUPPORT/app/src/test/java/com/meshlink/app/ui/a11y/AccessibilityAndLocalizationUiTest.kt), [i18n.js](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/frontend/src/i18n.js), `cloud/frontend/src/locales/{en,hi,kn,ta,te,bn,mr}.json`, [i18n.test.jsx](file:///c:/Users/deeks/NEXUS%20SUPPORT/cloud/frontend/src/i18n.test.jsx), and all localized Android Compose / React UI screens.
- *Outcome:* Extracted every Compose UI literal into `569` XML keys across `en`, `hi`, `kn`, `ta`, `te`, `bn`, `mr`, enabled synthetic pseudo-locales (`en-rXA`/`ar-rXB` in `debug`) and CI `verifyComposeStringsLint` + `lintDebug` gates, audited and fixed informative `contentDescription` attributes (`AdminDashboardScreen`, `DiscoveryScreen`) and `>= 48.dp` / `Role.Button` semantics (`MedicalProfileScreen`, `BroadcastScreen`), upgraded `MeshLinkDarkColorScheme` so all `DARK`, `LIGHT`, and `SUNLIGHT` foreground/onRole/container pairs satisfy WCAG AA (`>= 4.5:1`), replaced hardcoded `cloud/frontend/src/i18n.js` with `i18next` + `react-i18next` across all `7` locales (`194` keys each) and all React components with live HUD cycling + selector, and marked all non-English emergency-critical keys (`115` Android, `38` Web) as **`DRAFT`** in `docs/TRANSLATION_STATUS.md`.
- *Risks:* Native-speaker medical/emergency copy sign-off for non-English `DRAFT` strings and physical TalkBack device QA remain required before promoting emergency translations from `DRAFT` in Phase 9/10.

---

### PHASE 4 — Field UX, Quick Access & Performance Budgets
- *Files:* `AndroidManifest.xml`, `SosQuickTileService.kt`, Lock-screen SOS launcher activity, hardware-button gesture handler with accidental-trigger confirm/cancel countdown, `SosScreen.kt` ("What happens next" stages + low-battery SOS-only mode), `baselineprofile` / `benchmark` Gradle module, `.github/workflows/ci.yml` budget check.
- *Risks:* Android 14+ foreground service launch constraints from lock-screen / Tile / background require strict compliance (`SPECIAL_USE`/`CONNECTED_DEVICE` rules and tests).

---

### PHASE 5 — Backend & Ops
- *Files:* `cloud/backend/app/core/observability.py`, OTel instrumentation, `ops/grafana/*.json`, `ops/alerts/*.yml`, `docs/runbook.md` links, `.github/workflows/ci.yml` live Postgres+PostGIS+Redis job running backup/restore drill (`scripts/backup_postgres.sh` / `restore_postgres.sh`) + unskipping `test_b1`, `test_b3`, `test_b5`, `cloud/backend/benchmark_load_capacity.py` + soak runner, `docs/CAPACITY_AND_SLOS.md`.
- *Risks:* CI runtime and container startup flakes require deterministic health checks.

---

### PHASE 6 — Web Console
- *Files:* `cloud/frontend/tsconfig.json`, incremental `.ts`/`.tsx` migration + `eslint.config.js` + `.prettierrc`, Vite `manualChunks` splitting (`< 500 kB`), React `ErrorBoundary`, PWA service worker + stale-data offline banner, `.github/workflows/ci.yml` typecheck/lint + Playwright E2E against live `docker-compose` uploading screenshots.
- *Risks:* Gradual TS migration (`allowJs` + `checkJs`/`.tsx`) avoids breaking existing JS modules while adding strict CI type-checking.

---

### PHASE 7 — Interop (CAP 1.2 & CoT Bridge)
- *Files:* `cloud/backend/app/services/cap_service.py`, `/api/v1/interop/cap` export/import endpoints + XML XSD/schema validation, `cloud/cot-bridge/` (isolated container, disabled by default in compose), contract tests for CAP 1.2 + CoT.
- *Risks:* Strict XML parsing (`defusedxml`) mandatory to avoid XXE vulnerabilities.

---

### PHASE 8 — Code Health
- *Files:* `build.gradle.kts` (`ktlint`, `detekt`, `kover` floor), `.github/workflows/ci.yml` (`ruff`, `mypy`, `ktlintCheck`, `detekt`, `koverVerify`), characterization tests first, then modular split of `NearbyRepositoryImpl.kt` (`1261` LOC), `MeshRouter.kt` (`1153` LOC), and `MeshMapScreen.kt` (`926` LOC).
- *Risks:* Refactoring core mesh routing/repository requires rock-solid characterization tests beforehand so zero behavior changes occur.

---

### PHASE 9 — Release Engineering & Hardware Validation Kit
- **Mandatory Pre-Release Pin Gate:** Replace placeholder TLS SPKI pins (`MESHLINK_TLS_HOST`, `MESHLINK_TLS_PIN_PRIMARY`, `MESHLINK_TLS_PIN_BACKUP` / `meshlink.tls.pin.*`) with real primary + backup certificate SPKI hashes before any `staging` or `release` build communicates with a live backend (`NetworkModule` fails closed on placeholder pins).
- *Files:* `.github/workflows/release.yml` (signing secrets + AAB + staged rollout metadata), `app` in-app update/version check notice, `docs/PLAY_STORE_READINESS.md`, `docs/ROLLBACK_PROCEDURE.md`, `SosScreen.kt` `"Supplements and does not replace 112 / local emergency services"` visible notice, `scripts/hw_validation/*.sh|.ps1` + updated checklists (explicitly marked `NOT RUN` for owner execution).

---

### PHASE 10 — Brand & Repo Hygiene
- *Prerequisite:* Confirm single official product name with owner before renaming labels/packages/services/DB identifiers (additive/safe migrations only).
- *Scope:* Align app name, web console titles, service names, move `paper/`, `report/`, `qa/`, dataset scripts, legacy task trackers into `docs/archive/` (preserving git history with `git mv`), and rewrite root `README.md` for end-users and emergency operators with honest limitations.
