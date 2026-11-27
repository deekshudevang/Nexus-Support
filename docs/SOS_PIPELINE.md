# NEXUS-SUPPORT END-TO-END SOS PIPELINE ARCHITECTURE & AUDIT

**Branch:** `feature/sos-pipeline-and-ux-v3`  
**Audit Date:** 2026-11-25  
**Scope:** End-to-end trace from mobile SOS trigger (tap/hold + TalkBack) through mesh transport, Android gateway uplink, cloud ingestion, WebSocket/outbox broadcast, Web Command Center, Android Admin Overview, and bidirectional ACK / cancel propagation.

---

## 1. End-to-End Pipeline Diagram (As Audited -> Target v3)

```text
[Sender Device (Android)]
  ├── Trigger: SosScreen.kt (Hold >500ms / v3 Tap-Confirm & Hold Ring + TalkBack)
  ├── SosViewModel.kt -> priority P10 (severity=10, stable uuid)
  ├── Room SQLCipher:
  │     ├── sos_packets (SosPacketDao: PENDING -> QUEUED_OFFLINE -> RELAYED -> REACHED_GATEWAY -> RECEIVED_BY_COMMAND -> ACKNOWLEDGED / CANCELLED)
  │     └── pending_messages (PendingMessageDao: 48h durable outbox)
  ├── Foreground Service + BootReceiver + Partial WakeLock (NearbyService.kt)
  │
  ├── [Transport Fan-Out]
  │     ├── Nearby Connections (MeshRouter.kt: ECDSA-signed payload, hopCount=0, maxHops=10)
  │     ├── Meshtastic BLE GATT (MeshtasticTransport.kt: TO_RADIO_UUID, hopLimit<=7)
  │     └── BLE Emergency Beacon (SosBeaconAdvertiser.kt: 18/19-byte manufacturer payload, CRC-16)
  │
  ▼ [Relay / Gateway Node(s)]
  ├── Peer MeshRouter.route(): dedup (LRU + Bloom bypass for SOS), hopCount++, append routeHistory
  ├── FIX: Peers persist incoming PacketType.SOS into sos_packets + relay outbox (not only messages!)
  ├── GatewaySyncWorker (enqueued on SOS creation, peer SOS receipt, WorkManager periodic & reconnect):
  │     └── POST /api/v1/sync/sos (X-Gateway-Key + ECDSA signature verification)
  │
  ▼ [Cloud Backend (FastAPI)]
  ├── Per-sender & global flood guard (rate_limit + suspected_flood flag, never silent drop)
  ├── sync_sos():
  │     ├── Monotonic timestamp/hop merge by stable uuid; merge sender GPS/status updates
  │     ├── Creates/updates IncidentModel + IncidentEventModel + StreamEventModel (stream_seq)
  │     ├── Shared alert_manager singleton -> WS broadcast {"type":"sos_alert","packet":...,"stream_seq":N}
  │     └── Returns receipt ("INGESTED_BY_GATEWAY") & downlinks (DISPATCHED + SOS_ACK + INCIDENT_STATUS)
  │
  ▼ [Admin Surfaces + Sender Return Loop]
  ├── Web Command Center: /ws/events?ticket=... + /api/v1/events/replay?since_seq=...
  │     └── TopHUD Visual Beacon + Siren (after gesture) + Queue P10 top + Assertive ARIA + Map / Awaiting GPS Tray
  ├── Android Admin Overview: AdminDashboardViewModel observes active sos_packets + peer SOS + sync state
  └── Dispatcher Ack / Resolve -> Back-channel downlink -> GatewaySyncWorker -> Mesh PacketType.ACK / Cancel -> Sender SosScreen
```

---

## 2. Phase 0 Recon Findings & Packet Loss Points (`file:line`)

