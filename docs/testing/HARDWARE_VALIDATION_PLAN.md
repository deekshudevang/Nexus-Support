# NEXUS-SUPPORT (RESCUEMESH / MESHLINK)
## PHASE 10: HARDWARE-IN-THE-LOOP (HIL) VALIDATION PLAN

**DOCUMENT CLASSIFICATION:** EMBEDDED SYSTEMS & HARDWARE INTEROPERABILITY TEST PLAN  
**VERSION:** 1.0.0  
**DATE:** November 23, 2026  
**TARGET BRANCH:** `upgrade/reliability-and-product-quality`  
**BASE COMMIT:** `4071a84` (`release/production-readiness`)  
**EVALUATED BUILD COMMIT:** `fcd33f8`  
**TEST STATUS CLASSIFICATIONS:** `AUTOMATED-VERIFIED`, `HARDWARE-VERIFIED`, `IMPLEMENTED-PENDING-DEVICE`, `BLOCKED`, `NOT-VERIFIED`

---

### 1. TRANSPORT & PROTOCOL ARCHITECTURE INSPECTION

#### 1.1 Android Bluetooth Low Energy (BLE) GATT Driver
- **Source:** `core/mesh/src/main/java/com/meshlink/app/mesh/transport/MeshtasticTransport.kt`
- **Class:** `MeshtasticBleTransport` implementing unified `MeshtasticTransport` and `MeshTransport`.
- **Bluetooth Compatibility:** Bluetooth Core Specification v5.0+ with BLE Low Energy Peripheral and Central support.
- **Permission Matrix:**
  - Android 12+ (API 31+): `android.permission.BLUETOOTH_SCAN`, `android.permission.BLUETOOTH_CONNECT` (with `neverForLocation` flag where applicable).
  - Android 10–11 (API 29–30): `android.permission.ACCESS_FINE_LOCATION`, `android.permission.BLUETOOTH`, `android.permission.BLUETOOTH_ADMIN`.
- **MTU Negotiation:** Upon `STATE_CONNECTED`, `gatt.requestMtu(512)` is dispatched. Negotiated MTU up to 512 bytes allows full Meshtastic protobuf payloads without fragmentation.

#### 1.2 Official Meshtastic Service & Characteristic UUIDs
```
Meshtastic Service:          6ba1b218-15a8-461f-9fa8-5dcae273eafd
├── FromRadio Characteristic: 2c55e69e-4993-11ed-b878-0242ac120002 (Read, Notify)
├── ToRadio Characteristic:   f75c76d2-129e-4dad-a1dd-7866124401e7 (Write, Write Without Response)
└── FromNum Characteristic:   ed9da18c-a800-4f66-a670-aa7547e34453 (Notify)
Client Characteristic Config: 00002902-0000-1000-8000-00805f9b34fb (CCCD)
```

#### 1.3 Flow of Packets Over BLE GATT
1. **Outbound (Phone -> Meshtastic Node):**
   - Domain `MeshPacket` converted via `toMeshtasticProto()` into `MeshProtos.MeshPacket`.
   - Packet encapsulated in `MeshProtos.ToRadio.newBuilder().setPacket(packet).build()`.
   - Mutex-guarded write to `ToRadio` characteristic (`BluetoothGatt.writeCharacteristic`).
   - Awaits `onCharacteristicWrite` callback within 5,000ms timeout window.
2. **Inbound (Meshtastic Node -> Phone):**
   - Transceiver receives LoRa RF packet and raises notification on `FromNum` characteristic.
   - Android client receives `onCharacteristicChanged` on `FromNum`, immediately dispatching `gatt.readCharacteristic(fromRadioChar)`.
   - Payload parsed as `MeshProtos.FromRadio.parseFrom(bytes)`.
   - Packet extracted, mapped to domain `MeshPacket`, and emitted onto `incomingPackets` flow into `MeshRouter`.

#### 1.4 Addressing & Protobuf Determinism
- **Node Number Mapping:** Arbitrary device ID strings (e.g. `node-alpha-123`, `!28a12bc4`, public key callsigns) mapped via `deterministicNodeId()` using SHA-256 to uniform unsigned 32-bit integers (`uint32`).
- **Broadcast Address:** `finalDestId == MeshPacket.BROADCAST_DEST` maps strictly to `0xFFFFFFFF.toInt()` (`4294967295`).
- **Portnum Assignment:** Emergency and routed text packets assigned `Portnums.PortNum.TEXT_MESSAGE_APP`.

