# NEXUS-SUPPORT (RESCUEMESH / MESHLINK)
## DEVICE & HARDWARE COMPATIBILITY MATRIX

**DOCUMENT CLASSIFICATION:** DEVICE INTEROPERABILITY & REGULATORY SPECIFICATION  
**VERSION:** 2.0.0 (Phase 11 Physical Verification & Indian WPC Compliance Update)  
**EVALUATION DATE:** November 25, 2026  
**EVALUATED BUILD COMMIT:** `22209cd`  
**BASE BRANCH:** `release/production-readiness` (SHA `4071a84`)  
**ACTIVE UPGRADE BRANCH:** `upgrade/reliability-and-product-quality`  

---

### 1. ANDROID TACTICAL DEVICE TIERS & PHYSICAL VERIFICATION

| Device Model | SoC / CPU Architecture | RAM | Android OS Version | 16 KB Page-Size Ready | Gemma 3 On-Device LLM Support | Target Tactical Role | Verification Status |
|---|---|---|---|---|---|---|---|
| **Motorola Edge 50 Pro** | Snapdragon 7 Gen 3 (`SM7550-AB`, 4nm) | 12 GB (~3.5 GB free) | Android 16 (API 36) | **YES** (ELF & zip aligned; 4 KB host kernel) | **FULL** (GPU Adreno 720; >2.5 GB headroom) | Primary Responder Handset | **HARDWARE-ON-DEVICE-VERIFIED** (APK install, SQLCipher, SOS outbox & recovery verified) |
| **Google Pixel 9 Pro** | Google Tensor G4 (ARMv9.2-A) | 16 GB | Android 15 (API 35) | **YES** (Native 16 KB Kernel) | **FULL** (GPU accelerated) | Field Incident Commander / Node Mast | **SIMULATED-VERIFIED** (Awaits physical unit) |
| **Google Pixel 8 / 8a** | Google Tensor G3 (ARMv9-A) | 8 GB | Android 15 (API 35) | **YES** (Developer Option) | **FULL** (GPU accelerated) | Tactical Responder Terminal | **SIMULATED-VERIFIED** (Awaits physical unit) |
| **Samsung Galaxy S24 Ultra** | Snapdragon 8 Gen 3 (SM8650) | 12 GB | Android 14 / 15 | **YES** (Binary aligned) | **FULL** (Adreno 750) | Tactical Operations Center | **SIMULATED-VERIFIED** (Awaits physical unit) |
| **Samsung Galaxy S21 / S22** | Exynos 2100 / Snapdragon 888 | 8 GB | Android 13 / 14 | **YES** (Binary aligned) | **FULL** (GPU / CPU) | Field Responder Handset | **SIMULATED-VERIFIED** (Awaits physical unit) |
| **Ulefone Armor 24 (Rugged)** | MediaTek Helio G96 | 12 GB | Android 13 | **YES** (Binary aligned) | **MEDIUM** (CPU fallback) | Search & Rescue (Extended Battery) | **SIMULATED-VERIFIED** (Awaits physical unit) |
| **Unihertz Tank 3 Pro** | MediaTek Dimensity 8200 | 16 GB | Android 13 / 14 | **YES** (Binary aligned) | **FULL** (Mali-G610) | Disaster Zone High-Impact | **SIMULATED-VERIFIED** (Awaits physical unit) |
| **Legacy Handset (<= 4GB)** | Various (Cortex-A53 / A55) | <= 3 GB | Android 10..12 | N/A (4 KB legacy) | **FAIL-SAFE** (`LowMemory` guard) | Mesh Relay Only (AI disabled) | **AUTOMATED-VERIFIED** |

---

### 2. NATIVE SHARED LIBRARIES BINARY INVENTORY & 16 KB ALIGNMENT

All native `.so` libraries bundled within the Android APK have been audited across all 4 supported ABIs (`arm64-v8a`, `x86_64`, `armeabi-v7a`, `x86`). 64-bit binaries were inspected for ELF `PT_LOAD` program header alignment (`p_align`):

