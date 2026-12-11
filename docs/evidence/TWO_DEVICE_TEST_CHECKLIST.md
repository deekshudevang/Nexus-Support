# Two-Device Physical Test Checklist (Nearby Connections Only, Zero Internet)

**Branch:** `m3-15-to-m3-24-production`  
**Strategy:** `Strategy.P2P_CLUSTER` | **SERVICE_ID:** `com.meshlink.app` | **Log Tag:** `NexusMesh`  
**Status during this run:** `NOT PHYSICALLY VERIFIED` (`adb devices -l` showed 0 devices at verification time; 1 device `ZD222M3BNH` seen earlier in session, 2nd phone required).

---

## 1. Prerequisites & Radio Setup (Both Phones A & B)

1. Build and install the exact same debug APK on both phones:
   ```powershell
   .\gradlew.bat assembleDebug
   adb -s <serialA> install -r app\build\outputs\apk\debug\app-debug.apk
   adb -s <serialB> install -r app\build\outputs\apk\debug\app-debug.apk
   ```
2. Grant all prompted runtime permissions on both phones (`BLUETOOTH_*`, `NEARBY_WIFI_DEVICES`, `ACCESS_FINE_LOCATION`, `POST_NOTIFICATIONS`).
3. On both phones:
   - **Bluetooth:** `ON`
   - **Wi-Fi:** `ON`, **not connected** to any Wi-Fi network (or connected to an isolated LAN with **no internet**)
   - **Mobile Data:** `OFF`
   - **Airplane Mode:** `OFF`
   - **Location Services (system toggle):** `ON`
   - **Battery Optimization:** set to **Unrestricted** for MeshLink (`Settings -> Apps -> MeshLink -> Battery -> Unrestricted`)
4. Start log capture using the hardware validation helper (`scripts/hw_validation/capture_mesh_logs.sh` or `.ps1`), or manually on two terminals before testing:
   ```powershell
   .\scripts\hw_validation\capture_mesh_logs.ps1 -Label two-device -DurationSec 180
   ```
   ```powershell
   adb -s <serialA> logcat -c
   adb -s <serialA> logcat -s NexusMesh:* > A.log

   adb -s <serialB> logcat -c
   adb -s <serialB> logcat -s NexusMesh:* > B.log
   ```

---

## 2. Two-Device Verification Matrix

| # | Test Case | Expected Result & Log Evidence | Status | Timestamp | Notes / Log Excerpt |
|---|---|---|---|---|---|
| 1 | **A advertising starts** | Device A taps **Advertise (A)** on Discovery tab -> UI shows `Advertising ON` / `Advertising`; `A.log` has `ADVERTISING_STARTED` | `NOT TESTED` | — | Pending 2 physical phones |
| 2 | **B discovery starts** | Device B taps **Discover (B)** on Discovery tab -> UI shows `Discovering ON` / `Discovering`; `B.log` has `DISCOVERY_STARTED` | `NOT TESTED` | — | Pending 2 physical phones |
| 3 | **B discovers A** | Device B lists Device A under `Peers in range` with name & endpoint ID, status `DISCOVERED`; `B.log` has `ENDPOINT_FOUND` | `NOT TESTED` | — | Pending 2 physical phones |
| 4 | **Connection request & manual accept** | B taps **Connect** -> `REQUESTING` (`CONNECTION_REQUESTED`); both A & B show **Verify Peer Connection** dialog with matching 4-digit Nearby auth token (`CONNECTION_INITIATED`); both tap **Accept** (`CONNECTION_ACCEPTED`) -> ECDH runs -> both show `AUTHENTICATED` + identical 6-digit SAS (`HANDSHAKE_OK`) | `NOT TESTED` | — | Pending 2 physical phones |
| 5 | **SOS A → B (with GPS)** | On A: pick category, enter description, severity `5`, `Share location` ON with GPS fix acquired -> Hold **SOS** -> `A.log` has `SOS_SENT`; B receives, decrypts (`DECRYPT_OK`, `SOS_RECEIVED`), shows full SOS card (type, severity, description, sender, lat/lon, time received) | `NOT TESTED` | — | Pending 2 physical phones |
| 6 | **SOS A → B (no GPS fix)** | Toggle `Share location` OFF (or indoors with no GPS fix) -> Hold **SOS** -> A shows `"GPS disabled by toggle"` / `"No GPS fix (will send without coordinates)"`; B displays `"No location"` (never `0.0, 0.0`) | `NOT TESTED` | — | Pending 2 physical phones |
| 7 | **Decryption & validation** | B decrypts AES-256-GCM payload (`DECRYPT_OK` in `B.log`), original description/category/severity rendered intact; no plaintext SOS content or keys in release logs | `NOT TESTED` | — | Pending 2 physical phones |
| 8 | **ACK returns to A** | B automatically sends authenticated `ACK` (`ACK_SENT` in `B.log`); A receives and decrypts `ACK` (`ACK_RECEIVED` in `A.log`) and transitions from `Broadcasting (awaiting peer ACK)` to `Delivery confirmed: Peer ACK received` ONLY after ACK | `NOT TESTED` | — | Pending 2 physical phones |
| 9 | **Internet fully disabled** | Mobile data OFF, no Wi-Fi AP internet on either phone -> SOS & ACK succeed over Nearby Connections only | `NOT TESTED` | — | Pending 2 physical phones |
| 10 | **Replay of same packet** | Re-delivering identical `messageId` is dropped by `SeenMessageCache` (`REPLAY_DROPPED` in log), zero duplicate alerts stored in Room | `NOT TESTED` | — | Pending 2 physical phones |
| 11 | **B moves out of range / disconnect** | Walk B out of range (or tap Disconnect) -> `DISCONNECTED` logged on both; UI updates peer status to `DISCONNECTED`; routes invalidated | `NOT TESTED` | — | Pending 2 physical phones |
| 12 | **Reconnect** | Return B in range -> rediscover, request, accept, handshake -> new session key & SOS delivery works again | `NOT TESTED` | — | Pending 2 physical phones |
| 13 | **Bluetooth off mid-session** | Toggle Bluetooth OFF on A or B -> UI shows clear Bluetooth-off banner with Settings button; `NearbyService` & app do not crash | `NOT TESTED` | — | Pending 2 physical phones |
| 14 | **Permission denied** | Revoke Bluetooth/Location permission in Android Settings -> app shows permission gate with missing permission names + **Open App Settings** button; no crash | `NOT TESTED` | — | Pending 2 physical phones |
| 15 | **Reverse direction B → A** | Device B sends SOS to Device A -> A displays full SOS card and sends authenticated `ACK` back to B; B shows `Delivery confirmed: Peer ACK received` | `NOT TESTED` | — | Pending 2 physical phones |
| 16 | **Repeat 10 SOS messages** | Send 10 distinct SOS alerts A → B (cancelling & re-triggering each after ACK) -> `sentCount` and Diagnostics `Sent`/`Received` match 10/10, 10 distinct UUIDs stored on B, zero duplicates | `NOT TESTED` | — | Pending 2 physical phones |
