# NEXUS-SUPPORT (RESCUEMESH / MESHLINK)
## SOS DELIVERY LIFECYCLE & SAFETY INVARIANT TEST MATRIX

**DOCUMENT CLASSIFICATION:** LIFE-CRITICAL EMERGENCY PROTOCOL TEST MATRIX  
**VERSION:** 2.0.0 (Phase 11 Physical Verification Update)  
**EVALUATION DATE:** November 25, 2026  
**EVALUATED BUILD COMMIT:** `22209cd`  
**BASE BRANCH:** `release/production-readiness` (SHA `4071a84`)  
**ACTIVE UPGRADE BRANCH:** `upgrade/reliability-and-product-quality`  

---

### 1. SOS CANONICAL STATE MACHINE SPECIFICATION

The SOS delivery lifecycle is governed by strict deterministic state transitions:

```
                  ┌──────────────┐
                  │     IDLE     │
                  └──────┬───────┘
                         │ User activates distress trigger (Hold to Send)
                         ▼
                  ┌──────────────┐
                  │   CREATED    │ (Local entity persisted in Room SQLCipher DB)
                  └──────┬───────┘
                         │ Inspect nearbyRepository.getConnectedPeers()
          ┌──────────────┴──────────────┐
          │ (0 peers connected)         │ (>= 1 peer connected)
          ▼                             ▼
   ┌──────────────┐              ┌──────────────┐
   │QUEUED_OFFLINE│              │ TRANSMITTING │
   └──────┬───────┘              └──────┬───────┘
          │ Peer connected              │ Send packet via transport
          │ (reactive trigger)          ▼
          └─────────────────────►┌──────────────┐
                                 │SENT_TO_TRANS │
                                 └──────┬───────┘
                                        │ Forwarded by relay
                                        ▼
                                 ┌──────────────┐
                                 │  DELIVERED   │
                                 └──────┬───────┘
                                        │ Authenticated peer ACK received
                                        ▼
                                 ┌──────────────┐
                                 │ PEER_ACK'D   │
                                 └──────────────┘
```

---

### 2. THE THREE-TIER ACK ARCHITECTURE (STRICT DISAMBIGUATION)

A critical failure mode in emergency mesh engineering is conflating local radio transport buffers with true end-to-end delivery. Nexus Support enforces an explicit 3-Tier Acknowledgement Architecture:

```
[Phone A] ──(Tier 1: BLE Write)──► [Node A] ──(Tier 2: LoRa Hop ACK)──► [Node B] ──► [Phone B]
   │                                                                                     │
   │◄───────────────── (Tier 3: End-to-End Application SOS ACK) ────────────────────────┘
```

| ACK Tier | Level / Layer | Generating Component | Verification Method | Meaning & Allowed System State |
|---|---|---|---|---|
| **Tier 1: Local BLE Write Confirmation** | Local Link Layer | Phone's Android BLE Stack (`BluetoothGattCallback.onCharacteristicWrite`) | Status `GATT_SUCCESS` (0) on `ToRadio` characteristic | **Buffer Ingestion Only:** Packet transferred to ESP32 local FIFO ring buffer. **NEVER indicates transmission over airwaves or delivery.** Packet remains `QUEUED` / `TRANSMITTING`. |
| **Tier 2: Meshtastic Transport Hop ACK** | LoRa MAC / Routing Layer | Next-hop LoRa hardware node (Meshtastic firmware) | Radio link ACK packet (`PortNum.ROUTING_APP` or LoRa MAC ACK) | **Hop-by-Hop Link Success:** Confirms physical RF reception by immediate neighbor node. Does NOT confirm remote recipient phone received or rendered the emergency beacon. |
| **Tier 3: End-to-End Application SOS ACK** | Application / Session Layer | Recipient Handset / Responder App (`MeshRouter.kt` on Phone B) | Incoming packet of `PacketType.ACK` with payload `content == activeSosMessageId` | **Life-Critical Receipt Confirmed:** Destination handset received, decrypted, and displayed the distress beacon. Only this transitions `SosViewModel._deliveryStatus` to `PEER_ACKNOWLEDGED` and updates Room DB to `ACKNOWLEDGED`. |

