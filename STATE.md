# STATE.md — Nexus Support System State

**Phase:** Admin Console Upgrade, Offline Nearby SOS Hardening & Release Final Pass COMPLETE  
**Branch:** `m3-15-to-m3-24-production`  
**Release Tag Candidate:** `v1.0.0-rc2`  
**Classification:** `CONDITIONAL GO (All backend, frontend Vitest/Playwright, security/dependency, and Android JVM/Lint/APK gates passed cleanly after final edits; two-phone physical Nearby Connections SOS, multi-hop RF, LoRa hardware, and production keystore signing require physical hardware/ops execution)`

---

## 1. Verified Test Baselines (Current Session)

| Suite / Gate | Latest Result | Environment & Command | Evidence |
|---|---|---|---|
| Cloud Backend (`pytest`) | **135 / 135 PASSED** (including `test_pg_p34_admin_dispatch_features.py` & OpenAPI contract baseline) | Python 3.14, FastAPI + SQLAlchemy (`python -m pytest cloud/backend -v`) | `docs/evidence/admin_panel_2026-11-28/backend_pytest.txt` |
| Tactical Web UI (`Vitest` + Build) | **21 / 21 PASSED** (4 test files) + `vite build` clean | Node / Vite 8 / React 18 (`npm --prefix cloud/frontend test`) | `docs/evidence/admin_panel_2026-11-28/frontend_vitest_build_audit.txt` |
| Web E2E (Playwright Chromium) | **PASSED** (`live_sos_latency_sec: 0.445`, `overflowX: false`, zero buttons `< 44px`, `0` console/page errors, desktop dark/sunlight + tablet 768 + mobile 390x844 screenshots) | `python docs/evidence/admin_panel_2026-11-28/e2e_verify_admin.py` | `docs/evidence/admin_panel_2026-11-28/playwright_e2e.txt` |
| Android Unit Tests, Lint & APK | **398 / 398 XML tests PASSED** (`0` failed, `0` skipped) + `:app:lintDebug` + `:app:assembleDebug` PASSED | Gradle 8.14.5 / JDK 21 (`.\gradlew.bat testDebugUnitTest :core:domain:test lintDebug assembleDebug --no-daemon`) | `docs/evidence/admin_panel_2026-11-28/gradle_verification.txt` |
| Security & Dependency Audits | `npm audit`: **0** vulnerabilities; `pip check`: **0** broken requirements; secret scan clean | `npm audit`, `pip check`, CI secret scan | `.github/workflows/ci.yml` |

---

## 2. Unverified Hardware / Ops Gates (Require Owner Execution)
- **Two-Phone Offline Nearby SOS + Authenticated ACK:** Code + JVM protocol simulation (`FakeNearbyClientProtocolTest`) pass, but **0 physical devices attached** (`adb devices -l` empty). Execute `docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md` on two Android phones before field use.
- **Multi-Hop (3+ phones) & Physical LoRa RF:** Cannot be tested on two phones or host emulator.
- **Production Release Keystore & HTTPS Domain:** Requires `MESHLINK_KEYSTORE_*` and Caddy TLS domain setup per `docs/RELEASE_CHECKLIST.md`.
