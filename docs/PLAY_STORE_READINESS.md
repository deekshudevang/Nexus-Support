# Google Play Store Readiness & Permission Justification

This document provides exact answers for Google Play Console review, Foreground Service declarations, Data Safety form responses, and Accessibility verification for **Nexus Support (`com.nexussupport.app`)**.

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
| **App Version & Updates (`/api/v1/app/version`)** | Optional (on manual user tap in Settings) | Fetches public non-PII `latest_version_code`, `latest_version_name`, `min_supported_version_code`, and `update_url` metadata | Strictly user-initiated; silent offline fallback preserves emergency mesh usability |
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

## 3. Foreground Service Type Declarations (`targetSdk 36` / Android 14–16 Policy)

| Service in `AndroidManifest.xml` | `android:foregroundServiceType` | Manifest Permission | Play Console Video / Declaration Notes |
| :--- | :--- | :--- | :--- |
| `.service.NearbyService` | `connectedDevice` | `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Sustains active Nearby Connections BLE/Wi-Fi P2P mesh routing and authenticated BLE SOS beacon scanning while the operator's screen is off during an emergency. Shows persistent non-dismissible notification with node ID and peer status. Requires Play Console FGS demo video showing live peer session notification & stop control. |
| `androidx.work.impl.foreground.SystemForegroundService` | `dataSync` | `FOREGROUND_SERVICE_DATA_SYNC` | Used strictly for user-initiated offline map region downloads (`OfflineMapSyncWorker`) and opportunistic bounded gateway SOS queue sync (`GatewaySyncWorker`). Does **not** declare prohibited `location` or `shortService` background loops without user awareness. |
| `.service.SosQuickTileService` | Quick Settings Tile (`BIND_QUICK_SETTINGS_TILE`) | N/A (`exported="true"`, `BIND_QUICK_SETTINGS_TILE` protected) | Launches `LockScreenSosActivity` (`showWhenLocked="true"`, `exported="false"`) with accidental-trigger cancel window (`3–15s`); API 34+ uses `startActivityAndCollapse(PendingIntent)`. |

---

## 4. Accessibility & Security Pre-Submission Checklist

- **TalkBack & Touch Targets:** Minimum `48.dp` interactive height enforced on SOS emergency triggers, pill/card selectors (exposed with `Role.RadioButton` + `selected` semantics), toggle rows (`Role.Switch` merged semantics), map status chips, peer legend rows, Settings action buttons, and Admin Console actions.
- **Emergency Activation Accessible Action:** `SosInteractiveButton` exposes a Semantics `onClick` action alongside the physical 500 ms press-and-hold gesture so TalkBack users can trigger/cancel SOS via double-tap.
- **No Unattended Cleartext Traffic (`usesCleartextTraffic` not enabled):** `network_security_config.xml` restricts production builds to HTTPS with pinned SPKI hashes enforced by `NetworkModule.buildCertificatePinner` (`BuildConfig.ENABLE_TLS_PINNING = true`). Real signed release AAB builds fail closed at Gradle configuration time if placeholder pins remain.
- **Backup Disabled:** `android:allowBackup="false"` with explicit `data_extraction_rules.xml` & `backup_rules.xml` excluding SQLCipher DBs and Tink keysets.
- **Release Minification (`minifyEnabled = true` / R8) & 16 KB ELF Page Alignment:** Signed release build verifies R8 proguard keep rules preserve `BootCompletedReceiver`, `NearbyService`, `SosQuickTileService`, Tink Crypto/KeyStore classes, SQLCipher JNI, and Nearby Connections callbacks, and `.github/workflows/release.yml` runs `scripts/inspect_elf_alignment.py` on every release APK.

---

## 5. Emergency Features & `112` Disclaimer Compliance

- **Canonical Notice Across All Entry Surfaces:** Every primary emergency interaction screen (`SosScreen`, `LockScreenSosActivity`, and `SettingsScreen`) displays the explicit non-replacement warning: *"Supplements and does not replace 112 or local emergency services. Dial 112 if cellular signal is available."* (`R.string.sos_emergency_service_disclaimer` & `R.string.lock_sos_disclaimer`, localized across `en`, `hi`, `kn`, `ta`, `te`, `bn`, `mr`).
- **Store Listing & Play Console App Content Declarations:**
  - Declare clearly in the Google Play Store listing short/full descriptions that Nexus Support is a best-effort peer-to-peer offline supplement and **does not guarantee emergency dispatch or replace dialing `112` / `911` / local emergency services**.
  - Do not claim carrier-grade cellular emergency routing or certified medical/life-safety device status; offline AI triage responses explicitly display *"AI-generated: Verify before acting."*
- **Track Promotion Gate (`internal` -> `alpha` -> `beta` -> `production`):** Physical two-device, multi-hop, and LoRa hardware tests (`docs/testing/`) must remain marked unverified until executed on real phones by the release owner (never inferred from JVM/Robolectric simulations).