> [!CAUTION]
> **Safety Invariant:** An SOS beacon must NEVER be marked as acknowledged based solely on a Tier 1 BLE write or a Tier 2 radio hop ACK. Only a Tier 3 authenticated Application ACK matching `activeSosMessageId` may transition the UI to `PEER_ACKNOWLEDGED`.

---

### 3. CORE SAFETY INVARIANTS & VERIFICATION MATRIX

| Invariant ID | Safety Rule / Invariant Description | Implementation Location | Verification Evidence | Status |
|---|---|---|---|---|
| **INV-SOS-01** | **Persistence Before Transmission:** SOS beacon must be committed to durable SQLite storage (`sos_packets`) prior to any network or BLE radio dispatch. | `SosViewModel.kt:287` (`sosRepository.enqueueSos`) | Unit test: `SosViewModelTest.test_toggleSos_createsPendingPacketAndStartsBroadcasting` | **AUTOMATED-VERIFIED** |
| **INV-SOS-02** | **Truth in Delivery (Zero Peers = Queued):** When 0 mesh peers are connected, delivery state must be reported as `QUEUED_OFFLINE`. It must NEVER be represented as `SENT`. | `SosViewModel.kt:318`, `SosPacketData.kt:31` | Unit test & **Motorola Edge 50 Pro on-device trial**: logcat verified `hasPeers=false`, state set to `QUEUED_OFFLINE` | **HARDWARE-ON-DEVICE-VERIFIED** |
| **INV-SOS-03** | **Reactive Reconnection Trigger:** When a peer transitions to `ConnectionState.CONNECTED`, queued offline beacons must immediately re-awaken transmission. | `SosViewModel.kt:129` (`connectionStates.collect`) | Unit test: `SosViewModelTest.test_peer_reconnection_triggers_retry_of_queued_sos` | **AUTOMATED-VERIFIED** |
| **INV-SOS-04** | **Transport Failure Resilience:** Exceptions during transmission do not abort loop; bounded exponential backoff retries dispatch up to 5 times. | `SosViewModel.kt:334` | **Motorola Edge 50 Pro on-device trial**: 5 consecutive retries observed with jitter (2.5s -> 16.3s) | **HARDWARE-ON-DEVICE-VERIFIED** |
| **INV-SOS-05** | **Process Death & Reboot Recovery:** Unacknowledged active beacons in durable storage are recovered upon ViewModel/App restart. | `SosViewModel.kt:111` (`sosRepository.getActiveLocalSos`) | Unit test & **Motorola Edge 50 Pro on-device trial**: `am force-stop` followed by app restart restored outbox from `meshlink.db` | **HARDWARE-ON-DEVICE-VERIFIED** |
| **INV-SOS-06** | **Deduplication & Replay Protection:** Replayed or duplicated incoming packets with identical UUIDs are suppressed by the Room primary key and `SeenMessageCache`. | `SeenMessageCache.kt:50`, `SosRepositoryImpl.kt:42` | Unit test: `HardwareInTheLoopPacketLifecycleTest.test_deduplication_seenMessageCache_dropsReplay` | **AUTOMATED-VERIFIED** |
| **INV-SOS-07** | **Cryptographic ACK Correlation:** Peer ACKs must match `packet.content == activeSosMessageId`. Forged or mismatched ACKs are ignored. | `SosViewModel.kt:93`, `MeshRouter.kt:345` | Unit test: `HardwareInTheLoopPacketLifecycleTest.test_ackCorrelation_matchingMessageIdAcknowledges_mismatchIgnored` | **AUTOMATED-VERIFIED** |
| **INV-SOS-08** | **Decoupled Cloud Sync:** Cloud synchronization state (`synced: Boolean`) tracks gateway upload and is strictly decoupled from mesh `PEER_ACKNOWLEDGED`. | `SosPacketEntity.kt:32`, `SosRepositoryImpl.kt` | Unit test: `SosRepositoryImplTest.test_cloudSync_independentFromPeerAck` | **AUTOMATED-VERIFIED** |
| **INV-SOS-09** | **P10 Priority Preemption:** Emergency SOS packets are assigned priority 10 and strictly preempt routine CHAT (priority 0) and LOCATION (priority 5) traffic. | `MeshRouter.kt:256`, `MeshRouter.kt:574` | Unit test: `SafetyInvariant7MeshPriorityQueueTest.test_sosPreemptsRoutineChat` | **AUTOMATED-VERIFIED** |
| **INV-SOS-10** | **Multi-Hop HopLimit Enforcement:** Forwarded packets increment hopCount; when `hopCount >= maxHops`, the packet is dropped to prevent routing loops. | `MeshRouter.kt:320`, `MeshtasticTransport.kt:103` | Unit test: `HardwareInTheLoopPacketLifecycleTest.test_multihopHopLimitEnforcement_dropsExpiredPackets` | **AUTOMATED-VERIFIED** |

