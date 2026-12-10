# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added / Fixed (Phase 3 — Localization & Accessibility)
- **Android 7-Locale Compose Localization, Lint Gate & `DRAFT` Tracking (`strings.xml`, `app/lint.xml`, `app/build.gradle.kts`, `ci.yml`, `docs/TRANSLATION_STATUS.md`):** Extracted all hardcoded UI literals across Compose screens into `569` XML resource keys across `en`, `hi`, `kn`, `ta`, `te`, `bn`, and `mr` (`values*/strings.xml`), enabled debug synthetic pseudo-locales (`en-rXA`/`ar-rXB`), added Gradle `verifyComposeStringsLint` + `lint.xml` rules (`HardcodedText`, `MissingTranslation`, `ExtraTranslation`, `ContentDescription`, `RtlSymmetry`, `RtlHardcoded` as `error`) wired into CI, and flagged all `115` non-English emergency-critical keys as **`DRAFT`** pending native-speaker review.
- **Accessibility, WCAG AA Dark Contrast, Touch Targets & Robolectric Compose Verification (`Theme.kt`, `AdminDashboardScreen`, `DiscoveryScreen`, `MedicalProfileScreen`, `BroadcastScreen`, `HomeScreen`, `SosScreen`, `ThemeAndContrastUiTest`, `AccessibilityAndLocalizationUiTest`):** Added descriptive `contentDescription` resources for non-decorative cloud/peer status icons, enforced `>= 48.dp` minimum touch targets and `Role.Button` semantics on clickable controls, updated `MeshLinkDarkColorScheme` tokens + consumer `on*` foregrounds so every role/surface and container pair in `DARK`, `LIGHT`, and `SUNLIGHT` achieves `>= 4.5:1` WCAG AA contrast, and added automated TalkBack semantics, `fontScale = 2.0f`, `LayoutDirection.Rtl`, `en-rXA` pseudo-locale, and 7-locale Robolectric tests.
- **Full Web Command Console `i18next` Localization (`cloud/frontend/src/i18n.js`, `src/locales/*.json`, `src/i18n.test.jsx`):** Replaced the 13-key EN/HI map with `i18next` + `react-i18next` and `194`-key JSON catalogs across `en`, `hi`, `kn`, `ta`, `te`, `bn`, and `mr` (`38` emergency keys flagged **`DRAFT`** in `docs/TRANSLATION_STATUS.md`), localized all 8 command console components + mobile navigation + HUD language cycle/dropdown selector, and added catalog parity and dynamic 7-locale switching Vitest coverage.

### Added / Changed (Phase 2 — Compact Wire Protocol)
- **Protobuf-lite Binary Wire Format (`nexus_wire.proto`, `MeshPacketSerializer`):** Added `[0x4E, 0x01]` `PROTO_V1` wire framing using `protobuf-javalite`, `CompactSosPayload` (binary UUID, 1e-7 fixed-point coords, delta timestamps, omitted redundant fields), fail-closed unknown binary version handling, and 1-release legacy UTF-8 JSON read compatibility (`decodeWirePacket()`). Canonical SOS frames fit `<= 180` bytes both unencrypted and AES-256-GCM encrypted (`WIRE_ENCODING_AES_GCM_COMPACT_SOS`), while leaving `EncryptionService` and `EciesService` envelope layouts untouched (`CompactWireProtocolTest`, `MeshPacketFuzzTest`).
- **Explicit Version Negotiation & Compact Link Dispatch (`NearbyHandshakeCoordinator`, `NearbyPacketDispatcher`, `MeshtasticTransport`):** Advertised `wireCaps = [1, 2]` in handshake packets, negotiated highest mutually supported `WireVersion` (`PROTO_V1` vs `JSON_V0` fallback), switched link-encrypted `SOS`/`ACK` dispatch onto compact binary Protobuf v1 payloads without Base64 expansion for v2 peers, and added compact wire decoding in `MeshtasticTransport` (`FakeNearbyClientProtocolTest`).
- **Bounded MTU Fragmentation & Reassembly (`WireFragmenter`, `WireReassembler`, `NearbyRepositoryImpl`):** Added `[0x4E, 0xF1]` 10-byte MTU fragment headers with thread-safe bounded reassembly (out-of-order assembly, duplicate idempotency, 30s TTL expiration, `maxPartialMessages = 64` cap, disconnect cleanup), tested in `WireFragmentationTest` and `FakeNearbyClientProtocolTest`, and documented in `docs/adr/0008-compact-wire-protocol.md`.

