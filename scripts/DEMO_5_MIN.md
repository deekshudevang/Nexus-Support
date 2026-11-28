# Nexus Support — 5-Minute End-to-End Demo Script

**Visual evidence:** See screenshots in `docs/evidence/admin_panel_2026-11-28/` (`01_desktop_dark_live_sos.png` through `08_mobile_map_390x844.png`).

---

## Minute 0:00 – 1:00 — Boot & Seed Environment
1. Start backend & database:
   ```bash
   cd cloud/backend
   uvicorn main:app --host 127.0.0.1 --port 8000
   ```
2. Seed demo organization, RBAC users (`demo_admin`, `demo_dispatcher`), devices, responders, and incidents:
   ```bash
   python scripts/seed_demo.py
   ```
3. Start web command console:
   ```bash
   cd cloud/frontend
   VITE_API_URL=http://127.0.0.1:8000 VITE_WS_URL=ws://127.0.0.1:8000 npm run dev
   ```

## Minute 1:00 – 2:00 — Live SOS Ingestion & Provenance (< 3s)
1. Sign into `http://localhost:5173` using `demo_admin` / `DemoPass123!` (or operator token `meshlink_op_dev_secret`).
2. Trigger a live gateway SOS packet:
   ```bash
   curl -X POST http://127.0.0.1:8000/api/v1/sync/sos \
     -H "Content-Type: application/json" \
     -H "X-Gateway-Key: meshlink_gw_dev_secret" \
     -H "X-Device-Id: gw-field-01" \
     -d '[{"uuid":"sos-live-demo","senderId":"node-alpha-phone","senderName":"Civilian Alpha","emergencyType":"TRAPPED","severity":9,"latitude":37.7749,"longitude":-122.4194,"gpsFixAvailable":true,"message":"Collapsed stairwell on floor 2","timestamp":1764300000,"status":"ACKNOWLEDGED","hopCount":2,"relayDeviceId":"node-bravo-phone"}]'
   ```
3. Observe in console (`01_desktop_dark_live_sos.png`):
   - Alert chimes immediately, unread badge updates (`NEW: 1`), card highlights with `MESH RELAY` provenance and `HOP: 2`.

## Minute 2:00 – 3:15 — Dispatch, Status Chain & Sunlight Mode
1. Click `DISPATCH`, select `SAR-EAGLE-1`, commit assignment -> status transitions cleanly without page reload.
2. Click `CHAIN` on the incident card (`02_desktop_sunlight_chain.png`) -> verify 6-stage lifecycle (`Sent -> Mesh ACK -> Cloud Received -> Dispatched -> Responder ACK -> Resolved`) with timestamps.
3. Click `SUNLIGHT` in TopHUD -> demonstrate high-contrast outdoor mode (`data-theme="sunlight"`).
4. Optional: click `ESCALATE` or `CLOSE` with closing notes.

## Minute 3:15 – 4:15 — Health, Device/User RBAC & Audit CSV Export
1. Switch to **HEALTH** (`03_desktop_health_panel.png`): show Backend/DB status, active WS subscribers, Outbox queue size, per-device `last_seen_at`, and Escalation Watchdog.
2. Switch to **DEVICES & USERS** (`04_desktop_admin_rbac.png`): show device revocation/reactivation and tenant-scoped role management (`admin` only).
3. Switch to **AUDIT LOG** (`05_desktop_audit_log.png`): filter by `SOS_RECEIVED` and click `EXPORT CSV`.

## Minute 4:15 – 5:00 — Mobile Command Parity
1. Open Chrome DevTools responsive view `390x844` (`07_mobile_queue_390x844.png`, `08_mobile_map_390x844.png`) -> show zero horizontal overflow and `>= 44px` touch targets.
2. On Android device/emulator, open **Home -> Command Admin Console** (`AdminDashboardScreen`) to inspect offline Room SOS packets, cloud health, status chain, and assign responders with `>= 48dp` buttons.
