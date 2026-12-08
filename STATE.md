# STATE.md — Nexus Support System State

**Phase:** PHASE 0 — Baseline & v1.0 Beta Launch Audit COMPLETE (Awaiting `"go"` for Phase 1)  
**Branch:** `m3-15-to-m3-24-production`  
**Baseline Commit (pre-Phase 0 docs):** `c367b65`  
**Roadmap:** `.gsd/ROADMAP.md` | **Gap Report:** `docs/evidence/v1_0_beta_gap_report.md`  
**Classification:** `HOLD FOR PHASE 1–9 LAUNCH GATES (493 Android Debug/Domain unit tests + lintDebug + R8 assembleStaging pass; 205 backend pytest pass with 3 Docker-gated skips; 45 frontend Vitest + Vite prod build pass; launch blockers confirmed in optional SAS peer verification UX, unpinned requirements.txt / pytest in prod requirements.lock, missing CycloneDX SBOM & release provenance, staging/non-dev startup secret validation, ACK stage UI conflation, missing parser fuzz tests, and localization/a11y coverage)`

---

## 1. Verified Phase 0 Test Baselines (2026-12-08 @ `c367b65`)

| Suite / Gate | Exact Executed Result | Command | Evidence & Level |
|---|---|---|---|
| Android JVM Unit, Lint & Staging R8 APK | **493 PASSED, 0 FAILED, 0 SKIPPED** (`:app`: 262, `:core:mesh`: 144, `:core:data`: 31, `:core:crypto`: 30, `:core:domain`: 26) + `lintDebug` + non-debuggable R8 `assembleStaging` (`BUILD SUCCESSFUL` in `3m 46s`) | `.\gradlew.bat :core:domain:test testDebugUnitTest lintDebug assembleStaging --no-daemon --console=plain` | **L1 / L0** — `docs/evidence/v1_0_beta_baseline_2026-12-08.md` |
| Cloud Backend (`pytest`) | **205 PASSED, 3 SKIPPED, 3 warnings** in `281.03s` (Redis `test_b1:74`, PostGIS `test_b3:35`, Postgres `test_b5:99` skipped while local services offline) | `python -c "import os, sys, pytest; os.chdir('cloud/backend'); sys.exit(pytest.main(['-q', '--tb=short', '-rs']))"` | **L1 / L2 (SQLite)** — `docs/evidence/v1_0_beta_baseline_2026-12-08.md` |
| Web Console (`Vitest` + `Vite`) | **10 files, 45 / 45 PASSED** (`5.38s`) + production `vite build` (`1.24s`; `index.js` chunk `509.18 kB > 500 kB` warning; fail-closed without env confirmed) | `npm --prefix cloud/frontend test -- --run` & `npm --prefix cloud/frontend run build` | **L1 / L0** — `docs/evidence/v1_0_beta_baseline_2026-12-08.md` |

---

## 2. Unverified Hardware / Ops Gates (Require Live Infra or Owner L4 Execution)
- **Live Docker Compose / PostgreSQL+PostGIS / Redis Integration (`test_b1`, `test_b3`, `test_b5` PG roundtrip, `3.3`, `3.11`):** Host Docker daemon & local DB services are offline; execute CI jobs or `docker compose -f docker-compose.prod.yml config -q` + `scripts/backup_postgres.sh` / `restore_postgres.sh` drill on a live Postgres+Redis host.
- **Physical Android Nearby Connections Two-Phone Offline SOS & TalkBack (`3.23`, `3.29`):** `adb` not present and `0` physical devices connected; execute `docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md` and `docs/evidence/offline_maps_2026-11-28/PHYSICAL_DEVICE_CHECKLIST.md` on two physical phones.
- **Multi-Hop (3+ phones), Physical LoRa RF (`3.28`), Live On-Device AI `.task` NPU (`3.21`):** Multi-hop verified only in JVM simulation (`LargeScaleMeshSimTest`); LoRa hardware and `.task` NPU model not attached on host.
- **Production Release Keystore & HTTPS Domain (`5.2`):** Requires `MESHLINK_KEYSTORE_*` (`assembleRelease` now fails closed without keystore unless `-PallowUnsignedRelease`) and Caddy TLS setup per `docs/RELEASE_CHECKLIST.md`.
