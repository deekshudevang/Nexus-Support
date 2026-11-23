# NEXUS-SUPPORT (RESCUEMESH / MESHLINK)
## DEVICE & HARDWARE COMPATIBILITY MATRIX

**DOCUMENT CLASSIFICATION:** DEVICE INTEROPERABILITY SPECIFICATION  
**VERSION:** 1.0.0  
**EVALUATION DATE:** November 23, 2026  
**EVALUATED BUILD COMMIT:** `fcd33f8`  
**BASE BRANCH:** `release/production-readiness` (SHA `4071a84`)  
**ACTIVE UPGRADE BRANCH:** `upgrade/reliability-and-product-quality`  

---

### 1. ANDROID TACTICAL DEVICE TIERS

| Device Model | SoC / CPU Architecture | RAM | Android OS Version | 16 KB Page-Size Ready | Gemma 3 On-Device LLM Support | Target Tactical Role |
|---|---|---|---|---|---|---|
| **Google Pixel 9 Pro** | Google Tensor G4 (ARMv9.2-A) | 16 GB | Android 15 (API 35) | **YES** (Native 16 KB Kernel) | **FULL** (GPU accelerated) | Field Incident Commander / Node Mast |
| **Google Pixel 8 / 8a** | Google Tensor G3 (ARMv9-A) | 8 GB | Android 15 (API 35) | **YES** (Developer Option) | **FULL** (GPU accelerated) | Primary Responder Terminal |
| **Samsung Galaxy S24 Ultra** | Snapdragon 8 Gen 3 (SM8650) | 12 GB | Android 14 / 15 | **YES** (Binary aligned) | **FULL** (Adreno 750) | Tactical Operations Center |
| **Samsung Galaxy S21 / S22** | Exynos 2100 / Snapdragon 888 | 8 GB | Android 13 / 14 | **YES** (Binary aligned) | **FULL** (GPU / CPU) | Field Responder Handset |
| **Ulefone Armor 24 (Rugged)** | MediaTek Helio G96 | 12 GB | Android 13 | **YES** (Binary aligned) | **MEDIUM** (CPU fallback) | Search & Rescue (Extended Battery) |
| **Unihertz Tank 3 Pro** | MediaTek Dimensity 8200 | 16 GB | Android 13 / 14 | **YES** (Binary aligned) | **FULL** (Mali-G610) | Disaster Zone High-Impact |
| **Legacy Handset (<= 4GB)** | Various (Cortex-A53 / A55) | <= 3 GB | Android 10..12 | N/A (4 KB legacy) | **FAIL-SAFE** (`LowMemory` guard) | Mesh Relay Only (AI disabled) |

---

### 2. NATIVE SHARED LIBRARIES BINARY INVENTORY & 16 KB ALIGNMENT

All native `.so` libraries bundled within the Android APK have been audited across all 4 supported ABIs. 64-bit binaries were inspected for ELF `PT_LOAD` program header alignment (`p_align`):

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
*Effect:* Uncompressed native libraries stored on 16 KB zip boundaries in APK/AAB, enabling direct `mmap()` execution on Android 15 16 KB memory-page kernels.

---

### 3. LORA TRANSCEIVER HARDWARE COMPATIBILITY MATRIX

| Hardware Transceiver | Microcontroller & Flash | LoRa Chipset | RF Power (dBm) | BLE Stack | Meshtastic Firmware | Compatibility Status |
|---|---|---|---|---|---|---|
| **Heltec WiFi LoRa 32 V3** | ESP32-S3 (8MB Flash, 2MB PSRAM) | Semtech SX1262 | +22 dBm | NimBLE / ESP-IDF | v2.5.4+ | **SUPPORTED** (Recommended) |
| **LilyGO T-Beam v1.1/v1.2** | ESP32 (4MB Flash, GPS NEO-6M) | Semtech SX1262 / SX1276 | +20 dBm | Bluedroid / ESP-IDF | v2.5.4+ | **SUPPORTED** (GPS onboard) |
| **LilyGO T-Echo** | Nordic nRF52840 (1MB Flash, BME280) | Semtech SX1262 | +22 dBm | SoftDevice S140 | v2.5.4+ | **SUPPORTED** (Ultra-low power) |
| **RAKwireless WisBlock 4631** | Nordic nRF52840 (Modular base) | Semtech SX1262 | +22 dBm | SoftDevice S140 | v2.5.4+ | **SUPPORTED** (Modular tactical) |
| **Station G2 / Mesh Device** | ESP32-S3 (High-power external PA) | Semtech SX1262 | +30 dBm (1W) | NimBLE / ESP-IDF | v2.5.4+ | **SUPPORTED** (Base station mast) |

---

### 4. ON-DEVICE AI HARDWARE MEMORY TIERS (GEMMA 3 INT4)

```
Total Available RAM                App AI Engine Behavior
──────────────────────────────────────────────────────────────────────────
>= 2.5 GB Available RAM           ──► FULL INITIALIZATION: GPU accelerated
                                      (MediaPipe Tasks GenAI LiteRT)
1.2 GB to 2.4 GB Available RAM    ──► CONSTRAINED INITIALIZATION: CPU fallback
                                      (Reduced context window, 512 tokens)
< 1.2 GB Available RAM            ──► FAIL-SAFE SHIFT: AiError.LowMemory
                                      (Model load aborted; saves emergency mesh)
```
- **Safety Mechanism:** In `MediaPipeLocalAiEngine.kt`, `ActivityManager.MemoryInfo` is evaluated prior to native allocation.
- **Protection:** Prevents Low Memory Killer (LMK) from terminating the background Bluetooth and mesh networking service during distress events.