---

### 4. DETAILED TEST CASE MATRIX & PHYSICAL DEVICE VALIDATION

| Case ID | Initial State | Trigger / Event | Expected State Transition | Database State | Automated Evidence | Physical Verification Status |
|---|---|---|---|---|---|---|
| **TC-SOS-01** | `IDLE` | User toggles SOS button | `IDLE` -> `CREATED` -> `TRANSMITTING` | `status = 'SENT'` | `SosViewModelTest` | **IMPLEMENTED-PENDING-DEVICE** (Awaits physical BLE peer) |
| **TC-SOS-02** | `IDLE` | User holds SOS button (0 peers in range) | `IDLE` -> `CREATED` -> `QUEUED_OFFLINE` | `status = 'QUEUED_OFFLINE'` | `SosViewModelTest` | **HARDWARE-ON-DEVICE-VERIFIED** (Verified on Motorola Edge 50 Pro; amber badge displayed, logged `hasPeers=false`) |
| **TC-SOS-03** | `QUEUED_OFFLINE` | Peer comes into range; `ConnectionState.CONNECTED` | `QUEUED_OFFLINE` -> `TRANSMITTING` | `status = 'SENT'` | `SosViewModelTest` | **IMPLEMENTED-PENDING-DEVICE** (Awaits physical BLE peer connection) |
| **TC-SOS-04** | `TRANSMITTING` | Remote peer receives packet and transmits Tier 3 ACK | `TRANSMITTING` -> `PEER_ACKNOWLEDGED` | `status = 'ACKNOWLEDGED'` | `SosViewModelTest` | **IMPLEMENTED-PENDING-DEVICE** (Awaits Phone B recipient on bench) |
| **TC-SOS-05** | `TRANSMITTING` | Attacker injects forged ACK with wrong UUID | Remains `TRANSMITTING` | `status = 'SENT'` | `HardwareInTheLoopTest` | **AUTOMATED-VERIFIED** (Mismatch dropped; retry continues) |
| **TC-SOS-06** | `TRANSMITTING` | 5 retry attempts fail without peer ACK | `TRANSMITTING` -> `FAILED` | `status = 'FAILED'` | `SosViewModelTest` | **HARDWARE-ON-DEVICE-VERIFIED** (5-attempt backoff executed on Motorola Edge 50 Pro) |
| **TC-SOS-07** | `QUEUED_OFFLINE` | Android OS kills process (`am force-stop`) | OS restarts app; `SosViewModel.init` queries Room | Restores `QUEUED_OFFLINE` | `SosViewModelTest` | **HARDWARE-ON-DEVICE-VERIFIED** (Verified on Motorola Edge 50 Pro; encrypted outbox restored without corruption) |
| **TC-SOS-08** | `TRANSMITTING` | User explicitly taps "Cancel Distress Beacon" | `TRANSMITTING` -> `CANCELLED` -> `IDLE` | `status = 'CANCELLED'` | `SosViewModelTest` | **AUTOMATED-VERIFIED** (Broadcast job cancelled cleanly) |
| **TC-SOS-09** | `TRANSMITTING` | High-volume chat background traffic in progress | SOS packet queued ahead of all chat packets | Priority 10 enforced | `SafetyInvariant7Test` | **AUTOMATED-VERIFIED** (SOS preempts CHAT in `MeshRouter`) |
| **TC-SOS-10** | `TRANSMITTING` | Duplicate packet relayed back by echo node | Dropped silently by `SeenMessageCache` | No duplicate entity | `HardwareInTheLoopTest` | **AUTOMATED-VERIFIED** (`SeenMessageCache` drops replayed packet ID) |
