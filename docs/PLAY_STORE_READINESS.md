# Google Play Store Readiness & Permission Justification

This document provides exact answers for Google Play Console review, Foreground Service declarations, Data Safety form responses, and Accessibility verification for **Nexus Support (`com.meshlink.app`)**.

---

## 1. Play Console Data Safety Form Mapping

| Data Category | Collected? | Shared? | Purpose | Ephemeral / User Control |
| :--- | :--- | :--- | :--- | :--- |
| **Precise Location (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`)** | Optional (only when SOS is transmitted and user enables location sharing, or displayed locally on map) | Shared with nearby mesh peers (E2EE/SOS) and, when a device acts as an operator Gateway, forwarded via `POST /api/sync/sos` to the configured dispatch backend | Emergency rescue coordination & local peer discovery (API < 33) | Toggleable per-SOS in `SosScreen` (`Share location`); never sold or sent to advertising/analytics SDKs |
| **Messages (`Text` / SOS Alerts)** | Yes (stored locally in SQLCipher) | E2EE peer-to-peer over Nearby/BLE/LoRa; emergency SOS summaries synced to operator dispatch backend when gateway mode is active | Offline emergency mesh communication & rescue dispatch | Private P2P chats are never uploaded to cloud servers |
| **Device / Node Identifiers** | Yes (`device_id` + public ECDSA identity key) | Sent with signed gateway sync headers (`X-Device-Id`, `X-Signature`) and local mesh handshakes | Replay-protected authentication & per-device revocation | Encrypted at rest via Tink AEAD + Android KeyStore; revocable by admin |
| **Crash & Diagnostics Logs** | Opt-in only (disabled by default) | Disabled by default (`Settings -> Privacy & Diagnostics`); redacted (`[REDACTED_COORDS]`, no payloads/keys) | Local troubleshooting scaffolding | Strictly opt-in; off by default |
| **Audio / Microphone (`RECORD_AUDIO`)** | Not collected / Not transmitted | Never | Optional on-device voice prompt input for offline Emergency AI Assistant (`SpeechRecognizer` on user tap only) | No background recording; no audio stored or uploaded |
| **Biometric / Credential Gate (`USE_BIOMETRIC`)** | Not collected | Never (handled strictly by Android OS `BiometricPrompt` / `KeyguardManager`) | Local unlock gate for encrypted Command & Admin session token (`AdminSessionStore`) | OS-level verification only; app receives pass/fail callback only |
| **Financial / Contacts / Photos / Ads / Analytics** | None | None | N/A | Zero third-party ads or analytics SDKs |

---

## 2. Sensitive Permissions Justification (App Content -> Permissions)

| Manifest Permission | Runtime / Normal | Exact Scope & User-Visible Purpose | Fallback if Denied |
| :--- | :--- | :--- | :--- |
| `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` | Runtime | 1) GPS coordinates inside emergency SOS alerts (`SosScreen`) and live responder position on `MeshMapScreen`. 2) Required by Android Bluetooth/Wi-Fi Nearby discovery on API 26–32 (`MeshEnvironmentChecker`). Does **not** declare `ACCESS_BACKGROUND_LOCATION`. | Map centers without blue dot; SOS sends cleanly without GPS (`will send without coordinates`). |
| `BLUETOOTH`, `BLUETOOTH_ADMIN` (maxSdkVersion 30) / `BLUETOOTH_SCAN` (`neverForLocation`), `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT` | Runtime (API 31+) | Direct phone-to-phone mesh discovery, E2EE session establishment, and BLE SOS beacon advertising/scanning via `NearbyService` and `BleSosBeaconAdvertiser`. | Explicit banner prompts user; non-BLE features (Offline AI, Guides, cached Offline Maps) stay functional. |
| `NEARBY_WIFI_DEVICES` | Runtime (API 33+) | High-bandwidth Wi-Fi Direct / LAN peer discovery & payload transfer in Google Nearby Connections. | Falls back to BLE-only mesh discovery when available. |
| `RECORD_AUDIO` | Runtime (on demand) | Triggered strictly on user button press in `AiAssistantScreen` for voice-to-text emergency triage prompts. Never started in background or services. | Text keyboard input remains 100% functional. |
| `POST_NOTIFICATIONS` | Runtime (API 33+) | Displays persistent foreground service notification (`NearbyService`), authenticated incoming SOS alerts, and post-reboot tap-to-resume mesh notification (`BootCompletedReceiver`). | App still operates foreground UI; Android system suppresses notification drawer banners. |
| `RECEIVE_BOOT_COMPLETED` | Normal (Install-time) | On `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED`, `BootCompletedReceiver` reschedules periodic `WorkManager` tasks (`GatewaySyncWorker`, `OfflineMapSyncWorker`) and posts a tap-to-resume notification—complying with Android 14+ restrictions by **not** starting restricted FGS types from background broadcast. | Manual launch resumes mesh service normally. |
| `USE_BIOMETRIC` | Normal (API 28+) | Gates access to decrypted Command & Admin dashboard tokens in `AdminSessionStore` via platform `BiometricPrompt` / device PIN (`BiometricUnlockHelper`). | Falls back to manual credential login if device security is not enrolled. |

---

## 3. Foreground Service Type Declarations (Android 14+ / targetSdk 36)

| Service in `AndroidManifest.xml` | `android:foregroundServiceType` | Manifest Permission | Play Console Video / Declaration Notes |
| :--- | :--- | :--- | :--- |
| `.service.NearbyService` | `connectedDevice` | `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Sustains active Nearby Connections BLE/Wi-Fi P2P mesh routing and authenticated BLE SOS beacon scanning while the operator's screen is off during an emergency. Shows persistent non-dismissible notification with node ID and peer status. |
| `androidx.work.impl.foreground.SystemForegroundService` | `dataSync` | `FOREGROUND_SERVICE_DATA_SYNC` | Used by `WorkManager` expedited/long-running sync (`GatewaySyncWorker` SOS queue upload and `OfflineMapSyncWorker` `.map` region download/integrity verification). |

---

## 4. Accessibility & Security Pre-Submission Checklist

- **TalkBack & Touch Targets:** Minimum `48.dp` interactive height enforced on SOS emergency triggers, pill/card selectors (exposed with `Role.RadioButton` + `selected` semantics), toggle rows (`Role.Switch` merged semantics), map status chips, peer legend rows, Settings action buttons, and Admin Console actions.
- **Emergency Activation Accessible Action:** `SosInteractiveButton` exposes a Semantics `onClick` action alongside the physical 500 ms press-and-hold gesture so TalkBack users can trigger/cancel SOS via double-tap.
- **No Unattended Cleartext Traffic (`usesCleartextTraffic` not enabled):** `network_security_config.xml` restricts production builds to HTTPS with optional build-time `CertificatePinner` (debug cleartext limited strictly to development/LAN verification via `NetworkModule`).
- **Backup Disabled:** `android:allowBackup="false"` with explicit `data_extraction_rules.xml` & `backup_rules.xml` excluding SQLCipher DBs and Tink keysets.
- **Release Minification (`minifyEnabled = true` / R8):** Signed release build verifies R8 proguard keep rules preserve `BootCompletedReceiver`, `NearbyService`, Tink Crypto/KeyStore classes, SQLCipher JNI, and Nearby Connections callbacks.