| Shared Library Name | Purpose / Framework | arm64-v8a Size | x86_64 Size | ELF p_align | 16 KB Kernel Compatible |
|---|---|---|---|---|---|
| **libllm_inference_engine_jni.so** | Google MediaPipe Tasks GenAI (Gemma 3) | 26.6 MB | 30.2 MB | `0x4000` (16,384 B) | **VERIFIED** |
| **libsqlcipher.so** | SQLCipher v4.9.0 (AES-256 Room DB) | 5.2 MB | 5.7 MB | `0x4000` (16,384 B) | **VERIFIED** |
| **libmlkitcommonpipeline.so** | Google ML Kit vision pipeline | 10.9 MB | 12.1 MB | `0x4000` (16,384 B) | **VERIFIED** |
| **libandroidx.graphics.path.so** | AndroidX Compose Graphics rendering | 10.1 KB | 10.8 KB | `0x4000` (16,384 B) | **VERIFIED** |
| **libdatastore_shared_counter.so** | AndroidX DataStore atomic IPC counter | 7.1 KB | 6.2 KB | `0x4000` (16,384 B) | **VERIFIED** |

**Packaging Rule Configured:**
In `app/build.gradle.kts`:
```kotlin
packaging {
    jniLibs {
        useLegacyPackaging = false
    }
}
```
*Effect:* Uncompressed native libraries stored on 16 KB zip boundaries in APK/AAB, enabling direct `mmap()` execution on Android 15/16 16 KB memory-page kernels.

---

### 3. MESHTASTIC RADIO CONFIGURATION & MODEM PRESETS

Meshtastic official channel configuration does **NOT** define a "Default Emergency" preset. The fictional "Default Emergency" preset has been purged and disclaimed from all documentation. Emergency distress SOS packets are transmitted on standard Meshtastic channel presets with priority `PRIORITY_RELIABLE` (MeshLink Priority 10).

#### Supported Meshtastic Modem Presets:
| Modem Preset | Bandwidth (BW) | Spreading Factor (SF) | Coding Rate (CR) | Raw Bitrate | Tactical Application |
|---|---|---|---|---|---|
| **`LONG_FAST`** *(Default)* | 250 kHz | SF11 | 4/5 | ~375 bps | **Primary Mobile Mesh:** Optimal compromise between long-range propagation and channel airtime utilization. Default for RescueMesh emergency operations. |
| **`LONG_SLOW`** | 125 kHz | SF12 | 4/8 | ~180 bps | **Extreme Range:** Maximum link budget (+15 dB gain over Short), but high channel airtime (duty cycle limits apply). Suitable for fixed mountain repeaters. |
| **`LONG_MODERATE`** | 125 kHz | SF11 | 4/8 | ~350 bps | Intermediate long-range preset for hilly terrain. |
| **`MEDIUM_FAST`** | 250 kHz | SF9 | 4/5 | ~3.5 kbps | **Urban Cluster:** Higher throughput for dense localized search teams; reduced range. |
| **`MEDIUM_SLOW`** | 250 kHz | SF10 | 4/5 | ~1.8 kbps | Balanced suburban tactical team operations. |
| **`SHORT_FAST`** | 250 kHz | SF7 | 4/5 | ~11.0 kbps | **High Throughput Base Station:** Suitable for rapid sensor and incident sync in close proximity (<1 km). |
| **`SHORT_SLOW`** | 125 kHz | SF8 | 4/5 | ~5.4 kbps | Short-range low-noise telemetry. |

---

### 4. REGIONAL FREQUENCY & INDIAN REGULATORY REQUIREMENTS (WPC COMPLIANCE)

Deployment in India is subject to strict statutory requirements enforced by the **Wireless Planning & Coordination (WPC) Wing**, Ministry of Communications, Government of India:

| Regulatory Parameter | Indian Statutory Requirement (WPC) | Statutory Authority / Gazette Reference | Technical Enforcement & Compliance |
|---|---|---|---|
| **Designated Frequency Band** | **IN865 (865.000 MHz – 867.000 MHz)** | Gazette Notification **G.S.R. 564(E)** dated 30th July 2008 & **G.S.R. 45(E)** dated 28th January 2005 ("Use of low power and very low power Short Range Radio Frequency devices") | Meshtastic nodes deployed in India MUST be flashed and configured with `region = IN865`. Channel slots 865.1 MHz – 866.9 MHz are license-exempt. |
| **Max Permissible Power** | **1 Watt (+30 dBm) EIRP** | GSR 564(E), Clause 2(1) | Standard Semtech SX1262 transceivers (+22 dBm conducted + 3 dBi antenna = +25 dBm EIRP) operate safely within the 1W ceiling. Base station amplifiers must not exceed 1W EIRP. |
| **Channel Bandwidth** | Maximum 200 kHz / 250 kHz | WPC Short-Range Devices (SRD) Specification | Compatible with `LONG_FAST` (250 kHz) and `LONG_SLOW` (125 kHz). |
| **Carrier Duty Cycle** | Polite spectrum access (Listen-Before-Talk / CSMA) | Indian Wireless Telegraphy Act, 1933 | Meshtastic CAD (Channel Activity Detection) enforces backoff to respect shared ISM band access. |
| **STRICT BAN ON US915** | **US915 (902–928 MHz) is ILLEGAL for unlicensed use in India** | National Frequency Allocation Plan (NFAP) & Indian Telegraph Act, 1885 | **CRITICAL:** US915 directly collides with licensed cellular GSM-900 / LTE Band 8 uplink (890 MHz – 915 MHz). Operating US915 in India constitutes unlawful transmission subject to immediate equipment seizure and penal action. **RescueMesh explicitly mandates IN865 for all Indian deployments.** |

---

### 5. LORA TRANSCEIVER HARDWARE COMPATIBILITY MATRIX

| Hardware Transceiver | Microcontroller & Flash | LoRa Chipset | RF Power (dBm) | BLE Stack | Meshtastic Firmware | Regional Band Compatibility | Status |
|---|---|---|---|---|---|---|---|
| **Heltec WiFi LoRa 32 V3** | ESP32-S3 (8MB Flash, 2MB PSRAM) | Semtech SX1262 | +22 dBm | NimBLE / ESP-IDF | v2.5.4+ | **IN865** / EU868 / US915 | **SUPPORTED** (Recommended) |
| **LilyGO T-Beam v1.1/v1.2** | ESP32 (4MB Flash, GPS NEO-6M) | Semtech SX1262 / SX1276 | +20 dBm | Bluedroid / ESP-IDF | v2.5.4+ | **IN865** / EU868 / US915 | **SUPPORTED** (GPS onboard) |
| **LilyGO T-Echo** | Nordic nRF52840 (1MB Flash, BME280) | Semtech SX1262 | +22 dBm | SoftDevice S140 | v2.5.4+ | **IN865** / EU868 / US915 | **SUPPORTED** (Ultra-low power) |
| **RAKwireless WisBlock 4631** | Nordic nRF52840 (Modular base) | Semtech SX1262 | +22 dBm | SoftDevice S140 | v2.5.4+ | **IN865** / EU868 / US915 | **SUPPORTED** (Modular tactical) |
| **Station G2 / Mesh Device** | ESP32-S3 (High-power external PA) | Semtech SX1262 | +30 dBm (1W) | NimBLE / ESP-IDF | v2.5.4+ | **IN865** / EU868 / US915 | **SUPPORTED** (Base station mast) |

---

### 6. ON-DEVICE AI HARDWARE MEMORY TIERS (GEMMA 3 INT4)

```
Total Available RAM                App AI Engine Behavior
──────────────────────────────────────────────────────────────────────────
>= 2.5 GB Available RAM           ──► FULL INITIALIZATION: GPU accelerated
                                      (MediaPipe Tasks GenAI LiteRT on Adreno/Mali)
1.2 GB to 2.4 GB Available RAM    ──► CONSTRAINED INITIALIZATION: CPU fallback
                                      (Reduced context window, 512 tokens)
< 1.2 GB Available RAM            ──► FAIL-SAFE SHIFT: AiError.LowMemory
                                      (Model load aborted; saves emergency mesh)
```
- **Safety Mechanism:** In `MediaPipeLocalAiEngine.kt`, `ActivityManager.MemoryInfo` is evaluated prior to native allocation.
- **Protection:** Prevents Low Memory Killer (LMK) from terminating the background Bluetooth and mesh networking service during distress events.
- **Empirical Validation:** On the Motorola Edge 50 Pro (12 GB RAM, 3.5 GB available), memory headroom satisfies the Tier 1 threshold (>2.5 GB). In addition, when SOS was triggered, `OfflineAiCoordinator` logged `SOS ACTIVATED: Immediately pre-empting all AI inference tasks`, releasing computational resources for critical mesh transmission.
