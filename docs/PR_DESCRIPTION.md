# Pull Request: Offline Nearby SOS Hardening, Full-Stack Admin Dispatch Upgrade & Release Readiness (`m3-15-to-m3-24-production`)

## Summary
Upgrades **Nexus Support** across Android, FastAPI backend, React command console, CI/CD, and release documentation while preserving every security invariant (AES-256-GCM payload encryption, manual peer verification, 300s replay cache, authenticated ACK, multi-tenant isolation, RBAC, and the frozen OpenAPI baseline).

### Key Changes
1. **Two-Phone Offline Nearby Connections SOS (`core/mesh`, `:app`):**
   - Extracted `NearbyClient` + `GoogleNearbyClient` + test-only `FakeNearbyClient` (`@VisibleForTesting`).
   - Enforced AES-256-GCM encryption on SOS & ACK, manual authentication digit verification, persistent `sos_packets` on receiver, structured `NexusMesh` logging, user-friendly `NearbyErrorMapper` recovery prompts, and debug-only `DiagnosticsScreen`.
2. **Backend Admin, Provenance & Multi-Tenant Hardening (`cloud/backend`):**
   - Fixed `AlertConnectionManager` shadowing in `main.py` and eliminated asyncio worker-thread deadlock in `alert_manager.py` / `outbox_publisher.py`.
   - Added backward-compatible provenance fields (`originChannel`, `gatewayDeviceId`, `relayDeviceId`, `meshAckAt`) + Alembic migration `9c3d5e72f4a1`.
   - Fixed tenant isolation in `devices.py` (`organization_id == actor.organization_id`) and added `app/api/v1/admin.py`: system health (`/api/v1/admin/health`), 6-step status chain (`/status-chain`), reassign (`/reassign`), escalate & timeout watchdog (`/escalate`, `/admin/escalations/check`), close with notes (`/close`), tenant-scoped user/role management (`/admin/users`), and filtered CSV-exportable audit logs (`/admin/audit-logs`, `/export`).
3. **Web & Android Admin Panels (`cloud/frontend`, `app/ui/admin`):**
   - Web dispatch console upgraded with <3s live SOS alert audio + `NEW` unread counter, WS drop REST backfill & `uuid` dedupe, high-contrast Sunlight mode (`data-theme="sunlight"`), Health / Devices & Users / Audit Log workspaces, `>= 44px` touch targets, keyboard/dialog semantics, zero-fabrication telemetry, and responsive `390x844` / `768` / `1440` layouts.
   - Android `AdminDashboardScreen` & `AdminDashboardViewModel` mirroring incidents, provenance, status chains, responder dispatch, escalation, and health with `>= 48dp` touch targets.
4. **CI, Docs & Release Prep:**
   - Updated `.github/workflows/ci.yml` (`m3-15-to-m3-24-production` trigger, explicit `VITE_*` build env vars, and secret scan).
   - Consolidated docs (`docs/archive/`, `docs/EVIDENCE_INDEX.md`, `docs/RELEASE_CHECKLIST.md`, `scripts/DEMO_5_MIN.md`, updated `scripts/seed_demo.py`, `CHANGELOG.md`, `STATE.md`).

## Verification & Known Gaps
- See `STATE.md`, `docs/EVIDENCE_INDEX.md`, and `docs/evidence/admin_panel_2026-11-28/` for full test logs and Playwright desktop/tablet/mobile screenshots.
- **Not tested in this host session (hardware/ops external):** Two-phone physical Nearby Connections SOS (`docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md`), 3+ device multi-hop RF, physical LoRa radios, and release keystore signing (`docs/RELEASE_CHECKLIST.md`).
