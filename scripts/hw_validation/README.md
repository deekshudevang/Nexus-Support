# Hardware Validation Kit

This directory contains log capture helpers for physical multi-device Android testing.
**None of these checklists are automated or passed in CI — owner hardware execution is required before v1.0 launch.**

## Checklists
1. **Two-Device Nearby SOS & ACK:** [`docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md`](../../docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md) (`NOT TESTED`)
2. **Multi-Hop (3+ Phones) Relay & Store-and-Forward:** [`docs/testing/MULTI_HOP_CHECKLIST.md`](../../docs/testing/MULTI_HOP_CHECKLIST.md) (`NOT RUN`)
3. **Physical LoRa / Meshtastic RF Validation:** [`docs/testing/LORA_HARDWARE_CHECKLIST.md`](../../docs/testing/LORA_HARDWARE_CHECKLIST.md) (`NOT RUN`)

## Log Capture Commands
- **Linux / macOS / Git Bash:**
  ```bash
  ./scripts/hw_validation/capture_mesh_logs.sh --label two-device --duration 180
  ```
- **Windows PowerShell:**
  ```powershell
  .\scripts\hw_validation\capture_mesh_logs.ps1 -Label two-device -DurationSec 180
  ```
- **Dry Run (validate options without attached phones):**
  ```bash
  ./scripts/hw_validation/capture_mesh_logs.sh --dry-run
  ```
