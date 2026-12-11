# Physical LoRa / Meshtastic Hardware Validation Checklist

**Status:** `NOT RUN` *(Prepared for owner physical-hardware execution — zero RF/RSSI/SNR values fabricated or inferred.)*  
**Hardware Needed:** 2+ Android phones running Nexus Support (`Settings -> Hardware -> Use Meshtastic LoRa = ON`) + 2 paired Meshtastic-compatible LoRa radios (USB-OTG serial or Bluetooth BLE GATT).

---

## 1. Radio Pre-Flight & Safety Rules
1. Confirm LoRa radio region/frequency complies strictly with local regulations (`IN865`, `US915`, `EU868`, etc.) and antennas are attached **before** powering transmitters.
2. Disable Nearby Connections (`Settings -> Use Nearby = OFF`) OR walk phones beyond Wi-Fi/BLE range so packets traverse **LoRa RF only**.
3. Start host log capture:
   ```bash
   ./scripts/hw_validation/capture_mesh_logs.sh --label lora-rf --duration 300
   ```

---

## 2. LoRa Hardware Matrix

| # | Test Case | Expected Behavior & Verifiable Evidence | Status | Observed RSSI / SNR / Notes |
|---|---|---|---|---|
| 1 | **Radio discovery & capability bind** | `MeshtasticTransport` binds to physical LoRa node via Bluetooth/USB serial without crash; UI reflects active LoRa link status | `NOT RUN` | — |
| 2 | **Short-range LoRa SOS TX -> RX (`uuid` preserved)** | `Phone-A` selects LoRa uplink and triggers SOS -> `Phone-B` receives packet over RF preserving `sos.uuid`, severity, emergency category, and coordinates (or null when GPS off) | `NOT RUN` | — |
| 3 | **Direct `ROUTED_CHAT` over LoRa** | `Phone-A` sends direct chat message to `Phone-B` over LoRa (`ROUTED_CHAT`) -> `Phone-B` decrypts/displays exact message without corruption | `NOT RUN` | — |
| 4 | **Non-line-of-sight range & duty-cycle check** | Separate radios across >= 500 m urban / obstructed path; verify bounded retries without flooding RF channel or starving battery | `NOT RUN` | — |
| 5 | **Compact Protobuf v1 payload fit** | Confirm transmitted SOS LoRa payload stays within `<= 180` bytes target when encoded via `PROTO_V1` | `NOT RUN` | — |
| 6 | **Hybrid Gateway bridge (`A --LoRa--> B --HTTPS--> Backend`)** | With cellular OFF on `Phone-A` and ON at gateway `Phone-B`, verify `Phone-B` receives LoRa SOS (`gateway_device_id = B`, `senderId = A`) and syncs cleanly to command console | `NOT RUN` | — |
| 7 | **Disconnect & radio power-cycle recovery** | Power off LoRa radio on `Phone-B` -> power back ON -> app recovers transport without rebooting phone | `NOT RUN` | — |
