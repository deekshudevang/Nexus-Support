# Physical Device Verification Checklist — On-Demand 20 km Offline Maps

**Target Device:** Motorola Edge 50 Pro (`ZD222M3BNH`) or Android 10–15 field device  
**APK:** `app/build/outputs/apk/debug/app-debug.apk` (built from branch `m3-15-to-m3-24-production`)  
**ADB Check Date:** 2026-11-28 (`adb.exe devices` showed zero connected devices after final edit; all device checks below remain unexecuted on this APK)

| # | Check Scenario | Expected Result | Status | Notes / Observed Output |
| :--- | :--- | :--- | :--- | :--- |
| 1 | Fresh install & grant Location + Nearby permissions (`Wi-Fi connected`) | `OfflineMapSyncWorker` schedules non-blocking after `NearbyService.start`; mesh discovery & SOS stay unblocked | NOT TESTED | Run after reconnecting device over USB/Wi-Fi ADB |
| 2 | Tap `"Download my area"` on default 20 km radius | Sends only snapped `cell_<lat>_<lon>` (~8.9 km grid) and `radius_km=20`; displays live progress, MB, and status `"Ready"` | NOT TESTED | Verify backend logs contain cell ID only, zero raw GPS coords |
| 3 | Enable Airplane Mode (0 cellular, 0 Wi-Fi), force-stop & relaunch app | `MeshMapScreen` shows `"Offline map ready"`, Mapsforge vector map renders offline, and live GPS blue dot locks & tracks cleanly | NOT TESTED | Must confirm zero network tiles fetched (`setUseDataConnection(false)`) |
| 4 | Pan outside downloaded bbox in Airplane Mode | Banner `"Outside your downloaded map"` appears with `"Re-center"` and `"Download"` buttons | NOT TESTED | Verify panning back or tapping `"Re-center"` clears banner |
| 5 | Metered mobile data warning & Wi-Fi-only guard | Tapping download on mobile data prompts with estimated MB (`~34 MB` at 20 km); background sync waits for Wi-Fi | NOT TESTED | Verify toggling Wi-Fi-only off/confirming proceeds via `Range` |
| 6 | Pause, Resume (`HTTP 206 Range`), Delete confirmation, Reboot | Partial download resumes seamlessly; delete prompts cleanly; SOS send/receive over Nearby works with zero offline maps | NOT TESTED | Confirm `.map` survives phone reboot |
