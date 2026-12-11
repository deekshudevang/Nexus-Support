# Multi-Hop Physical Validation Checklist (3+ Android Devices)

**Status:** `NOT RUN` *(Prepared for owner physical-hardware execution — DO NOT mark passed from JVM/Robolectric simulations.)*  
**Prerequisites:** 3 physical Android devices (`Phone-A`, `Phone-B`, `Phone-C`), `adb` installed, `scripts/hw_validation/capture_mesh_logs.sh` (or `.ps1`) running before triggers.

---

## 1. Physical RF Isolation Setup
1. Install identical staging or signed release APK across `Phone-A`, `Phone-B`, and `Phone-C`.
2. Disable Mobile Data and Wi-Fi internet access on all 3 devices (keep Bluetooth, Wi-Fi radio toggle, and Location Services **ON**).
3. Physically separate `Phone-A` and `Phone-C` (~30–60 m / concrete wall) so **A and C cannot directly discover each other**, while placing `Phone-B` in the middle so `Phone-A <-> Phone-B` and `Phone-B <-> Phone-C` both connect via Nearby Connections (`Strategy.P2P_CLUSTER`).
4. Confirm in UI **Discovery** tab: `Phone-A` lists **only** `Phone-B`; `Phone-C` lists **only** `Phone-B`; `Phone-B` shows both `Phone-A` and `Phone-C` authenticated (`6-digit SAS` matched / QR verified).
5. Start log capture:
   ```bash
   ./scripts/hw_validation/capture_mesh_logs.sh --label multihop --duration 180
   ```

---

## 2. Multi-Hop Execution Matrix

| # | Test Case | Expected Behavior & Verifiable Evidence | Status | Device Logs / Notes |
|---|---|---|---|---|
| 1 | **Verify A <-> C non-adjacency** | Neither `Phone-A` nor `Phone-C` discovers each other directly (`Peers in range` shows only `Phone-B`) | `NOT RUN` | — |
| 2 | **Live 2-hop relay (`A -> B -> C`)** | `Phone-A` triggers SOS -> `Phone-B` logs `DECRYPT_OK`, re-encrypts link payload (`hopCount=1`), relays to `Phone-C`; `Phone-C` displays verified alert (`hopCount=1`, `routeHistory` includes `A`, `B`) | `NOT RUN` | — |
| 3 | **Store-and-forward carry across disconnect** | Turn Airplane Mode ON at `Phone-C` (or walk C out of range). `Phone-A` sends a new SOS -> arrives at `Phone-B` with 0 downstream peers -> persisted in `pending_messages` (`B`). Walk `Phone-C` back into range of `Phone-B` -> reconnect + ECDH handshake flushes SOS to `Phone-C` | `NOT RUN` | — |
| 4 | **Loop & duplicate suppression (`SeenMessageCache`)** | Re-connect `Phone-A` near `Phone-C` directly -> `Phone-B` and `Phone-C` log `REPLAY_DROPPED`, zero duplicate alerts in Room | `NOT RUN` | — |
| 5 | **Multi-hop Hop-ACK return (`C -> B -> A`)** | `Phone-C` returns `PacketType.ACK` -> `Phone-B` forwards ACK to `Phone-A` -> `Phone-A` SOS transitions to `Hop-ACK` / `ACKNOWLEDGED` | `NOT RUN` | — |
| 6 | **Opportunistic Gateway Upload (when `C` regains cellular/Wi-Fi)** | Enable internet on `Phone-C` only -> `GatewaySyncWorker` uploads relayed SOS via pinned TLS (`X-Device-Id = C`, `originId = A`) -> backend returns `Gateway-ACK` -> console displays incident with real GPS/null coords | `NOT RUN` | — |
| 7 | **Process death on relay (`B`)** | Force-stop app on `Phone-B` while carrying `Phone-A`'s offline SOS -> swipe/reopen `Phone-B` -> bring `Phone-C` in range -> carried SOS still flushes from `pending_messages` | `NOT RUN` | — |
