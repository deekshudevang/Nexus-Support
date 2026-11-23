# NEXUS-SUPPORT (RESCUEMESH / MESHLINK)
## SOS DELIVERY LIFECYCLE & SAFETY INVARIANT TEST MATRIX

**DOCUMENT CLASSIFICATION:** LIFE-CRITICAL EMERGENCY PROTOCOL TEST MATRIX  
**VERSION:** 1.0.0  
**EVALUATION DATE:** November 23, 2026  
**EVALUATED BUILD COMMIT:** `fcd33f8`  
**BASE BRANCH:** `release/production-readiness` (SHA `4071a84`)  
**ACTIVE UPGRADE BRANCH:** `upgrade/reliability-and-product-quality`  

---

### 1. SOS CANONICAL STATE MACHINE SPECIFICATION

The SOS delivery lifecycle is governed by strict deterministic state transitions:

```
                  ┌──────────────┐
                  │     IDLE     │
                  └──────┬───────┘
                         │ User activates distress trigger
                         ▼
                  ┌──────────────┐
                  │   CREATED    │ (Local entity persisted in Room DB)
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

### 2. CORE SAFETY INVARIANTS & VERIFICATION MATRIX

| Invariant ID | Safety Rule / Invariant Description | Implementation Location | Automated Test Hook | Status |
|---|---|---|---|---|
| **INV-SOS-01** | **Persistence Before Transmission:** SOS beacon must be committed to durable SQLite storage (`sos_packets`) prior to any network or BLE radio dispatch. | `SosViewModel.kt:268` (`sosRepository.enqueueSos`) | `SosViewModelTest.test_toggleSos_createsPendingPacketAndStartsBroadcasting` | **AUTOMATED-VERIFIED** |
| **INV-SOS-02** | **Truth in Delivery (Zero Peers = Queued):** When 0 mesh peers are connected, delivery state must be reported as `QUEUED_OFFLINE`. It must NEVER be represented as `SENT`. | `SosViewModel.kt:299`, `SosPacketData.kt:31` | `SosViewModelTest.test_sos_queued_offline_when_no_peers_connected` | **AUTOMATED-VERIFIED** |
| **INV-SOS-03** | **Reactive Reconnection Trigger:** When a peer transitions to `ConnectionState.CONNECTED`, queued offline beacons must immediately re-awaken transmission. | `SosViewModel.kt:129` (`connectionStates.collect`) | `SosViewModelTest.test_peer_reconnection_triggers_retry_of_queued_sos` | **AUTOMATED-VERIFIED** |
| **INV-SOS-04** | **Transport Failure Resilience:** Exceptions thrown during physical transmission do not delete or invalidate the beacon; bounded exponential backoff retries dispatch. | `SosViewModel.kt:306`, `SosViewModel.kt:319` | `SosViewModelTest.test_transportException_doesNotAbortLoop` | **AUTOMATED-VERIFIED** |
| **INV-SOS-05** | **Process Death & Reboot Recovery:** Unacknowledged active beacons in durable storage are recovered and re-broadcast upon ViewModel/App restart. | `SosViewModel.kt:111` (`sosRepository.getActiveLocalSos`) | `SosViewModelTest.test_processRecovery_restoresActiveSos` | **AUTOMATED-VERIFIED** |
| **INV-SOS-06** | **Deduplication & Replay Protection:** Replayed or duplicated incoming packets with identical UUIDs are suppressed by the Room primary key and `SeenMessageCache`. | `SeenMessageCache.kt:50`, `SosRepositoryImpl.kt:42` | `HardwareInTheLoopPacketLifecycleTest.test_deduplication_seenMessageCache_dropsReplay` | **AUTOMATED-VERIFIED** |
| **INV-SOS-07** | **Cryptographic ACK Correlation:** Peer ACKs must match `packet.content == activeSosMessageId`. Forged or mismatched ACKs are ignored. | `SosViewModel.kt:92`, `MeshRouter.kt:341` | `HardwareInTheLoopPacketLifecycleTest.test_ackCorrelation_matchingMessageIdAcknowledges_mismatchIgnored` | **AUTOMATED-VERIFIED** |
| **INV-SOS-08** | **Decoupled Cloud Sync:** Cloud synchronization state (`synced: Boolean`) tracks gateway upload and is strictly decoupled from mesh `PEER_ACKNOWLEDGED`. | `SosPacketEntity.kt:32`, `SosRepositoryImpl.kt` | `SosRepositoryImplTest.test_cloudSync_independentFromPeerAck` | **AUTOMATED-VERIFIED** |
| **INV-SOS-09** | **P10 Priority Preemption:** Emergency SOS packets are assigned priority 10 and strictly preempt routine CHAT (priority 0) and LOCATION (priority 5) traffic. | `MeshRouter.kt:256`, `MeshRouter.kt:574` | `SafetyInvariant7MeshPriorityQueueTest.test_sosPreemptsRoutineChat` | **AUTOMATED-VERIFIED** |
| **INV-SOS-10** | **Multi-Hop HopLimit Enforcement:** Forwarded packets increment hopCount; when `hopCount >= maxHops`, the packet is dropped to prevent routing loops. | `MeshRouter.kt:320`, `MeshtasticTransport.kt:103` | `HardwareInTheLoopPacketLifecycleTest.test_multihopHopLimitEnforcement_dropsExpiredPackets` | **AUTOMATED-VERIFIED** |

---

### 3. DETAILED TEST CASE MATRIX

| Case ID | Initial State | Trigger / Event | Expected State Transition | Database State | Automated Evidence | Physical Hardware Verification |
|---|---|---|---|---|---|---|
| **TC-SOS-01** | `IDLE` | User toggles SOS button | `IDLE` -> `CREATED` -> `TRANSMITTING` | `status = 'SENT'` | `SosViewModelTest` | Phone A starts BLE advertising; Node A OLED displays TX |
| **TC-SOS-02** | `IDLE` | User toggles SOS button (0 peers in range) | `IDLE` -> `CREATED` -> `QUEUED_OFFLINE` | `status = 'QUEUED_OFFLINE'` | `SosViewModelTest` | Amber status indicator displayed; no TX error thrown |
| **TC-SOS-03** | `QUEUED_OFFLINE` | Peer comes into range; `ConnectionState.CONNECTED` | `QUEUED_OFFLINE` -> `TRANSMITTING` | `status = 'SENT'` | `SosViewModelTest` | Automatic re-trigger without manual click |
| **TC-SOS-04** | `TRANSMITTING` | Remote peer receives packet and transmits ACK | `TRANSMITTING` -> `PEER_ACKNOWLEDGED` | `status = 'ACKNOWLEDGED'` | `SosViewModelTest` | Green verified checkmark; vibration haptic emitted |
| **TC-SOS-05** | `TRANSMITTING` | Attacker injects forged ACK with wrong UUID | Remains `TRANSMITTING` | `status = 'SENT'` | `HardwareInTheLoopTest` | Forged ACK dropped; retry timer continues |
| **TC-SOS-06** | `TRANSMITTING` | 5 retry attempts fail without peer ACK | `TRANSMITTING` -> `FAILED` | `status = 'FAILED'` | `SosViewModelTest` | User informed of timeout; manual retry option available |
| **TC-SOS-07** | `QUEUED_OFFLINE` | Android OS kills process (`LowMemoryKiller`) | OS restores process; `SosViewModel.init` queries Room | Restores `QUEUED_OFFLINE` | `SosViewModelTest` | `adb shell am force-stop`; launch app restores outbox |
| **TC-SOS-08** | `TRANSMITTING` | User explicitly taps "Cancel Distress Beacon" | `TRANSMITTING` -> `CANCELLED` -> `IDLE` | `status = 'CANCELLED'` | `SosViewModelTest` | Advertisements cease; broadcast job cancelled |
| **TC-SOS-09** | `TRANSMITTING` | High-volume chat background traffic in progress | SOS packet queued ahead of all chat packets | Priority 10 enforced | `SafetyInvariant7Test` | SOS packet dispatched first across BLE characteristic |
| **TC-SOS-10** | `TRANSMITTING` | Duplicate packet relayed back by echo node | Dropped silently by `SeenMessageCache` | No duplicate entity | `HardwareInTheLoopTest` | Duplicate dropped; no repeated sound alert |