| ID | Severity | Component & Exact Location | Verified Finding / Loss Point |
| :--- | :--- | :--- | :--- |
| **L1** | **CRITICAL** | `SosViewModel.kt:277` vs `MeshRouter.kt:574` vs `main.py:653` | **Priority Downgrade to P5 LOW:** Android sets `SosPacketData.severity = 5` while `MeshPacket.priority = 10`. Cloud maps `severity = 5` to `priority = 3` (`LOW`), failing to pin SOS at top of Web queue as `P10 CRIT`. |
| **L2** | **CRITICAL** | `MeshRouter.kt:768-772, 824-917` & `GatewaySyncWorker.kt:114-117` | **Peer Relays Do Not Upload SOS to Cloud:** Receiving peer phones save incoming `PacketType.SOS` only to `messages` (`isSos = true`), NOT to `sos_packets`. `GatewaySyncWorker` only queries `sos_packets`, so multi-hop gateway nodes silently drop peer SOS alerts from cloud sync. |
| **L3** | **CRITICAL** | `AssignmentsViewModel.kt:45-51` & `MeshLinkApp.kt:58-99` | **GatewaySyncWorker Never Scheduled Automatically:** Neither SOS trigger nor peer SOS arrival nor periodic background work enqueues `GatewaySyncWorker` (only a manual button in `AssignmentsViewModel` does). |
| **L4** | **CRITICAL** | `main.py:378-402` vs `outbox_publisher.py:11` & `sync_sos()` `main.py:653-680` | **Split-Brain `alert_manager` & Missing `stream_seq`:** `main.py` defines a separate `AlertConnectionManager` from `app/services/alert_manager.py`, so `outbox_publisher` `stream_seq` events never reach live WS clients; `sync_sos()` also bypasses `StreamEventModel`/`IncidentEventModel`. |
| **L5** | **CRITICAL** | `App.jsx:316` (Web) | **WS Envelope Mismatch:** Backend `broadcast_sos` emits `{"type": "sos_alert", "packet": ...}`, while Web `App.jsx` unpacked `msg.payload \|\| msg.data \|\| msg` (ignoring `msg.packet`). |
| **L6** | **HIGH** | `SosPacketDao.kt:38-42`, `AdminDashboardViewModel.kt:362`, `NearbyRepositoryImpl.kt:408` | **Missing `QUEUED_OFFLINE` & Connection State Mismatch:** `getActiveLocal()` only queries `PENDING`/`SENT` (losing `QUEUED_OFFLINE` across restarts). `SosViewModel` watches `ConnectionState.CONNECTED`, whereas `handleHandshake` emits `ConnectionState.AUTHENTICATED`. |
| **L7** | **HIGH** | `NearbyRepositoryImpl.kt:750-753` & `main.py:675-680` | **Cancel & Repeat-Update Drop:** `cancelSos()` stops BLE advertising only (`// Could also send a cancellation packet here if needed`) without broadcasting `PacketType.SOS_CANCEL`. `sync_sos()` never updates `IncidentModel.status` or `description` on existing UUID retries/cancels. |
| **L8** | **HIGH** | `main.py:684`, `GatewaySyncWorker.kt:252-261`, `incidents.py:301-354` | **Fake Premature ACK & Broken Dispatcher Back-Channel:** `sync_sos()` returns `"status": "ACKNOWLEDGED"` immediately upon DB write (lying to sender that command acknowledged it), while real dispatcher `bulk-acknowledge` / `transition` has zero downlink path back to sender. |
| **L9** | **HIGH** | `SosScreen.kt:397-416` | **Accessibility & Tap Support Gap:** Only `>500ms` touch-release on `pointerInput` triggers SOS. Short taps and TalkBack / Switch Access (`Role.Button`, `onClick`) cannot trigger or cancel SOS. |
| **L10** | **HIGH** | `main.py:596-650` & `MeshPacket.kt:25-60` | **No Packet Authenticity or Flood Protection:** `PacketType.SOS` is unsigned; `sync_sos` has zero ECDSA signature check and zero per-sender flood protection (`500` UUIDs/call). |
| **L11** | **HIGH** | `NearbyService.kt:42-216` & `AdaptiveScanController.kt:20-69` | **Background Survival Gaps:** No `WakeLock`, no `BootReceiver`, no battery-optimization exemption prompt, and `<=15%` battery pauses Nearby + Meshtastic scanning completely even during active SOS. |
| **L12** | **HIGH** | `test_pg_p17_incident_responder_lifecycle.py` & `app/core/database.py:20-41` | **Test DB Leak:** `test_pg_*` writes `inc_matrix_*`, `"Second Emergency"`, and `"Audit Trail Incident"` directly into default `meshlink_sync.db`. |