### Added / Fixed (Phase 1 — Task 1.2 Visible Peer Verification QR/SAS & `"UNVERIFIED PEER"` SOS Warning)
- **QR + SAS Identity Verification Dialog (`VerifyPeerDialog`, `HandshakeManager`):** Added SHA-256 public key fingerprint (`computeKeyFingerprint`), QR verification payload builder (`buildVerificationQrPayload`), and strict code/QR matcher (`matchesVerificationInput`) in `HandshakeManager.kt`, plus a shared `VerifyPeerDialog.kt` rendering a deterministic pure-Kotlin ISO-18004 Version 4-L QR matrix, 6-digit SAS code, key fingerprint, clipboard URI copy, and mismatch guard.
- **No Unverified `"Encrypted"` Badge & Clear `"UNVERIFIED PEER"` Warnings (`ChatScreen`, `SosScreen`, `DiscoveryScreen`):** Removed ambiguous `"Encrypted"` / `"ECDH Encrypted"` labels on unverified peers in `ChatScreen.kt` and `DiscoveryScreen.kt`, added hard-to-miss `"UNVERIFIED PEER"` banners and `>= 48.dp` `"Verify Peer (QR / SAS)"` actions across `ChatScreen`, `ChatMessageComponents.SosMessageCard`, `SosScreen.ReceivedSosCard`, and `DiscoveryScreen.DeviceCard`, while preserving full SOS reception, display, and mesh relay (`HandshakeManagerTest`, `PeerVerificationUiTest`).

### Added / Fixed (Phase 1 — Task 1.4 Parser Hardening & Fuzz/Property Suites)
- **Parser Security Hardening (`MeshPacket`, `SosBeaconCodec`, Sync API):** Added linear `MAX_JSON_NESTING_DEPTH = 64` pre-check and `JSONObject.NULL` safe handling in `MeshPacketSerializer.kt`, clamped unsigned decoded beacon severity to `1..5` in `SosBeaconCodec.kt`, added `allow_inf_nan=False` + `signature`/`publicKey` bounds in `gateway_sync.py`, fixed a fuzz-uncovered FastAPI HTTP `500` crash (`ValueError: Out of range float values are not JSON compliant: nan`) on `RequestValidationError` responses in `cloud/backend/main.py`, and enforced `MAX_REQUEST_BODY_BYTES` (`4 MiB`, returning HTTP `413`).
- **Property, Malformed-Corpus, Bit-Flip & Oversized Fuzz Suites:** Added deterministic seeded fuzz tests in `MeshPacketFuzzTest.kt`, `SosBeaconCodecFuzzTest.kt`, and `cloud/backend/test_fuzz_sync_payloads.py` verifying round-trip invariants, bounded memory/time on multi-megabyte inputs, fixed PR CI seed/iterations (`ci.yml`), and a nightly `10k`/`3k` workflow (`nightly-fuzz.yml`).

