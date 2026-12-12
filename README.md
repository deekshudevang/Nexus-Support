<div align="center">

# Nexus Support
### Offline-First Emergency Mesh Communication & Tactical Incident Coordination

[![CI](https://github.com/deekshudevang/Nexus-Support/actions/workflows/ci.yml/badge.svg)](https://github.com/deekshudevang/Nexus-Support/actions/workflows/ci.yml)
[![Android](https://img.shields.io/badge/Android-com.nexussupport.app%20(API%2026%2B)-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Backend](https://img.shields.io/badge/FastAPI-1.0.0-009688?logo=fastapi&logoColor=white)](cloud/backend)
[![Frontend](https://img.shields.io/badge/React%20%2B%20TypeScript-19.3-61DAFB?logo=react&logoColor=black)](cloud/frontend)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

</div>

> **Important Safety Notice:** Nexus Support (`com.nexussupport.app`) is an offline peer-to-peer communication supplement for disaster response and emergency coordination. **It supplements and does not replace `112`, `911`, or local emergency dispatch services.** Always dial your local emergency number whenever cellular or landline service is available.

---

## Overview

When municipal power and cellular networks fail during earthquakes, floods, or severe storms, Nexus Support keeps field teams and civilians connected across two tiers:

1. **Field Mesh App (Android — `com.nexussupport.app`)**
   - Multi-hop peer-to-peer messaging and P10-preempted SOS distress beacons over **Google Nearby Connections (BLE / Wi-Fi Direct)** and BLE SOS beacon advertising, with a `MeshtasticTransport` interface for serial/BLE LoRa transceivers.
   - **Accidental-trigger-protected SOS triggers** from the main SOS screen, lock screen (`LockScreenSosActivity`), Quick Settings tile (`SosQuickTileService`), and configurable hardware-key gesture with cancel countdown window plus battery-aware `SOS_ONLY` mode.
   - **Transparent multi-stage delivery tracking** (`LOCAL_QUEUED` -> `HOP_ACK` -> `GATEWAY_ACK` -> `RESPONDER_ACK`) backed by encrypted Room storage (SQLCipher, schema v18).
   - **End-to-end encryption & explicit trust boundaries** via Google Tink (AES-256-GCM / ECIES), Android Keystore hardware-backed keys, compact Protobuf v2 wire packets (with v1 JSON backward compatibility), and QR / 6-digit SAS verification that visibly flags any unverified peer's traffic (`UNVERIFIED PEER`).
   - **Offline-first field utilities**: 7-locale Jetpack Compose UI (`en`, `hi`, `kn`, `ta`, `te`, `bn`, `mr`), offline Mapsforge vector/raster map rendering, and optional on-device emergency guide lookup / MediaPipe LiteRT-LM assistant.

2. **Cloud Gateway & Tactical Command Console (`cloud/`)**
   - **FastAPI Backend (`cloud/backend`)** with PostgreSQL 16 + PostGIS 3.4 spatial queries, Alembic migrations, Redis-backed single-use WebSocket tickets and multi-worker pub/sub fanout, fail-closed staging/production startup guards, `/api/v1/app/version` update checks, OpenTelemetry tracing, and Prometheus SLO `/metrics`.
   - **React + TypeScript Command Console (`cloud/frontend`)** with 7-locale UI (`react-i18next`), live WebSocket incident stream, React-Leaflet map with offline local tile URL support, PWA app-shell Service Worker, cached snapshot recovery with stale-data banner, shift handover/SITREP export, and role-based access control (`viewer` / `dispatcher` / `commander` / `admin`).
   - **Standards Interop (`cloud/cot-bridge`, `/api/v1/interop/cap`)**: XSD-validated OASIS CAP 1.2 XML import/export and an isolated optional Cursor-on-Target (`CoT 2.0`) bridge container (off by default behind Compose `--profile interop`).

```text
  [Victim / Field Phone] --- (Nearby BLE/Wi-Fi P2P / BLE Beacon) ---> [Relay Phone]
            |                                                               |
            +-------------------> [Gateway Phone (with signal)] <-----------+
                                           |
                              HTTPS (SPKI-Pinned + ECDSA / Gateway Key)
                                           v
                              +-------------------------+
                              | FastAPI Backend         | <---> Redis (WS tickets, pub/sub)
                              | PostgreSQL 16 + PostGIS | <---> CoT Bridge (optional profile)
                              +-------------------------+
                                           | WSS Live Stream / CAP 1.2
                                           v
                              [Command Console (React PWA)]
```

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for detailed module boundaries and protocol diagrams.

---

## Operator Deployment (Docker Compose)

### 1. Local / Lab Stack
Copy and review environment defaults in [.env.example](.env.example), then launch PostgreSQL + PostGIS, Redis, FastAPI Backend, Map Generator, and the Web Command Console:

```bash
docker compose up --build -d
```

- Command Console: `http://localhost:5173`
- Backend Health & Readiness: `http://localhost:8000/health` and `http://localhost:8000/readyz`
- Optional monitoring stack (Prometheus + Grafana SLO dashboards in `ops/`):
  ```bash
  GRAFANA_ADMIN_PASSWORD="<strong-password>" docker compose --profile monitoring up -d
  ```
- Optional ATAK / CoT 2.0 interop bridge:
  ```bash
  COT_BRIDGE_ENABLED=true docker compose --profile interop up -d cot-bridge
  ```

### 2. Production Stack
Use [docker-compose.prod.yml](docker-compose.prod.yml) and [.env.production.example](.env.production.example). Production mode (`ENVIRONMENT=production` or `staging`) **fails closed at startup** on placeholder secrets (`GATEWAY_API_KEYS`, `OPERATOR_TOKENS`, `JWT_SECRET`), empty/wildcard `CORS_ORIGINS`, or unreachable Redis/Postgres.

1. Follow [docs/RELEASE_CHECKLIST.md](docs/RELEASE_CHECKLIST.md) to configure HTTPS/WSS (`cloud/Caddyfile`), real SPKI pins via `scripts/compute_spki_pin.sh`, and release signing secrets.
2. Run database migrations before serving traffic:
   ```bash
   alembic upgrade head
   ```
3. Bootstrap an initial administrator via CLI:
   ```bash
   python -m app.cli create-admin --username <admin> --role admin
   ```
4. Configure scheduled PostgreSQL backups (`scripts/backup_postgres.sh` / `scripts/restore_postgres.sh`) and alert runbooks (`docs/runbook.md`).

---

## Developer Quick Start

### Prerequisites
- **Android**: Android Studio + JDK 21 (`JAVA_HOME`), Android SDK API 26+ (Compile/Target SDK 36)
- **Backend**: Python 3.12+, PostgreSQL 16 + PostGIS 3.4, Redis 7.4 (or Docker)
- **Frontend**: Node.js 22+ and npm

### Android App (`com.nexussupport.app`)
```bash
# Build debug APK (uses dev TLS/localhost allowances in debug buildType only)
./gradlew assembleDebug        # Windows: .\gradlew.bat assembleDebug

# Unit tests, Compose string lint, ktlint, detekt, Kover, and Android lint
./gradlew verifyComposeStringsLint ktlintCheck detekt testDebugUnitTest :core:domain:test koverVerifyDebug lintDebug

# Staging / Release APK or Play AAB (signed release builds fail closed without real keystore + SPKI pins)
./gradlew :app:bundleRelease -PallowUnsignedRelease
```

### Cloud Backend (`cloud/backend`)
```bash
cd cloud/backend
python -m venv .venv
source .venv/bin/activate      # Windows: .venv\Scripts\Activate.ps1
pip install --require-hashes -r requirements.lock.txt -r requirements-dev.lock.txt
alembic upgrade head
python main.py
```

### Web Command Console (`cloud/frontend`)
```bash
cd cloud/frontend
npm ci
npm test
npm run typecheck
npm run lint
VITE_API_URL=https://api.example.com VITE_WS_URL=wss://api.example.com npm run build
```

---

## Honest Limitations & Current Release Boundaries

1. **Emergency Supplement Only:** Nexus Support cannot initiate `112`/`911` voice calls or guarantee delivery when all mesh relays and gateways lack connectivity.
2. **Physical Hardware & RF Field Validation Pending (`L4`):** Automated JVM/Robolectric tests, R8 builds, Compose/PostGIS/Redis integration tests, Playwright E2E, and perf-budget APK packaging pass in software/CI (`STATE.md`), **but physical multi-device Android over-the-air Nearby mesh (`docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md`: `NOT TESTED`), 3+ phone multi-hop (`docs/testing/MULTI_HOP_CHECKLIST.md`: `NOT RUN`), physical LoRa/Meshtastic radio tests (`docs/testing/LORA_HARDWARE_CHECKLIST.md`: `NOT RUN`), and on-device Macrobenchmark runs remain unexecuted until field hardware verification.**
3. **Non-English Copy Draft Status:** All 7 locales (`614` keys) compile with strict string/placeholder lint parity, while the `142` non-English emergency strings (`hi`, `kn`, `ta`, `te`, `bn`, `mr`) remain marked `DRAFT` in [docs/TRANSLATION_STATUS.md](docs/TRANSLATION_STATUS.md) pending native-speaker emergency-domain sign-off.
4. **Release Infrastructure Secrets Required:** Production release builds intentionally refuse to compile/upload without real certificate SPKI pins (`MESHLINK_TLS_PIN_PRIMARY`, `MESHLINK_TLS_PIN_BACKUP`), upload keystore credentials, and Play Console API credentials.
5. **Offline Web Map Tiles:** Offline dashboard mapping requires hosting pre-rendered XYZ tiles (`VITE_LOCAL_TILE_URL`, see [docs/OFFLINE_TILES_GUIDE.md](docs/OFFLINE_TILES_GUIDE.md)); browser-side `.mbtiles` parsing is not bundled.

See [docs/LIMITATIONS_AND_FUTURE_WORK.md](docs/LIMITATIONS_AND_FUTURE_WORK.md) for the complete technical breakdown.

---

## Repository Structure & Documentation Index

| Path / Doc | Purpose |
| :--- | :--- |
| `app/`, `core/` | Android client (`com.nexussupport.app`): UI, Nearby/BLE/LoRa mesh, Tink E2EE, SQLCipher Room storage |
| `benchmark/`, `perf/` | Jetpack Macrobenchmark & startup/frame/RSS budgets (`docs/PERFORMANCE_BUDGETS.md`) |
| `cloud/backend/`, `cloud/cot-bridge/` | FastAPI + PostGIS/Redis backend, CAP 1.2 interop, and optional CoT 2.0 bridge |
| `cloud/frontend/`, `ops/` | TypeScript React PWA Command Console, Prometheus/SLO alerts, Grafana dashboards |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | System topology, protocol stack, and ADR index |
| [docs/SECURITY.md](docs/SECURITY.md) | Threat model, E2EE / SAS trust boundaries, and security controls |
| [docs/runbook.md](docs/runbook.md) | Deployment, backup/restore DR drill, alert runbooks, and operations |
| [docs/CAPACITY_AND_SLOS.md](docs/CAPACITY_AND_SLOS.md) | Measured load/soak baselines and Prometheus SLO targets |
| [docs/PLAY_STORE_READINESS.md](docs/PLAY_STORE_READINESS.md) | Google Play `targetSdk 36` FGS, Data Safety, and emergency compliance |
| [docs/RELEASE_CHECKLIST.md](docs/RELEASE_CHECKLIST.md) | Fail-closed signing, TLS SPKI pinning, staged tracks, and [rollback procedure](docs/ROLLBACK_PROCEDURE.md) |
| [docs/TRANSLATION_STATUS.md](docs/TRANSLATION_STATUS.md) | Localization coverage and native-speaker `DRAFT` review tracking |
| [docs/archive/INDEX.md](docs/archive/INDEX.md) | Archived academic paper, capstone report, dataset utilities, and pre-launch milestone logs |

---

## License

MIT License — see [LICENSE](LICENSE).
