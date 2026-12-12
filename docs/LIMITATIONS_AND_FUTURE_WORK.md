# Nexus Support — Known Limitations & Post-Beta Roadmap

> **Classification:** Pre-Launch v1.0.1 Beta Release Candidate (`com.nexussupport.app`).  
> **Safety Boundary:** Nexus Support supplements and does **not** replace `112`, `911`, or regulated emergency dispatch services.

---

## 1. Current Technical & Operational Limitations

### 1.1 Unexecuted Physical Multi-Device RF & LoRa Hardware Validation (`L4`)
- **Current State:** Android unit tests (`FakeNearbyBus`, `MeshRouter` simulation, Tink/Protobuf unit vectors, Room v18 migration tests), backend Postgres/PostGIS/Redis integration tests, Playwright Compose E2E, and automated security/contract suites pass in software/CI (`STATE.md`).
- **Gap:** Physical over-the-air validation remains unexecuted by project owners:
  - Two-device Android Nearby Connections (`docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md` — `NOT TESTED`)
  - 3+ device multi-hop relay & network-partition healing (`docs/testing/MULTI_HOP_CHECKLIST.md` — `NOT RUN`)
  - Physical LoRa/Meshtastic USB-OTG / BLE serial transceiver end-to-end tests (`docs/testing/LORA_HARDWARE_CHECKLIST.md` — `NOT RUN`)
  - On-device ART/Macrobenchmark frame/RSS capture (`:benchmark:connectedBenchmarkAndroidTest`)

### 1.2 Trust Establishment Without Central PKI (Manual SAS / QR Required)
- **Current State:** Peer sessions use Google Tink ECIES/ECDSA keys with Android Keystore backing. Any peer that has not completed out-of-band 6-digit SAS or QR fingerprint verification is clearly flagged with an `UNVERIFIED PEER` warning across chat, SOS cards, and map overlays, and unverified SOS alerts are still received/relayed rather than silently dropped.
- **Gap:** In an ad-hoc RF deployment without prior key distribution, skipping physical QR/SAS comparison leaves the initial key exchange vulnerable to an active on-path RF attacker masquerading as an unverified peer.

### 1.3 Non-English Emergency Copy Review Status
- **Current State:** All 614 Android string keys and 7 locales (`en`, `hi`, `kn`, `ta`, `te`, `bn`, `mr`) pass CI localization parity and RTL/font-scale checks, alongside all 7 Web Console locale bundles.
- **Gap:** `142` emergency-critical Android UI strings in non-English locales remain marked `DRAFT` in [docs/TRANSLATION_STATUS.md](TRANSLATION_STATUS.md) pending native-speaker emergency-domain sign-off.

### 1.4 External ATAK / TAK Server Interoperability Scope
- **Current State:** OASIS CAP 1.2 XML import/export (`/api/v1/interop/cap`) is schema-validated against XSD (`cap-v1.2.xsd`), and the standalone CoT 2.0 bridge container (`cloud/cot-bridge/`) validates `cot-event.xsd` and fails closed (`COT_BRIDGE_ENABLED=false`) by default.
- **Gap:** End-to-end live telemetry ingestion into an external production ATAK/FreeTAKServer/TAK Server cluster on field hardware has not been field-verified outside contract tests.

### 1.5 Offline Web Map Tiles Require Sidecar / LAN Tile Hosting
- **Current State:** Android ships native Mapsforge `.map` rendering (`docs/operations/OFFLINE_MAPS.md`), while the React Web Command Console caches its PWA app shell (`sw.js`) and last-known operational snapshot (`localStorage`) for offline continuity and supports offline XYZ PNG raster tiles via `VITE_LOCAL_TILE_URL` ([docs/OFFLINE_TILES_GUIDE.md](docs/OFFLINE_TILES_GUIDE.md)).
- **Gap:** The browser console does not embed a client-side `.mbtiles` SQLite/vector decoder; operators running an air-gapped web console need a local tile HTTP container/directory alongside the stack.

### 1.6 Production Secret, Signing & Cellular Delivery Boundaries
- **Current State:** Staging/production builds enforce fail-closed Gradle checks for non-placeholder TLS SPKI pins and upload keystore configuration, and backend strict startup enforces non-default secrets, explicit CORS origins, and live Redis.
- **Gap:** Play Console rollout tracks require the owner's release keystore, domain TLS SPKI hashes (`scripts/compute_spki_pin.sh`), and Google Play service account JSON. On-device SOS notifications rely on local `NearbyService` foreground mesh + `GatewaySyncWorker` downlink polling rather than compiled Firebase Messaging (`google-services.json`).

---

## 2. Post-Beta Field & Operational Roadmap

| Priority | Item | Verification Gate |
| :---: | :--- | :--- |
| **P0** | Execute 2-device, 3-phone multi-hop, and LoRa hardware tests (`scripts/hw_validation/`) | Signed L4 field evidence in `docs/testing/*.md` |
| **P0** | Native-speaker emergency copy review (`hi`, `kn`, `ta`, `te`, `bn`, `mr`) | Clear all `DRAFT` entries in `docs/TRANSLATION_STATUS.md` |
| **P0** | Provision real production domain TLS SPKI pins + upload keystore secrets | Signed AAB internal track rollout via `.github/workflows/release.yml` |
| **P1** | Capture physical device Macrobenchmark startup/frame/RSS baseline | `scripts/check_perf_budgets.py --benchmark-json ...` pass |
| **P1** | Live TAK Server / ATAK CoT UDP/TCP relay interoperability test | Field CoT exchange log with `cot-bridge` enabled |
| **P2** | Browser-side vector `.mbtiles` / MapLibre GL JS offline caching | Zero-server vector map rendering in offline PWA E2E |