### Added / Fixed (Phase 1 — Task 1.3 Backend Lockfile Split, `--require-hashes`, CycloneDX SBOM & Release Provenance)
- **Runtime vs Dev Dependency Split & SHA-256 Hash Pinning:** Removed `pytest` and `pytest-asyncio` (plus test-only transitive packages `colorama`, `iniconfig`, `packaging`, `pluggy`, `pygments`) from `cloud/backend/requirements.txt` and `cloud/backend/requirements.lock`; introduced `cloud/backend/requirements-dev.txt` and `cloud/backend/requirements-dev.lock` inheriting `requirements.lock` with verified PyPI SHA-256 hashes on every entry.
- **Production Container Hardening & CI Audits:** Enforced `pip install --no-cache-dir --require-hashes -r requirements.lock` in `cloud/backend/Dockerfile`, updated CI jobs to install `--require-hashes -r cloud/backend/requirements-dev.lock` and audit both lockfiles with `pip-audit --require-hashes --disable-pip`, and upgraded CI SBOM generation to CycloneDX JSON (`backend-runtime-cyclonedx.json`, `backend-dev-cyclonedx.json`, `frontend-cyclonedx.json`) with structural schema assertions (`test_dependency_supply_chain.py`).
- **Signed Release Provenance:** Added `id-token: write`, `attestations: write`, `SHA256SUMS.txt`, OCI `provenance: mode=max` + `sbom: true`, and `actions/attest-build-provenance@v2` across Android APK/AAB artifacts and GHCR container images in `.github/workflows/release.yml`.

### Added / Fixed (Phase 1 — Task 1.1 Environment Allowlist, Fail-Closed Staging/Prod & Redis WS Tickets)
- **Strict `ENVIRONMENT` Allowlist & Staging Parity:** Restricted `ENVIRONMENT` to `{development, test, staging, production}` (unknown values like `prod`/`qa` fail closed on startup), applied full production-strict checks (`GATEWAY_API_KEYS`, `OPERATOR_TOKENS`, `JWT_SECRET >= 32`, non-empty HTTPS `CORS_ORIGINS`, PostgreSQL `DATABASE_URL`, reachable `REDIS_URL`, TLS WebSockets, `/docs` & `/openapi.json` disabled, authenticated `/metrics`, JSON logging) to both `staging` and `production`.
- **Redis-Only WS Tickets Outside Dev/Test:** Removed in-memory `_ws_tickets` read and write fallbacks when `ENVIRONMENT` is `staging` or `production` (returning HTTP `503` if Redis is unavailable), and fixed a latent missing `import json` in `cloud/backend/app/core/redis_state.py` for JWT user ticket payloads (`test_b1_redis_multiworker.py`).
- **CI Zero-Skip Container Gate:** Set `TEST_REDIS_URL` alongside `REDIS_URL` and `TEST_POSTGRES_URL` in `.github/workflows/ci.yml` (`backend-tests`) and added a JUnit XML check failing CI if any backend test (including `test_b1`/`test_b3`/`test_b5`) is skipped or fails.

### Added / Fixed (Phase 1 — Task 1.5b ACK Stages & Room v18)
- **Additive Room v17 → v18 Migration:** Added nullable `hopAckAt`, `gatewayAckAt`, and `responderAckAt` columns to `SosPacketEntity` (`AppDatabase.MIGRATION_17_18`, `DatabaseModule`, exported schema `core/data/schemas/.../18.json`) with `MigrationTest.migrate17To18` validation.
- **4-Stage ACK Lifecycle & UI Distinction:** Exposed monotonic `SosPacketData.AckStage` (`QUEUED`, `HOP_ACKED`, `GATEWAY_ACKED`, `RESPONDER_ACKED`) and `SosDeliveryState.GATEWAY_ACKNOWLEDGED` / `RESPONDER_ACKNOWLEDGED` in `SosViewModel`, replacing ambiguous peer/cloud copy in `SosScreen` with a 4-stage `SosAckStageStepper` and stage-specific `ReceivedSosCard` badges (`SosViewModelTest`, `SosScreenAckStageUiTest`).
- **F6b (`MeshRouter` Background Hop-ACK):** `MeshRouter.decryptAndPersist` now records `hopAckAt` and `ACKNOWLEDGED` directly via `sosRepository?.recordHopAck` when `PacketType.ACK` arrives without an active UI `SosViewModel` (`SosRadioFlapDurabilityTest`).
- **F8b/c (Backend `RELAYED` Fix, Responder-ACK Downlink & LoRa SOS Decode):** Normalized `"RELAYED"`/`"FAILED"` statuses to `"REPORTED"` in `/api/v1/sync/sos` (preventing HTTP `409` on operator transitions), added `sos_acks` Responder-ACK downlink reconciliation across `gateway_sync.py` & `GatewaySyncWorker`, preserved SOS UUID in `NearbySosCoordinator.sendSosViaLoRa`, and decoded LoRa SOS JSON as `PacketType.SOS` instead of `ROUTED_CHAT` (`test_audit_phase2_pipeline.py`, `MeshtasticProtoSerializationTest`, `GatewaySyncWorkerTest`).