---

### 2. HARDWARE REQUIREMENTS & COMPATIBILITY SPECIFICATION

#### 2.1 Supported LoRa Transceiver Hardware Boards
| Board Architecture | Microcontroller | LoRa Transceiver | Target Frequency Bands | Recommended Firmware |
|---|---|---|---|---|
| **Heltec WiFi LoRa 32 V3** | ESP32-S3 (Dual-core LX7) | Semtech SX1262 | US915 / EU868 / IN865 | Meshtastic v2.5.4+ |
| **LilyGO T-Beam v1.1 / v1.2** | ESP32 (Dual-core Xtensa) | Semtech SX1262 / SX1276 | US915 / EU868 / IN865 | Meshtastic v2.5.4+ |
| **LilyGO T-Echo** | Nordic nRF52840 | Semtech SX1262 | US915 / EU868 / IN865 | Meshtastic v2.5.4+ |
| **RAKwireless WisBlock 4631** | Nordic nRF52840 | Semtech SX1262 | US915 / EU868 / IN865 | Meshtastic v2.5.4+ |
| **Station G2 / Mesh Device** | ESP32-S3 | Semtech SX1262 (30dBm PA) | US915 / EU868 / IN865 | Meshtastic v2.5.4+ |

#### 2.2 Android Test Devices
1. **Primary Tactical Device (Android 15 / 16 KB Page-Size Kernel):**
   - Hardware: Google Pixel 8 / 9 Pro (Tensor G3/G4)
   - OS: Android 15 (VanillaIceCream / V), Build AP3A or later
   - Developer Option: 16 KB Page-Size kernel enabled (`PAGE_SIZE = 16384`)
   - Role: Validates 16 KB ELF load compatibility, MediaPipe Gemma 3 INT4 inference, and BLE central driver.
2. **Secondary Responder Device (Standard 4 KB Page-Size Kernel):**
   - Hardware: Samsung Galaxy S23 / S24 or Pixel 7
   - OS: Android 13 or 14 (API 33/34)
   - Role: Validates inter-device BLE Nearby Connections and peer acknowledgement reception.

#### 2.3 RF & Lab Test Equipment
- **Faraday Bag / RF Shielding Enclosure:** Ramsey STE3000B or Mission Darkness TitanRF box to isolate nodes during offline outbox tests.
- **RF Coaxial Attenuator:** 30dB / 40dB SMA attenuator (50 ohm, DC-3GHz) for benchtop multi-hop simulation without RF overload.
- **USB Power Profiler / Current Meter:** Nordic Power Profiler Kit II (PPK2) to verify idle current during background mesh advertising.

---

### 3. REPEATABLE SOS HARDWARE TEST PROCEDURES

#### Procedure HIL-01: End-to-End Over-the-Air SOS Delivery (Phone A -> Node A -> Node B -> Phone B)
1. **Pre-Conditions:** Phone A paired via BLE to Meshtastic Node A. Phone B paired via BLE to Meshtastic Node B. Node A and Node B tuned to identical LoRa channel (Default Emergency, Slot 20, Spread Factor 11, Bandwidth 250kHz).
2. **Execution:**
   - On Phone A, trigger distress toggle in `SosScreen.kt`.
   - Observe `SosDeliveryState` transition: `IDLE` -> `CREATED` -> `TRANSMITTING`.
   - Verify Node A OLED displays TX packet icon with payload ID.
   - Node B receives packet over RF airwaves, verifies CRC, and alerts `FromNum` characteristic over BLE to Phone B.
   - Phone B receives `FromRadio` payload, instantiates emergency banner, and synthesizes `PacketType.ACK`.
   - Node B transmits ACK back to Node A over LoRa airwaves.
   - Node A delivers ACK over BLE to Phone A.
3. **Pass Criteria:**
   - Phone A `SosDeliveryState` transitions to `PEER_ACKNOWLEDGED`.
   - Packet ID on Phone A matches received incident ID on Phone B.
   - Total round-trip latency $\le 8.5$ seconds under direct line-of-sight.

