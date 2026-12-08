<div align="center">

# Nexus Support
### Offline-First Emergency Mesh Communication & Tactical Incident Coordination

[![CI](https://github.com/deekshudevang/Nexus-Support/actions/workflows/ci.yml/badge.svg)](https://github.com/deekshudevang/Nexus-Support/actions/workflows/ci.yml)
[![Android](https://img.shields.io/badge/Android-API%2026%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Backend](https://img.shields.io/badge/FastAPI-1.0.0-009688?logo=fastapi&logoColor=white)](cloud/backend)
[![Frontend](https://img.shields.io/badge/React-19.3-61DAFB?logo=react&logoColor=black)](cloud/frontend)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

**An academic engineering prototype (3rd-Year Capstone Project) for peer-to-peer emergency distress messaging, encrypted local persistence, and tactical command center coordination.**

</div>

---

> **Engineering Honesty & Status Disclosure:**  
> Nexus Support is an engineering system under active v1.0 beta hardening. Automated JVM unit/Robolectric tests (`:core:domain:test`, `:core:crypto:testDebugUnitTest`, `:core:data:testDebugUnitTest`, `:core:mesh:testDebugUnitTest`, `:app:testDebugUnitTest` — **495 passed**), Android `lintDebug`, `assembleDebug`, non-debuggable R8 `assembleStaging`, backend `pytest` (**205 passed, 3 skipped** — SQLite suites passing cleanly, Postgres/Redis integration tests gated on Docker), and frontend Vitest (**45 passed**) + production Vite build (with runtime `/config.json` support) are verified locally against Alembic head `h3d5e7f9a1b3`. Android push alerts rely on foreground `NearbyService` notifications + `BootCompletedReceiver` tap-to-resume + WorkManager downlink polling (no Firebase SDK / `google-services.json` compiled in the APK; server-side FCM/WebPush fallback lives in `cloud/backend`). However, two-phone over-the-air Nearby Connections mesh testing, 3+ device multi-hop RF testing, physical LoRa radio hardware validation, live Docker PostGIS/Redis runs, live FCM delivery, live Playwright E2E against running containers, and release keystore signing remain external hardware/ops prerequisites. See [docs/LIMITATIONS_AND_FUTURE_WORK.md](docs/LIMITATIONS_AND_FUTURE_WORK.md), [docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md](docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md), and [docs/evidence/offline_maps_2026-11-28/PHYSICAL_DEVICE_CHECKLIST.md](docs/evidence/offline_maps_2026-11-28/PHYSICAL_DEVICE_CHECKLIST.md).

---

## What is Nexus Support?

When municipal power, cellular towers, and internet connections collapse during catastrophic weather or earthquakes, civilians and first responders are cut off. Nexus Support bridges this gap through two operational tiers:

1. **Austere Edge Tier (Mobile Mesh)**: Android devices communicate directly over peer-to-peer wireless links (Google Nearby Connections BLE/Wi-Fi Direct) forming an ad-hoc multi-hop mesh. SOS distress beacons receive highest priority (P10) preemption, while messages are encrypted locally using SQLCipher and in transit using Google Tink AEAD.
2. **Tactical Command Tier (Operations Center)**: When a mobile node reaches cellular, satellite, or local field LAN coverage, it acts as a Gateway. Distress beacons are ingested into a FastAPI backend with PostgreSQL/PostGIS and streamed live to an incident command dashboard with offline tile fallback support.

---

## System Architecture

```text
               +--------------------------------------------+
               |         Austere Field Mesh Network         |
               | (Google Nearby Connections / BLE / P2P)    |
               +--------------------------------------------+
                     |                 |                |
             [Victim Node]      [Relay Node]    [Responder Node]
               (SOS P10)          (Mesh Hop)       (Downlinks)
                     \                 /
                      v               v
                     +------------------+
                     |   Gateway Node   |  (PendingMessageEntity / GatewaySyncWorker)
                     +------------------+
                               |
                   HTTPS POST /api/v1/sync/sos
                   (ECDSA P-256 / Dev X-Gateway-Key)
                               |
                               v
                     +------------------+
                     | FastAPI Backend  |  (PostGIS / Transition State Machine)
                     +------------------+
                               |
                        WebSocket Events
                               |
                               v
                     +------------------+
                     | React Dashboard  |  (TacticalMap.jsx / Offline Tiles)
                     +------------------+
```

For complete architecture diagrams, module ownership, and design decisions, see [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

---

## Repository Guide

| Directory | Subsystem | Key Technologies & Responsibilities |
| :--- | :--- | :--- |
| **`app/`** | Android Application | Jetpack Compose UI, Material 3, ViewModels, `GatewaySyncWorker.kt`, `AssignmentNotificationHelper.kt`, `EmergencyRagServiceImpl.kt`, `AiSafetyGuard.kt`. |
| **`core/mesh/`** | Mesh Network Engine | `MeshRouter.kt` (P10 priority preemption, `SeenMessageCache` LRU+Bloom dedup, TTL hops), `GoogleNearbyClient` (`NearbyRepositoryImpl.kt`), packet serialization. |
| **`core/data/`** | Persistence & Network | Encrypted Room DB v17 (`DatabaseModule.kt` via SQLCipher 4.9.0), `PendingMessageEntity.kt`, `SosPacketDao.kt`, Retrofit API service (`MeshBackendService.kt`). |
| **`core/crypto/`** | Security & Cryptography | Google Tink 1.24.0 AEAD (AES-256-GCM) and ECIES hybrid encryption (`EncryptionService.kt`, `EciesService.kt`), Android Keystore (`ProductionKeyManager.kt`). |
| **`core/domain/`** | Pure Domain Models | Pure Kotlin domain entities (`Incident.kt`, `Node.kt`, `Responder.kt`, `Message.kt`), zero Android dependencies. |
| **`cloud/backend/`** | Cloud Backend API | FastAPI service, PostgreSQL 16 + PostGIS 3.4 spatial queries, Alembic migrations (head `h3d5e7f9a1b3`), WebSocket event hub. |
| **`cloud/frontend/`** | Command Center UI | React 19.3, Vite 8, React-Leaflet (`TacticalMap.jsx`), sound alerts, offline tile fallback (`docs/OFFLINE_TILES_GUIDE.md`). |
| **`docs/`** | Technical Documentation | System architecture, security threat models, testing guides, limitations, and examiner Viva Q&A. |
| **`scripts/`** | Operations & Automation | `seed_demo.py`, `demo_flow.md` walkthrough, legacy SQLite-to-PG migration CLI (`import_sqlite_to_pg.py`). |

---

## Getting Started

### 1. Prerequisites
- **Android**: Android Studio Hedgehog+, JDK 21 (`JAVA_HOME`), Android SDK API 26+ (Compile/Target SDK 36).
- **Backend**: Python 3.12+, PostgreSQL 16 with PostGIS 3.4 extension (or Docker).
- **Frontend**: Node.js 22+ and npm.

---

### 2. Cloud Backend Setup

```bash
cd cloud/backend

# Create and activate virtual environment
python -m venv .venv
# On Windows PowerShell:
.venv\Scripts\Activate.ps1
# On Linux/macOS:
source .venv/bin/activate

# Install dependencies
pip install --upgrade pip
pip install -r requirements.txt

# Run database migrations
alembic upgrade head

# Start local server
python main.py
# Server runs on http://localhost:8000
```

Verify backend health:
```bash
curl -s http://localhost:8000/health
# Returns: {"status":"ok","version":"1.0.0","database_connected":true,"migration_head":"h3d5e7f9a1b3",...}
```

**Environment Variables (`cloud/backend/.env`):**
| Variable | Default / Development | Production Requirement |
| :--- | :--- | :--- |
| `ENVIRONMENT` | `development` | Set to `production` |
| `DATABASE_URL` | `postgresql://meshlink_user:meshlink_pass@localhost:5432/meshlink_db` | High-availability PostgreSQL URL with PostGIS |
| `GATEWAY_API_KEYS` | `meshlink_gw_dev_secret` | High-entropy secrets. Default dev key is **strictly rejected** in production. |
| `JWT_SECRET` | Development secret | 256-bit cryptographic secret |

---

### 3. Tactical Command Center Dashboard Setup

```bash
cd cloud/frontend

# Install dependencies
npm install

# Run Vitest test suite
npm run test

# Build production bundle (requires explicit VITE_API_URL and VITE_WS_URL)
VITE_API_URL=https://api.example.com VITE_WS_URL=wss://api.example.com npm run build

# Start local development server
npm run dev
# Dashboard runs on http://localhost:5173
```

**Offline Disaster Mapping (`cloud/frontend/.env.local`):**
```env
# Optional: point to local offline XYZ tile HTTP server (see docs/OFFLINE_TILES_GUIDE.md)
VITE_LOCAL_TILE_URL=http://localhost:8080/{z}/{x}/{y}.png
```

---

### 4. Android Mobile Application Setup

```bash
# Clone and enter repo
git clone https://github.com/deekshudevang/Nexus-Support.git
cd Nexus-Support

# Optional: configure production gateway key in local.properties
echo "MESHLINK_GATEWAY_KEY=meshlink_gw_dev_secret" >> local.properties

# Build debug APK
# On Windows:
.\gradlew.bat assembleDebug
# On Linux/macOS:
./gradlew assembleDebug

# Output APK located at: app/build/outputs/apk/debug/app-debug.apk
```

---

### 5. Running with Docker Compose

To launch the full cloud stack (PostgreSQL + PostGIS, Backend, Frontend) with a single command:
```bash
docker compose up --build -d
```
- Frontend Command Console: `http://localhost:5173` (Nginx Docker port & Vite dev default)
- Backend API & Swagger: `http://localhost:8000/docs`
- Health Endpoint: `http://localhost:8000/health`

---

## Live Demonstration Walkthrough

To execute a complete end-to-end incident coordination walkthrough:
1. **5-Minute Live Demo Script**: Follow [scripts/DEMO_5_MIN.md](scripts/DEMO_5_MIN.md) (or [scripts/demo_flow.md](scripts/demo_flow.md) for cURL steps).
2. **Database Seeding**: Run `python scripts/seed_demo.py` to seed `org-nexus-demo`, admin `demo_admin`, dispatcher `demo_dispatcher` (`DemoPass123!`), devices, and responders.
3. **Automated Integration Test**: Run `python -m pytest cloud/backend/test_pg_p33_demo_flow_integration.py -v` to verify the flow programmatically.

---

## Verification & Quality Gates

```bash
# 1. Backend tests (205 passed, 3 Docker-gated skipped)
python -m pytest cloud/backend -q

# 2. Frontend tests & production build (45 passed; runtime /config.json or VITE_API_URL/VITE_WS_URL)
npm --prefix cloud/frontend test
npm --prefix cloud/frontend run build

# 3. Android unit tests, lint, debug APK, and R8 staging APK (495 tests)
.\gradlew.bat :core:domain:test testDebugUnitTest lintDebug assembleDebug assembleStaging
```

---

## Project Documentation Index

- [Operational Runbook](docs/runbook.md) — Deployment, backup/restore, and recovery procedures.
- [System Architecture](docs/ARCHITECTURE.md) — System topology, component ownership, data flows, and design decisions.
- [Security Policy & Threat Model](docs/SECURITY.md) — STRIDE threat model, safety invariants, trust boundaries, and known gaps.
- [Limitations & Future Work](docs/LIMITATIONS_AND_FUTURE_WORK.md) — Honest prototype boundaries and roadmap.
- [Evidence Index](docs/EVIDENCE_INDEX.md) — Test logs, Playwright screenshots, and physical-device checklists.
- [Release Checklist](docs/RELEASE_CHECKLIST.md) — Keystore env vars, production `.env`, HTTPS/Caddy, and migrations.
- [Archive Index](docs/archive/INDEX.md) — Historical milestone audits and phase reports.

---

## License

MIT License — see [LICENSE](LICENSE).