### Fixed (Phase 1 — Task 1.5a SOS Delivery Durability)
- **F1 (`0495075`):** Guarded terminal SOS statuses (`DELIVERED`, `ACKNOWLEDGED`) atomically via `SosPacketDao.updateStatusIfNotTerminal`, included unsynced `FAILED` rows in `getActiveLocal` recovery and `SosViewModel` init, and allowed `GatewaySyncWorker` to promote `FAILED` -> `DELIVERED` upon cloud receipt (`SosOutboxDurabilityTest`, `SosDeliveryDurabilityTest`).
- **F2 (`fe7869a`):** Deferred `NearbyHandshakeCoordinator` queue flushing until reciprocal encrypted `ENC1:` session confirmation (`onPeerSessionConfirmed`) and added a bounded (`32`) `ConnectionState.HANDSHAKING`-only pre-session replay buffer in `NearbyRepositoryImpl`, eliminating asymmetric `UNAUTHENTICATED_PEER` drops while preserving strict rejection of unauthenticated peers (`SosRadioFlapDurabilityTest`, verified 20 consecutive runs).
- **F5 (`0d46fcb`):** Guarded `SosPacketDao.deleteOldest` against evicting `cloudSynced = 0` or active `PENDING`/`SENT` rows (allowing logged overflow when protected rows fill capacity) and prevented `MeshRouter.enqueuePending` from evicting existing P10+ SOS entries when a queue is full of SOS traffic (`SosRepositoryImplTest`, `SosOutboxDurabilityTest`, `MeshRouterTest`).
- **F6a (`33990e9`):** Deferred deletion of targeted `pending_messages` rows and `SENT` status updates until `NearbyPacketDispatcher` `sendPayload` `onSuccess` fires `MeshRouter.confirmPendingDispatched` with in-flight deduplication (`SosRadioFlapDurabilityTest`, `MeshRouterTest`).
- **F8a (`027534a`):** Fixed `GatewaySyncWorker` to attribute `gatewayDeviceId` and `X-Device-Id` to `keyProvider.deviceId` (with `KEY_DEVICE_ID`/`ANDROID_ID` fallback only when blank) instead of borrowing `packetsToSync.firstOrNull()?.senderId` (`GatewaySyncWorkerTest`, `SosDeliveryDurabilityTest`).
- **F3 (`599a1be`):** Updated `MeshRouter.buildForwardTargets` to persist relayed SOS packets into `pending_messages` when `0` downstream peers are connected, verified by a 3-node store-and-forward mule test across peer disconnect/reconnect (`MeshRouterTest`, `SosRadioFlapDurabilityTest`).
- *Deferred per 1.5a triage:* `F4` (disconnect on transient transfer failure), `F6b` & `F8b/c` (Room v18 ACK-stage persistence / backend `RELAYED` & responder-ACK downlink -> Task `1.5b`), `F7` (GPS window / `EXTRA_BOOT_RECOVERY` / BT OFF->ON beacon restart -> Phase 4).