---

## 3. Direct Answers to Phase 0.2 Verification Questions

1. **Do a tap and a hold produce the same SOS packet?** Currently NO — short tap (`<=500ms`) is silently ignored in an empty `else` branch (`SosScreen.kt:408-410`); only press+hold `>500ms` fires `toggleSos()`. **v3 Fix:** Both a hold with an animated 1.5s circular progress ring + haptic AND an accessible tap -> 1.5s confirm/cancel bar (or TalkBack `Role.Button` action) invoke the exact same `SosViewModel.activateSos()` pipeline (`<2s` total commit time) with a 3-second accidental-trigger cancel grace window.
2. **What happens with no GPS fix?** `SosViewModel.kt:225-243` keeps `latitude/longitude = null` and sends the packet cleanly. Web & Android display `AWAITING GPS FIX` / `Location unavailable` and still place the SOS at top of queue (`v3` adds clickable `View unmapped list`).
3. **What happens with no gateway connectivity?** `sos_packets` & `pending_messages` persist to SQLCipher Room, `MeshRouter` flushes on peer handshake, and `v3` ensures `QUEUED_OFFLINE` reloads on restart, `GatewaySyncWorker` runs with `NetworkType.CONNECTED` exponential backoff, and WS replay recovers gaps via `stream_seq`.
4. **Backgrounded / screen locked survival:** `NearbyService` (`connectedDevice` foreground service) runs while alive, but lacked `PARTIAL_WAKE_LOCK`, `BootReceiver`, and battery exemption guidance, and paused scans at `<=15%` battery even during an active SOS (`v3` adds BootReceiver, partial WakeLock while SOS active, exemption check, and SOS override on `AdaptiveScanController`).
5. **Duplicates across relays/retries:** `SeenMessageCache` deduplicates mesh forwards (bypassing Bloom filter for SOS). Cloud `sync_sos` keys by `uuid`; `v3` merges `hopCount` (`min`/`routeHistory`) + monotonic timestamps instead of blind overwrite, and updates `IncidentModel` status/location/notes cleanly.
6. **Repeat presses & updates:** `v3` reuses the active incident/sender stream or increments sequence/revision so fresh GPS coordinates or severity notes update the existing open incident rather than spawning duplicate rows.
7. **Cancel & false alarm:** `v3` adds `SOS_CANCEL` propagation across Nearby/Meshtastic + gateway `sync_sos` -> transitions backend `IncidentModel` to `CANCELLED` with `"CANCELLED by sender"` in `IncidentEventModel`, retaining the original SOS and full audit trail on both Android & Web.
8. **Dispatcher ACK back-channel:** `v3` replaces premature `"ACKNOWLEDGED"` ingest receipt with `"RECEIVED_BY_COMMAND"` (`sync_sos` receipt) -> truthful stage `"Command Received"`, while dispatcher `Acknowledge` / `Resolve` (`bulk-acknowledge` & `/transition`) queues an authenticated `SOS_ACK` downlink returned via `sync_sos` & routed over mesh `PacketType.ACK` (`ACK_TYPE=DISPATCHER`) back to `SosViewModel` (`Acknowledged by dispatcher`).
9. **Authenticity & flood protection:** `v3` signs `SosPacketData` using device ECDSA P-256 (`KeyProvider`) with sender public key attached, verifies cleanly on `sync_sos` when present (marking legacy BLE beacons explicitly as `UNVERIFIED_BEACON`), enforces per-sender & global token-bucket flood limits (`>10 SOS / 60s` per sender or anomalous UUID burst), and flags `suspected_flood = True` visibly on Admin instead of silently dropping real lives.
10. **Seeded/test data leak:** `init_db()` in `main.py` seeds only a dev admin account when `IS_DEV=true`, NOT incidents; the 50 dev incidents (`"Second Emergency"`, `"Audit Trail Incident"`, `inc_matrix_*`) came from `test_pg_p17_incident_responder_lifecycle.py` mutating default `meshlink_sync.db`. `v3` isolates all backend tests to temporary SQLite databases and purges test pollution from `meshlink_sync.db`.
11. **Android Admin counters:** `AdminDashboardViewModel.overviewStats` reads `sosPacketDao.getAll()`, previously excluding `QUEUED_OFFLINE` and missing peer-relayed SOS packets. `v3` includes both (`PENDING`, `QUEUED_OFFLINE`, `SENT`, `RELAYED`, `REACHED_GATEWAY`, `RECEIVED_BY_COMMAND` plus relayed peer SOS rows) and updates live via Room `Flow`.

