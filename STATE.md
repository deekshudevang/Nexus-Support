# STATE.md — Nexus Support System State

**Phase:** On-Demand 20 km Offline Maps, Typed UI Polish, Nearby SOS Hardening & Release Final Pass COMPLETE  
**Branch:** `m3-15-to-m3-24-production`  
**Release Tag Candidate:** `v1.0.0-rc2`  
**Classification:** `CONDITIONAL GO (All 142 backend pytest, 25 frontend Vitest, and 435 Android JVM/Robolectric/Room XML tests + lintDebug + assembleDebug passed cleanly after final edits; physical Android Wi-Fi/Airplane-mode offline map check, two-phone physical Nearby Connections SOS, multi-hop RF, LoRa hardware, and production keystore signing require physical hardware/ops execution)`

---

## 1. Verified Test Baselines (Current Session)

| Suite / Gate | Latest Result | Environment & Command | Evidence |
|---|---|---|---|
| Cloud Backend (`pytest`) | **142 / 142 PASSED** (including `test_pg_p35_maps_regions.py`, Alembic roundtrip `d4f1a2b3c4e5`, & OpenAPI contract baseline) | Python 3.14, FastAPI + SQLAlchemy (`python -m pytest cloud/backend -v`) | `docs/evidence/offline_maps_2026-11-28/` |
| Tactical Web UI (`Vitest`) | **25 / 25 PASSED** (5 test files, including `payloadFormatter.test.js`) | Node / Vite 8 / React 18 (`npm --prefix cloud/frontend test -- --run`) | `docs/evidence/admin_panel_2026-11-28/frontend_vitest_build_audit.txt` |
| Web E2E (Playwright Chromium — prior baseline) | **PASSED** (`live_sos_latency_sec: 0.445`, `overflowX: false`, zero buttons `< 44px`, `0` console/page errors) | `python docs/evidence/admin_panel_2026-11-28/e2e_verify_admin.py` | `docs/evidence/admin_panel_2026-11-28/playwright_e2e.txt` |
| Android Unit Tests, Lint & APK | **435 / 435 XML tests PASSED** (`72` XML suites, `0` failed, `0` skipped) + `lintDebug` + `assembleDebug` PASSED | Gradle 8.14.5 / JDK 21 (`.\gradlew.bat :core:domain:test testDebugUnitTest lintDebug assembleDebug`) | `docs/evidence/offline_maps_2026-11-28/` |
| Offline `.map` Docker Generator | **PASSED** non-root `mapgen` (`uid 1000`) build in `meshlink-map-generator:local` (`cell_162_969_r5.map`, `8,177,686` bytes, `mapsforge binary OSM` header) | `docker build ./cloud/map-generator` + `build_map_from_pbf` | `docs/evidence/offline_maps_2026-11-28/` |

---

## 2. Unverified Hardware / Ops Gates (Require Owner Execution)
- **Physical Android Offline Map Airplane-Mode Check:** `adb.exe devices` showed zero connected devices after final build; execute `docs/evidence/offline_maps_2026-11-28/PHYSICAL_DEVICE_CHECKLIST.md` (currently marked `NOT TESTED`).
- **Two-Phone Offline Nearby SOS + Authenticated ACK:** Code + JVM protocol simulation (`FakeNearbyClientProtocolTest`) pass, but **0 physical devices attached** (`adb devices -l` empty). Execute `docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md` on two Android phones before field use.
- **Multi-Hop (3+ phones) & Physical LoRa RF:** Cannot be tested on two phones or host emulator.
- **Production Release Keystore & HTTPS Domain:** Requires `MESHLINK_KEYSTORE_*` and Caddy TLS domain setup per `docs/RELEASE_CHECKLIST.md`.