### Fixed (Pre-Phase 1 Cleanup)
- Eliminated ViewModel coroutine teardown leak behind the intermittent `SosViewModelTest` (`UncaughtExceptionsBeforeTest`) failure by introducing shared `MainDispatcherRule` (shared `StandardTestDispatcher`/`TestScope` + `ViewModelStore.clear()` before `Dispatchers.resetMain()`), unifying scheduler usage across all 12 ViewModel unit test suites (`SosViewModelTest`, `HomeViewModelTest`, `DiscoveryViewModelTest`, `ChatViewModelTest`, `AssignmentsViewModelTest`, `BroadcastViewModelTest`, `DiagnosticsViewModelTest`, `EmergencyGuideViewModelTest`, `MapDownloadViewModelTest`, `SettingsViewModelTest`, `SettingsViewModelAiTest`, `AiAssistantViewModelTest`), verified across 5 consecutive default-worker `:app:testDebugUnitTest` runs.
- Hardened `NetworkModule.createOkHttpClient` with `@VisibleForTesting(otherwise = NONE)` delegating cleanly from `buildOkHttpClient`, keeping `provideOkHttpClient()` fail-closed on non-debug builds, with regression tests verifying fail-closed placeholder pins and zero production callers of `createOkHttpClient`.
- Added `testStagingUnitTest` and `testReleaseUnitTest` (with `-PallowUnsignedRelease` scoped strictly to release JVM unit tests) to `.github/workflows/ci.yml`, confirmed `app/build.gradle.kts` untouched, and added mandatory pre-release SPKI pin replacement gate to Phase 9 of `.gsd/ROADMAP.md`.
- Fixed all 7 real failures in `:app:testStagingUnitTest` and `:app:testReleaseUnitTest`:
  - Exposed `@VisibleForTesting NetworkModule.createOkHttpClient(..., certificatePinner)` while keeping `provideOkHttpClient()` fail-closed on staging/release placeholder TLS pins, fixing 2 `NetworkModuleTest` failures.
  - Added test-only `composeRuleChain(composeRule)` helper (`Shadows.shadowOf(app.packageManager).addActivityIfNotPresent(...)`) for Robolectric Compose UI tests (`ChatTimelineScreenTest`, `OfflineMapsUiTest`, `ThemeAndContrastUiTest`), fixing 5 `ComponentActivity` resolution failures without polluting staging/release APKs.
  - Fixed `FakeNearbyClientProtocolTest` milestone log ordering race (`waitUntil` on `repoB` `SOS_RECEIVED` diagnostic log before disconnect).
  - Un-ignored and tracked `.gsd/SPEC.md` and `.gsd/ROADMAP.md` (`1.5a -> 1.5b -> 1.1 -> 1.3 -> 1.4 -> 1.2` execution order) and synced `README.md` / `STATE.md` verified test counts (`493 / 205 / 45`).

### Audit (v1.0 Beta Phase 0)
- Verified fresh Phase 0 test/build baseline (`493` Android debug/domain unit tests + `lintDebug` + R8 `assembleStaging`, `205 passed / 3 Docker-skipped` backend pytest, `45/45` Vitest + production Vite build) in `docs/evidence/v1_0_beta_baseline_2026-12-08.md`.
- Produced ranked launch-readiness gap report in `docs/evidence/v1_0_beta_gap_report.md` and 10-phase roadmap in `.gsd/ROADMAP.md` verifying suspected issues `(a)`–`(e)`.

