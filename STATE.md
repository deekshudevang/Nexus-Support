# STATE.md — Nexus Support System State

**Phase:** Full-Stack Security, Pipeline Integrity, Frontend & Android Audit Hardening (Phases 0–6) COMPLETE  
**Branch:** `m3-15-to-m3-24-production`  
**Release Tag Candidate:** `v1.0.1-rc1`  
**Classification:** `CONDITIONAL GO (All 198 local backend pytest cases [+3 Docker-gated skips when Postgres/Redis offline], 41 frontend Vitest cases + Vite build, and 479 Android JVM/Robolectric/Room tests + lintDebug + assembleDebug + non-debuggable R8 assembleStaging passed cleanly; physical Android offline Nearby/two-phone SOS, 3+ device multi-hop RF, physical LoRa radio, live MediaPipe NPU .task inference, live Docker Postgres/Redis, Playwright E2E, backup/restore drill execution, and release keystore signing remain external hardware/ops gates)`

---

## 1. Verified Test Baselines (Phases 0–6)

| Suite / Gate | Latest Result | Environment & Command | Evidence |
|---|---|---|---|
| Cloud Backend (`pytest`) | **198 PASSED, 3 SKIPPED** (Redis `test_b1`, PostGIS `test_b3`, Postgres `test_b5` skipped while Docker offline; Alembic SQLite `h3d5e7f9a1b3` roundtrip & `C1–C6` + Phase 1–3 suites passed; `pip-audit`: 0 vulns) | Python 3.14.6, FastAPI + SQLAlchemy (`cd cloud/backend; python -m pytest -q --tb=short -rs`) | `docs/evidence/audit_fix/` |
| Tactical Web UI (`Vitest` + `Vite`) | **41 / 41 PASSED** (8 test files) + `vite build` clean with runtime `/config.json` support; `npm audit`: 0 vulns | Node / Vite 8.4.1 / React 19.3 (`cd cloud/frontend; npm test; npm run build`) | `docs/evidence/audit_fix/FINDINGS.md` |
| Web E2E (Playwright Chromium — prior baseline) | **PASSED** in prior Nov-28 snapshot (`live_sos_latency_sec: 0.445`, zero console/page errors); needs live re-run after Phase 4 changes against running containers | `pytest cloud/frontend/tests/e2e/test_console_playwright.py` | `docs/evidence/admin_panel_2026-11-28/playwright_e2e.txt` |
| Android Unit Tests, Lint & APKs | **479 / 479 PASSED** (`:app`: 258, `:core:mesh`: 138, `:core:data`: 29, `:core:crypto`: 28, `:core:domain`: 26; `0` failed, `0` skipped) + `lintDebug` + `assembleDebug` + `assembleStaging` (R8, non-debuggable) | Gradle 8.14.5 / JDK 21 (`.\gradlew.bat :core:domain:test testDebugUnitTest lintDebug assembleDebug assembleStaging`) | `docs/evidence/audit_fix/FINDINGS.md` |
| Secret & Dependency Scan | **0 real secrets** across tracked files (`pip-audit`: 0 CVEs; `npm audit`: 0 vulns) | Regex scan + `pip_audit` + `npm audit` | `.github/workflows/ci.yml` |

---

## 2. Unverified Hardware / Ops Gates (Require Owner Execution)
- **Live Docker Compose / PostgreSQL+PostGIS / Redis Integration (`test_b1`, `test_b3`, `test_b5` PG roundtrip, `3.3`, `3.11`):** Host Docker daemon & local DB services are offline; execute CI jobs or `docker compose -f docker-compose.prod.yml config -q` + `scripts/backup_postgres.sh` / `restore_postgres.sh` drill on a live Postgres+Redis host.
- **Physical Android Nearby Connections Two-Phone Offline SOS & TalkBack (`3.23`, `3.29`):** `adb` not present and `0` physical devices connected; execute `docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md` and `docs/evidence/offline_maps_2026-11-28/PHYSICAL_DEVICE_CHECKLIST.md` on two physical phones.
- **Multi-Hop (3+ phones), Physical LoRa RF (`3.28`), Live On-Device AI `.task` NPU (`3.21`):** Multi-hop verified only in JVM simulation (`LargeScaleMeshSimTest`); LoRa hardware and `.task` NPU model not attached on host.
- **Production Release Keystore & HTTPS Domain (`5.2`):** Requires `MESHLINK_KEYSTORE_*` (`assembleRelease` now fails closed without keystore unless `-PallowUnsignedRelease`) and Caddy TLS setup per `docs/RELEASE_CHECKLIST.md`.