---

## 4. Target Sender State Machine (v3 Truthful Delivery Stages)

| Stage | Enum / Status | Meaning & Verification Condition (Never Faked) |
| :--- | :--- | :--- |
| **1. Queued on device** | `QUEUED_ON_DEVICE` | Written durably to encrypted Room `sos_packets` + `pending_messages`. |
| **2. Relayed** | `RELAYED` (`hopCount`) | Confirmed transmitted over Nearby/BLE/Meshtastic to >=1 peer or mesh `PacketType.ACK` (`hop`) received. |
| **3. Reached gateway** | `REACHED_GATEWAY` | Gateway uplink node received and queued/attempted cloud upload. |
| **4. Received by command** | `RECEIVED_BY_COMMAND` | Cloud `/api/v1/sync/sos` returned HTTP 200 persisted receipt for this `uuid`. |
| **5. Acknowledged by dispatcher** | `ACKNOWLEDGED` | Dispatcher clicked Acknowledge/Dispatch/Transition; downlink propagated back to sender (`SosViewModel`). |
| **6. Cancelled by sender** | `CANCELLED` | Sender confirmed cancel (`"CANCELLED by sender"` propagated to backend + audit timeline preserved). |

---

## 5. Measured Latencies & Benchmark Results

Verified locally against Uvicorn (`127.0.0.1:8000`, isolated SQLite DB) and Vite Preview (`127.0.0.1:4173`) via headless Chromium (`verify_e2e_v3.py`):

| Check / Flow | Measured Result | Notes |
| :--- | :--- | :--- |
| Cloud SOS ingest -> WebSocket -> DOM card render (`sos_ws_to_dom`) | **253.6 ms** | Within 2,000 ms life-safety budget |
| 500-event SOS flood ingest (`10 x 50` packets via `/api/v1/sync/sos`) | **2,862.8 ms** total | Zero dropped packets; `>10/60s` sender bursts tagged `suspected_flood = true` |
| Post-flood main-thread frame time (`requestAnimationFrame`) | **14 ms** | Virtualized `IncidentQueue` (`ROW_STRIDE = 148`) stays above 60 FPS |
| Frontend bundle split (`vite build`) | Initial JS: **240.22 kB** (`71.87 kB` gzip) | Leaflet + Geoman split into lazy chunk `494.37 kB` (`134.69 kB` gzip) |
| Web `axe-core` audit (`LoginTerminal`, `cmd_1440_dark`, `cmd_1440_sunlight`) | **0 critical/serious violations** | Verified with real Chromium `color-contrast` & `label-content-name-mismatch` enabled |
| Responsive overflow & target audit (`360, 768, 1440, 1920, 3840`) | **0 px overflow, 0 controls <40px** | Tested across mobile (`360x780`), tablet (`768x1024`), desktop (`1440`/`1920`), and 4K (`3840`) |
| Backend integration suite (`python -m pytest -q`) | **137 passed, 0 failed** | Covers ECDSA signature verify, flood flagging, two-relay dedup, cancel, ack downlink, WS replay |
| Android multi-module unit + Robolectric + lint (`--offline`) | **All tasks PASSED** | Covers `:core:domain`, `:core:crypto`, `:core:data`, `:core:mesh`, `:app` (`testDebugUnitTest` + `lintDebug`) |