#### Procedure HIL-02: Offline Distress Beacon Queuing & Outbox Recovery
1. **Pre-Conditions:** Phone A disconnected from all BLE nodes and Nearby peers (Airplane Mode toggled ON for radios; or Meshtastic node powered off).
2. **Execution:**
   - On Phone A, trigger SOS broadcast.
   - Verify `nearbyRepository.getConnectedPeers()` returns empty map.
3. **Pass Criteria:**
   - Phone A displays amber indicator with status `QUEUED_OFFLINE`. Never displays `SENT`.
   - Distress record persists in Room database (`sos_packets` table, `status = 'QUEUED_OFFLINE'`).
   - Phone A power-cycled or process terminated (`adb shell am force-stop com.meshlink.app`).
   - Launch app: `SosViewModel.init` queries Room database, recovers unacknowledged beacon, and restores `QUEUED_OFFLINE` state without data loss.

#### Procedure HIL-03: Peer Reconnection During Active Outbox
1. **Pre-Conditions:** Phone A in `QUEUED_OFFLINE` state with active distress beacon in Room outbox.
2. **Execution:**
   - Power on Meshtastic Node A or bring Phone B into Bluetooth range.
   - Nearby Connections / BLE discovers peer and establishes connection.
3. **Pass Criteria:**
   - `nearbyRepository.connectionStates` emits `ConnectionState.CONNECTED`.
   - Phone A immediately awakens transmission loop without manual user intervention.
   - `SosDeliveryState` updates from `QUEUED_OFFLINE` to `TRANSMITTING`, and `SENT` status is recorded.

#### Procedure HIL-04: Replay Attack & Duplicate Transmission Suppression
1. **Pre-Conditions:** Software SDR (HackRF / RTL-SDR) or test node configured to capture and replay a transmitted LoRa packet with identical `id` and `messageId` 10 seconds later.
2. **Execution:**
   - Replay captured packet onto mesh airwaves.
3. **Pass Criteria:**
   - `SeenMessageCache.isAlreadySeen()` intercepts duplicate `messageId`.
   - Duplicate packet is discarded immediately; no duplicate incident created in Room database.

#### Procedure HIL-05: Cryptographic ACK Correlation & Mismatched ACK Rejection
1. **Pre-Conditions:** Node A actively broadcasting distress beacon `UUID-ALPHA-99`.
2. **Execution:**
   - Inject forged ACK packet with content `UUID-BOGUS-00` targeting Node A.
   - Observe Phone A delivery status.
   - Inject authentic ACK packet with content `UUID-ALPHA-99`.
3. **Pass Criteria:**
   - Forged ACK rejected; Phone A remains in `TRANSMITTING` / `QUEUED_OFFLINE`.
   - Authentic ACK accepted; Phone A updates to `PEER_ACKNOWLEDGED` and terminates retry loop.

#### Procedure HIL-06: Multi-Hop Routing & TTL Expiration
1. **Pre-Conditions:** Three hardware nodes arranged linearly: Node A (Origin) $\leftrightarrow$ Node B (Relay) $\leftrightarrow$ Node C (Destination). Node A out of direct range of Node C.
2. **Execution:**
   - Dispatch routed message from Node A with `maxHops = 3`.
   - Observe Node B decrementing hop count / incrementing hop counter and forwarding to Node C.
   - Dispatch routed message with `maxHops = 1`.
3. **Pass Criteria:**
   - Message with `maxHops = 3` successfully delivered to Node C.
   - Message with `maxHops = 1` dropped by Node B with TTL exceeded log; never forwarded to Node C.

---

### 4. DATA LOGGING & TELEMETRY PROTOCOL

All physical HIL validation sessions must capture structured logs via Android Debug Bridge (ADB):

```bash
adb logcat -v time -s "SosViewModel:*" "MeshtasticBleTransport:*" "NearbyRepositoryImpl:*" "MeshRouter:*" "AppDatabase:*" > hil_validation_session_$(date +%Y%m%d_%H%M%S).log
```

Key fields required in telemetry logs:
- `packet_id`: Unique 32-bit integer and UUID string.
- `timestamp_tx_ms`: System clock timestamp at transmission dispatch.
- `transport_type`: `NEARBY_BLE` or `MESHTASTIC`.
- `rssi_dbm`: Received Signal Strength Indicator if reported.
- `snr_db`: Signal-to-Noise Ratio (LoRa).
- `delivery_state`: Canonical `SosDeliveryState`.
- `ack_latency_ms`: Elapsed time between initial broadcast and verified peer ACK.