### Added
- **On-Demand 20 km Privacy-Preserving Offline Vector Maps (Android + FastAPI + Docker):**
  - Backend `/api/v1/maps/*` endpoints (`POST /regions`, `GET /regions/{id}`, `GET /regions/{id}/download` with HTTP `Range` `206`/`416` & `ETag`, `GET /health`), `map_regions` + `map_device_quotas` Alembic migration (`d4f1a2b3c4e5`), DB job queue, per-device daily quota, LRU cache eviction, `python -m app.cli maps` (`prewarm`, `refresh-extract`, `evict`, `work-once`), and non-root `cloud/map-generator` service (`osmium-tool 1.15.0` + `osmosis 0.48.3` + `mapsforge-map-writer 0.20.0`, `shell=False`).
  - Android `MapGridSnapper` (`0.08°` cell snapping so raw coordinates never leave the device), Room v17 `OfflineMapRegionEntity` (`MIGRATION_16_17`), `MapDataManager` resumable SHA-256 + Mapsforge header verification + `StatFs` storage guard + LRU pruning, non-blocking `OfflineMapSyncWorker` (`DATA_SYNC`), multi-file `MapsForgeTileSource.createFromFiles` loading, `"Outside your downloaded map"` banner, `"Download my area"` (`5–30 km`), metered-data prompt, `"© OpenStreetMap contributors"` attribution, and Settings shortcut.
- **Typed Message Parsing, Deterministic Ordering, Theme Modes & Motion Polish (Android + Web):**
  - Sealed `MessageUiModel` hierarchy (`Chat`, `Sos`, `Ack`, `System`, `Location`, `Assignment`, `Unknown`), thread-safe bounded-LRU `MessageContentMapper` (32 KB guard, malformed/corrupt/unknown safe fallback, zero raw `{` JSON leakage), and `ChatTimelineBuilder` (strict `(timestamp, id)` sorting, ID deduplication, `Today`/`Yesterday`/`dd MMM yyyy` date headers, unread divider).
  - Rich typed Compose message cards in `ChatMessageComponents.kt` + `ChatScreen` (delivery state ticks morph + Retry action, SOS severity icon+color+text badges, coordinates/`"No location"` + `"Open on Map"`, compact ACK/System rows, debug-only `Unknown` details, smart bottom auto-scroll) plus clean `HomeViewModel`, `MeshRouter` notification, and `MessageSummaryServiceImpl` previews.
  - Shared `cloud/frontend/src/utils/payloadFormatter.js` wired across `EventTimeline.jsx`, `IncidentQueue.jsx`, and `DispatchPanel.jsx` (with deterministic ordering, incident grouping, and `DEV`/debug-only raw payload drawer) + `TopHUD` `CountUpNumber` & `prefers-reduced-motion`-safe card transitions.
  - True persisted Android `ThemeMode` (`DARK`, `LIGHT`, `SUNLIGHT`) via `SettingsRepository` + `Theme.kt` WCAG AA/AAA palettes, `TextMuted` dark contrast upgrade (`#94A3B8`), `ConnectionStatusChip`, and `SettingsScreen` theme selector.
- **Two-Phone Offline Nearby Connections SOS + Authenticated ACK Hardening:**
  - `NearbyClient` / `GoogleNearbyClient` / `FakeNearbyClient` transport abstraction with `NexusMeshLogger` structured logging (`[NexusMesh]`) and `NearbyErrorMapper` actionable error reporting.
  - AES-256-GCM authenticated payload encryption on SOS and ACK envelopes gated strictly behind `AUTHENTICATED` sessions and manual peer verification (`authenticationDigits` + SAS).
  - Receiver persistence of mesh SOS packets directly to Room `sos_packets` with `cloudSynced = false`, `BuildConfig.DEBUG`-gated `DiagnosticsScreen`, and manual verification checklist (`docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md`).
