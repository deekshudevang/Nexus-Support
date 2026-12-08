# Nexus Support v1.0 Beta — Phase 0 Baseline Evidence (2026-12-08)

**Baseline Commit:** `c367b65` (`m3-15-to-m3-24-production` / `master`)
**Audit Scope:** Verification of existing test suites, builds, and code inspection only (zero feature code modified).
**Host Environment:** Windows, JDK 21 (Gradle 8.14.5), Python 3.14.6, Node.js / Vite 8.4.1 / Vitest 5.1.2. Docker Postgres+PostGIS and Redis offline locally.

---

## 1. Executed Test & Build Suites

| Suite / Command | Exact Command Executed | Result | Evidence Level | Notes |
|---|---|---|---|---|
| **Android JVM Unit, Lint & Staging R8 Build** | `.\gradlew.bat :core:domain:test testDebugUnitTest lintDebug assembleStaging --no-daemon --console=plain` | **PASSED** (`BUILD SUCCESSFUL` in `3m 46s`, 385 tasks) | **L1** (JVM + Robolectric), **L0** (`lintDebug`, R8 `assembleStaging`) | **493 passed, 0 failed, 0 skipped** across executed Debug + Domain suites (`:app:testDebugUnitTest` 262, `:core:mesh:testDebugUnitTest` 144, `:core:data:testDebugUnitTest` 31, `:core:crypto:testDebugUnitTest` 30, `:core:domain:test` 26). *(Note: un-run stale XMLs exist in `app/build/test-results/testReleaseUnitTest` and `testStagingUnitTest` from an older run showing 5 failures each; those variants were not part of this command.)* |
| **Backend Pytest Suite** | `python -c "import os, sys, pytest; os.chdir('cloud/backend'); sys.exit(pytest.main(['-q', '--tb=short', '-rs']))"` | **205 passed, 3 skipped, 3 warnings** in `281.03s` | **L1 / L2** (FastAPI TestClient + local SQLite) | Exact skips: `test_b1_redis_multiworker.py:74` (Redis offline at `127.0.0.1:6379/15`), `test_b3_postgis_spatial.py:35` (Postgres+PostGIS offline), `test_b5_migrations.py:99` (Postgres offline). |
| **Frontend Unit Tests (Vitest)** | `npm --prefix cloud/frontend test -- --run` | **10 files, 45 passed, 0 failed** in `5.38s` | **L1** (jsdom + Testing Library) | All suites green. |
| **Frontend Production Build (Fail-Closed Default)** | `npm --prefix cloud/frontend run build` | **Aborted (expected fail-closed)** | **L0** | Rejected missing `VITE_API_URL` / `VITE_WS_URL` via `enforceProductionEnvPlugin` in `cloud/frontend/vite.config.js`. |
| **Frontend Production Build (With Prod Env)** | `VITE_API_URL=https://dispatch.meshlink.example`, `VITE_WS_URL=wss://dispatch.meshlink.example`, `npm --prefix cloud/frontend run build` | **PASSED** (`dist/` built in `1.24s`) | **L0** | Bundle `dist/assets/index-rbToppnO.js` is `509.18 kB` (`> 500 kB` Vite chunk-size warning). |

---

## 2. Unverified / External Gates (Not Run in Phase 0 Host Audit)
- Live Docker Compose Postgres+PostGIS & Redis integration (`test_b1`, `test_b3`, `test_b5` live Postgres roundtrip) — **needs container/service environment**.
- Live Playwright Web E2E against running Compose stack — **needs container/browser environment**.
- Physical 2-device / multi-hop / LoRa RF / TalkBack / Macrobenchmark hardware validation — **L4/L5 requires physical devices & radios (never fabricated)**.
