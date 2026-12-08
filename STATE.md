# STATE.md — Nexus Support System State

**Phase:** PHASE 1 (Ready for Task 1.5a — Before Task 1 Cleanup Complete)  
**Branch:** `m3-15-to-m3-24-production`  
**Baseline Commit (pre-Phase 0 docs):** `c367b65` (`Phase 0 baseline`: `1ccb65c`)  
**Roadmap:** `.gsd/ROADMAP.md` | **Spec:** `.gsd/SPEC.md` | **Gap Report:** `docs/evidence/v1_0_beta_gap_report.md`  
**Classification:** `HOLD FOR PHASE 1–9 LAUNCH GATES (495 Android Debug/Domain unit tests + 264 Staging + 264 Release unit tests + lintDebug + R8 assembleStaging pass; 205 backend pytest pass with 3 Docker-gated skips; 45 frontend Vitest + Vite prod build pass; launch blockers queued in Phase 1: 1.5a -> 1.5b -> 1.1 -> 1.3 -> 1.4 -> 1.2)`

---

## 1. Verified Pre-Phase 1 / Phase 0 Test Baselines (2026-12-08)

| Suite / Gate | Exact Executed Result | Command | Evidence & Level |
|---|---|---|---|
| Android Debug + Domain JVM Unit, Lint & Staging R8 APK | **495 PASSED, 0 FAILED, 0 SKIPPED** (`:app`: 264, `:core:mesh`: 144, `:core:data`: 31, `:core:crypto`: 30, `:core:domain`: 26) + `lintDebug` + non-debuggable R8 `assembleStaging`; `:app:testDebugUnitTest` **5/5 consecutive runs PASSED** at default workers | `.\gradlew.bat :app:cleanTestDebugUnitTest :app:testDebugUnitTest --no-daemon --console=plain` (5x) & `lintDebug assembleStaging` | **L1 / L0** — `docs/evidence/v1_0_beta_baseline_2026-12-08.md` |
| Android Staging & Release JVM Unit Tests | **264 / 264 PASSED** in `:app:testStagingUnitTest` (`0 failed, 0 skipped`) & **264 / 264 PASSED** in `:app:testReleaseUnitTest` (`0 failed, 0 skipped`) | `.\gradlew.bat :app:cleanTestStagingUnitTest :app:testStagingUnitTest :app:cleanTestReleaseUnitTest :app:testReleaseUnitTest -PallowUnsignedRelease --no-daemon --console=plain` | **L1** — XML test reports under `app/build/test-results/` |
| Cloud Backend (`pytest`) | **205 PASSED, 3 SKIPPED, 3 warnings** in `281.03s` (Redis `test_b1:74`, PostGIS `test_b3:35`, Postgres `test_b5:99` skipped while local services offline) | `python -c "import os, sys, pytest; os.chdir('cloud/backend'); sys.exit(pytest.main(['-q', '--tb=short', '-rs']))"` | **L1 / L2 (SQLite)** — `docs/evidence/v1_0_beta_baseline_2026-12-08.md` |
| Web Console (`Vitest` + `Vite`) | **10 files, 45 / 45 PASSED** (`5.38s`) + production `vite build` (`1.24s`; `index.js` chunk `509.18 kB > 500 kB` warning; fail-closed without env confirmed) | `npm --prefix cloud/frontend test -- --run` & `npm --prefix cloud/frontend run build` | **L1 / L0** — `docs/evidence/v1_0_beta_baseline_2026-12-08.md` |

---

## 2. Unverified Hardware / Ops Gates (Require Live Infra or Owner L4 Execution)
- **Live Docker Compose / PostgreSQL+PostGIS / Redis Integration (`test_b1`, `test_b3`, `test_b5` PG roundtrip, `3.3`, `3.11`):** Host Docker daemon & local DB services are offline; execute CI jobs or `docker compose -f docker-compose.prod.yml config -q` + `scripts/backup_postgres.sh` / `restore_postgres.sh` drill on a live Postgres+Redis host.
- **Physical Android Nearby Connections Two-Phone Offline SOS & TalkBack (`3.23`, `3.29`):** `adb` not present and `0` physical devices connected; execute `docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md` and `docs/evidence/offline_maps_2026-11-28/PHYSICAL_DEVICE_CHECKLIST.md` on two physical phones.
- **Multi-Hop (3+ phones), Physical LoRa RF (`3.28`), Live On-Device AI `.task` NPU (`3.21`):** Multi-hop verified only in JVM simulation (`LargeScaleMeshSimTest`); LoRa hardware and `.task` NPU model not attached on host.
- **Production Release Keystore & HTTPS Domain (`5.2`):** Requires `MESHLINK_KEYSTORE_*` (`assembleRelease` now fails closed without keystore unless `-PallowUnsignedRelease`) and Caddy TLS setup per `docs/RELEASE_CHECKLIST.md`.