- **Admin & Dispatch Console Upgrade (Web + Backend + Android):**
  - Backward-compatible provenance tracking (`originChannel`, `gatewayDeviceId`, `relayDeviceId`, `meshAckAt`) + Alembic migration `9c3d5e72f4a1` and unified `alert_manager` WebSocket event delivery.
  - Additive `/api/v1/admin/*` endpoints: system health (`/api/v1/admin/health`), 6-step lifecycle status chain (`/api/v1/admin/incidents/{id}/status-chain`), responder reassignment (`/reassign`), escalation + watchdog (`/escalate`, `/admin/escalations/check`), close with notes (`/close`), tenant-scoped RBAC user management (`/admin/users`), tenant-isolated device management (`/api/v1/devices`), and filtered audit logs with CSV export (`/admin/audit-logs`, `/admin/audit-logs/export`).
  - Web console (`App.jsx`, `TopHUD`, `IncidentQueue`, `DispatchPanel`, `TacticalMap`, `EventTimeline`, `AdminOperationsPanel`, `LoginTerminal`): live SOS alert chime on all severities, unread counter, WS drop REST backfill & `uuid` dedupe, high-contrast Sunlight theme toggle (`data-theme="sunlight"`), prominence connection-lost banner, `>= 44px` touch targets, keyboard accessibility, and responsive 390x844/768/desktop layout.
  - Android `AdminDashboardScreen` & `AdminDashboardViewModel` mirroring incidents, provenance, lifecycle status chain, responder assignment, escalation, and health telemetry with `>= 48dp` touch targets.
- **CI, Docs & Release Prep (`v1.0.0-rc2`):**
  - Updated `.github/workflows/ci.yml` (`m3-15-to-m3-24-production` trigger, explicit Vite production URLs, and tracked-source secret scan job).
  - Archived historical milestone/baseline docs to `docs/archive/` (`docs/archive/INDEX.md`), added `docs/RELEASE_CHECKLIST.md`, `docs/EVIDENCE_INDEX.md`, `scripts/DEMO_5_MIN.md`, and expanded `scripts/seed_demo.py`.

### Fixed
- Resolved thread-pool `asyncio.run` deadlock in `outbox_publisher.py` + `alert_manager.py` and unshadowed `AlertConnectionManager` in `cloud/backend/main.py`.
- Fixed `TacticalMap.jsx` infinite re-render (`Maximum update depth exceeded`) and mobile tab `ResizeObserver` `invalidateSize()` map resizing.
- Enforced `DeviceModel.organization_id == actor.organization_id` tenant isolation in `cloud/backend/app/api/v1/devices.py`.

### Earlier M3 / Integration Changes
- **Unified Connectivity & Runtime Provisioning:**
  - Android `SettingsScreen` / `SettingsViewModel` "Cloud Gateway Connectivity" card with DataStore `backendBaseUrl`, Tink-encrypted `gatewayKey`, live `/health` + `/health/ready` `"Test Connection"`, `"Sync Now"`, and truthful sync telemetry.
  - Room schema v15 -> v16 (`MIGRATION_15_16`) adding `cloudSynced` to `sos_packets` so peer mesh ACKs never suppress gateway cloud upload.
  - Periodic + immediate SOS `GatewaySyncWorker` scheduling from `MeshLinkApp` and `SosViewModel`.
  - Root `.env.example`, strict `.env.production.example`, `docker-compose.prod.yml` (Caddy TLS proxy + internal DB/Redis), and `cloud/Caddyfile`.
  - Release keystore `signingConfigs.release` in `app/build.gradle.kts` (`MESHLINK_KEYSTORE_*` / `meshlink.keystore.*`) and fail-closed `unconfigured.meshlink.invalid` prod default in `core/data/build.gradle.kts`.
  - Responsive mobile workspace switcher (`QUEUE` / `RADAR MAP` / `ASSETS`) on the web command center (`cloud/frontend/src/App.jsx`).
  - Evidence logs (`docs/evidence/docker_bringup_2026-11-28.txt`, `pg_backup_restore_drill_2026-11-28.txt`, `device_emulator_test_2026-11-28.txt`, `PHONE_TEST_CHECKLIST.md`, `playwright/`) and expanded [docs/runbook.md](docs/runbook.md).

