# Phase 0 Baseline & Tooling Record

- **Recorded:** 2026-12-03T12:16+05:30
- **Branch / Commit:** `m3-15-to-m3-24-production` @ `e9737ed7c61dfcbd24a360f577fbfefeda18673b`
- **OS:** Windows 11 (`x64`)

## Tooling Inventory & Usage Log

| Category | Tool / Skill / Server | Status | One-Line Purpose | Phase Used |
| :--- | :--- | :--- | :--- | :--- |
| **Methodology / Rules** | `gravitas`, `gravitas-security`, `gravitas-python`, `gravitas-typescript` | Active | TDD-first discipline, invariant enforcement, evidence-backed claims | Phase 0+ |
| **Methodology / Rules** | `ponytail` | Active | Reuse-ladder minimal surgical diffs without bloat | Phase 0+ |
| **IDE / Built-in Tools** | `read_file`, `write_file`, `edit_file`, `run_command`, `ask_question`, `update_steps`, `update_focus` | Active | File I/O, bounded shell execution, live progress checklist | Phase 0 |
| **MCP Servers** | `github-mcp-server`, `ecc_ecc-memory`, `shadcn`, `stitch`, `StitchMCP` | Available (Lazy) | GitHub operations, ECC memory, UI component/design generation | Not invoked in Phase 0 |
| **Android Build / Test** | `.\gradlew.bat` (Gradle `8.14.5`, JDK `21.0.12.1`), Android SDK (`C:\Users\deeks\AppData\Local\Android\Sdk`) | Available | Kotlin/Robolectric JVM unit tests, Android Lint, Debug APK assembly | Phase 0 |
| **Backend Test & Audit** | `python -m pytest` (`9.1.1`, Python `3.14.6`), `python -m pip_audit` (`2.10.1`) | Available | Backend API/migration pytest suite & dependency CVE scan | Phase 0 |
| **Frontend Test & Build** | Node `node.exe`, `npm`, Vitest (`5.1.2`), Vite (`8.4.1`) | Available (`npx` stub shadowed on `C:\WINDOWS\system32\npx`) | Vitest unit tests, production bundle build, `npm audit` | Phase 0 |
| **Docker / Containers** | Docker Desktop (`docker.exe`) | Installed, Daemon Offline | Required for live Postgres+PostGIS, Redis, and Compose bring-up | Deferred (`needs environment`) |
| **Physical Hardware** | `adb`, attached Android phones, LoRa hardware | Missing (`adb` not on PATH, `0` phones) | Required for hardware Nearby RF & two-phone SOS verification | Deferred (`UNVERIFIED`) |
| **Missing CLI Linters** | `gitleaks`, `ruff`, `trivy`, `gh`, `rg` | Missing (`MISSING` on PATH) | Substituted PowerShell `Select-String` + Python regex git-tree secret scan | Phase 0 |

## Baseline Execution Results

| Tier | Command Run | Real Result | Audit Count Correction |
| :--- | :--- | :--- | :--- |
| **Backend (`cloud/backend`)** | `cd cloud\backend; python -m pytest -q --tb=short -rs` | **173 passed, 3 skipped, 2 warnings** (`168.12s`). Skipped: `test_b1_redis_multiworker.py:74`, `test_b3_postgis_spatial.py:35`, `test_b5_migrations.py:98` (local Redis/Postgres offline). | Confirmed clean baseline before Phase 0 repro tests |
| **Backend Deps (`pip-audit`)** | `python -m pip_audit -r requirements.lock` | **0 known vulnerabilities** in `requirements.lock` (`No known vulnerabilities found`; global env packages reported 51 CVEs in 5 non-lock packages e.g. `pillow`, `ecdsa`). | `pip-audit` available via `python -m pip_audit` |
| **Frontend (`cloud/frontend`)** | `npm ci` -> failed (`EPERM` on locked `lightningcss.win32-x64-msvc.node`); restored with `npm install`, then `npm test` (`vitest run`) | **34 passed, 0 failed** across `6` test files (`4.59s`); `npm audit`: **0 vulnerabilities**. Note: bare `npx` resolves to empty `C:\WINDOWS\system32\npx` ahead of PATH; use `npm test` / `npx.cmd`. | Confirms audit's `34` frontend tests |
| **Android (`:app`, `:core:*`)** | `.\gradlew.bat :core:domain:test testDebugUnitTest lintDebug assembleDebug --console=plain` | **BUILD SUCCESSFUL (`9s`)**. Exact JUnit XML: **474 tests, 0 failures, 0 errors, 0 skipped** (`app-debug`: `254`, `core-mesh-debug`: `137`, `core-data-debug`: `29`, `core-crypto-debug`: `28`, `core-domain`: `26`). Debug APK: `203,166,598` bytes. | Corrects Nov-28 audit's `435` count -> actually **474** JVM/Robolectric tests |
| **Secret Scan** | Python regex scan over all `854` tracked `git ls-files` | **0 real secrets committed** (`1` benign doc example hit in `docs/SECURITY.md`). Untracked `local.properties` holds a local Google Maps key (gitignored). | `gitleaks` missing; Python regex used |

## Phase 0 Reproduction Run (`test_audit_phase0_repro.py`)

Command: `cd cloud\backend; python -m pytest test_audit_phase0_repro.py -v --tb=short`
Result: **6 failed in 19.89s** — all **6 Critical vulnerabilities (C1..C6)** empirically reproduced against the unpatched codebase:
1. `C1` FAILED: `viewer` logging in via `POST /api/auth/token` escalated to `role=commander` at `/api/v1/auth/me`.
2. `C2` FAILED: `dispatcher` calling `POST /api/auth/register` with `role=admin` received `200 OK` instead of `403`.
3. `C3` FAILED: static `OPERATOR_TOKEN` + `X-Organization-Id: org-victim-ea3af6` created incident under `org-victim-ea3af6` instead of `org-default`.
4. `C4` FAILED: revoked JWT (after `/api/v1/auth/logout`) still returned `200 OK` on `GET /api/sos`.
5. `C5` FAILED: Org B `POST /api/v1/sync/sos` with Org A's `uuid` overwrote Org A's SOS row (`OVERWRITTEN BY ORG B`).
6. `C6` FAILED: logged-out JWT (`token_version` bumped) still authorized `POST /api/v1/devices/enroll` key rotation (`200 OK` instead of `401`).