### Fixed
- **Real Hardware / PostGIS Sync Bugs Fixed Under Verification:**
  - Alembic migration `8a2c4f91d3b0` widens epoch timestamp columns (`sos_packets.timestamp`, `node_status.timestamp`, `incidents.created_at/updated_at/resolved_at`, `responders.last_location_at/created_at`) to `BigInteger` (`with_variant(Integer, "sqlite")`), fixing PostgreSQL 32-bit `NumericValueOutOfRange` overflows on 13-digit Android `System.currentTimeMillis()` payloads.
  - `cloud/backend/main.py`: relaxed `SosPacket.senderName` `min_length=1` (with `senderId` fallback) and normalized `GatewaySyncWorker` so blank display names on mobile SOS beacons no longer trigger HTTP 422 rejections.
  - `GatewaySyncWorker` / `SettingsViewModel` / `AssignmentsViewModel`: added `KEY_PULL_DOWNLINKS` so manual sync, assignment updates, and periodic sync fetch server-to-device dispatch downlinks even when 0 SOS uploads are pending.
  - `TacticalMap.jsx`: guarded `MapFlyController` against zero-sized hidden mobile containers (`ResizeObserver` + `getSize()` check), fixing Leaflet `Invalid LatLng object: (NaN, NaN)` crashes on mobile viewport toggle.
  - `_resolve_database_url()` in `cloud/backend/app/core/config.py`: normalized bare `postgresql://` URLs to `postgresql+psycopg2://` for SQLAlchemy 2.1.
- Unified Retrofit + `GatewaySyncWorker` over OkHttp with explicit timeouts, relative paths, and dynamic interceptor URL/key resolution; removed silent `Provider { null }` fallback and raw `HttpURLConnection` split.
- Split `network_security_config.xml` into HTTPS-only `src/main` (release/staging) and cleartext-capable `src/debug` for emulator, LAN, and Tailscale testing.
- Fixed Web Command Center Tailwind CSS v4 pipeline (`@tailwindcss/vite`), enforced required `VITE_API_URL` / `VITE_WS_URL` in production `vite build`, fixed `/api/v1/responders`, `/api/v1/teams`, and `/api/v1/incidents/{id}/assignments` API parity, stored returned bearer token instead of raw password on fallback login, ingested live `sos_alert` WebSocket pushes, and added bounded exponential WS backoff.
- Consolidated backend config into `cloud/backend/app/core/config.py`, moved `JWT_SECRET` out of ephemeral generation into env-backed config, added `DELETE`/`PUT`/`PATCH` to CORS methods, blocked unauthenticated key rotation on existing enrolled devices, and aligned `cli.py` roles with `rbac.py`.
- Removed duplicate `cloud/docker-compose.yml`, keeping root `docker-compose.yml` with frontend build-arg wiring.
- SAS (Short Authentication String) UI badge in the Chat Screen to support out-of-band TOFU verification.
- Room `MigrationTest` coverage for schema upgrades from version 5 through 13.
- Hardware-backed Android KeyStore (StrongBox/TEE) implementation for device identity keys (`ProductionKeyManager`).

### Fixed
- Fatal Room migration bug (destructive fallback) when upgrading from v6/v7 to v8+.
- Man-in-the-Middle vulnerability during initial handshake by enforcing TOFU (Trust On First Use) pinning of the peer's public key.
- Removed accidentally committed `node_modules` from the frontend web interface to fix repository hygiene.

### Changed
- Refactored `KeyManager` into a `KeyProvider` interface to decouple hardware cryptography from JVM testing.
- Clarified UI state by marking the Offline AI Assistant feature as Experimental.
- **Phase 0:** Unified identity keys (deleted `CryptoManager`) for both ECDH and ECDSA.
- **Phase 0:** Added CodeQL suppressions for false-positive credential alerts.
- **Phase 0:** Documented strict additive-only protobuf versioning rules.
- **Phase 1:** Cleaned up `.gitignore` and extended PR template with architecture/security mandates.

---
**Last verified:** 2026-09-20 @ HEAD
