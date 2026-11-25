# NEXUS-SUPPORT: ADMINISTRATIVE SURFACES SPECIFICATION (ANDROID + WEB)

**Document Classification:** UI/UX & Tactical Systems Architecture Specification  
**Version:** 1.0.0  
**Target:** Nexus-Support Emergency Mesh Communication Platform  
**Design Standard:** Emergency-First, Unslop Design System, Material 3 Jetpack Compose & Tailwind React  
**Branch:** `feature/admin-panel-upgrade`  
**Author:** Principal Android & React UI/UX Engineering Lead  

---

## 1. Executive Summary & Personas

### 1.1 Target Personas & Operational Context
1. **Field Administrator (Android Handset):**
   - **Environment:** Disaster ground zero, extreme outdoor conditions (rain, direct sunlight, smoke, high noise).
   - **Physical Constraints:** Wearing heavy rescue gloves, single-handed operation, adrenaline-induced motor inaccuracy.
   - **Top Tasks:**
     - T-1: Rapid Auth & Unlock via Biometrics / PIN ($\le 2$ taps/actions).
     - T-2: Situation-at-a-glance health check ($\le 1$ second inspection).
     - T-3: Incident Task Assignment status update ($\le 2$ taps with undo).
     - T-4: Transport toggling (Nearby BLE / Meshtastic LoRa) ($\le 2$ taps with confirmed tradeoff feedback).
     - T-5: Post-incident encrypted audit trail export ($\le 2$ taps).

2. **Incident Commander (Web Dispatch Console):**
   - **Environment:** Tactical Operations Center (TOC), vehicle-mounted laptop, or outdoor command tent.
   - **Physical Constraints:** Multi-monitor or narrow ruggedized laptop screen, bright sunlight glare, dense information triage.
   - **Top Tasks:**
     - T-1: Secure Operator Login with non-leaky validation.
     - T-2: High-priority incident triage (P10 Emergency filter & radius inspection).
     - T-3: Rapid unit dispatch with confirmation window ($\le 2$ clicks with undo).
     - T-4: Tactical radar situational inspection (clustering, filter, and accessible list view).
     - T-5: High-Contrast Sunlight Mode toggle for outdoor operations (1 click).

---

## 2. Information Hierarchy & 1-Second Glance Rule

Within **1 second of unlocking**, the administrator must immediately comprehend:
1. **Active Life-Critical Alerts:** Are there any unresolved P10 SOS distress beacons? (Crimson non-flashing unmissable banner).
2. **Mesh Network State:** Are we connected to radio peers? (`CONNECTED_PEERS / TOTAL_DISCOVERED` and `ACTIVE_MESH` vs `ISOLATED_NODE`).
3. **Hardware Uptime & Battery:** Genuine hardware clock elapsed time and honest battery telemetry.
4. **Pending Tactical Tasks:** Number of unassigned or unacknowledged dispatch actions.

```
┌─────────────────────────────────────────────────────────────┐
│ 🛡️ Tactical Administration             [ 2:45 Ext ] [ 🔒 ] │
├─────────────────────────────────────────────────────────────┤
│ 🚨 ACTIVE SOS: 2 Unresolved Distress Beacons in Range      │
├─────────────────────────────────────────────────────────────┤
│ [ UPTIME: 02:45:12 ]    [ PEERS: 3/5 ]    [ SOS: 2 P10 ]    │
├──────────────┬──────────────┬──────────────┬────────────────┤
│   OVERVIEW   │    NODES     │ ASSIGNMENTS  │     CONFIG     │
└──────────────┴──────────────┴──────────────┴────────────────┘
```

---

## 3. Shared Design Tokens (Android & Web)

To guarantee 100% visual and behavioral parity across native Android and web platforms:

### 3.1 Color Ramps & Contrast Ratios
- **Dark Neutral Ramp (Tactical Slate):**
  - Background Canvas: `#0B0F19` (Tailwind / Compose dark background)
  - Card & Surface: `#111827` (Elevation 1)
  - Elevated Container / Popover: `#1E293B` (Elevation 2)
  - Borders & Outlines: `#334155` (Subtle boundary)
- **High-Contrast Sunlight Ramp (Web Sunlight Mode):**
  - Background Canvas: `#F8FAFC`
  - Card & Surface: `#FFFFFF`
  - Elevated Container: `#F1F5F9`
  - Borders & Outlines: `#CBD5E1`
  - Text Primary: `#0F172A` (Contrast: `18.2 : 1` against `#F8FAFC`)
- **Semantic Status Signals (Triple-Encoded: Color + Icon + Label):**
  - **Critical / SOS:** Crimson `#EF4444` (Dark mode text) / `#B91C1C` (High-contrast surface, $\ge 4.5:1$ contrast against white). Icon: `AlertTriangle` / `ShieldAlert`.
  - **Healthy / Verified:** Emerald `#10B981` (Dark) / `#047857` (Sunlight). Icon: `CheckCircle`.
  - **Warning / Degraded:** Amber `#F59E0B` (Dark) / `#B45309` (Sunlight). Icon: `Clock` / `AlertCircle`.
  - **Informational / Action:** Sky Blue `#38BDF8` (Dark) / `#0284C7` (Sunlight). Icon: `Info` / `Activity`.

### 3.2 Typography & Spacing
- **Typography Scale:**
  - Display / Banner: `20sp` / `text-xl` (FontWeight.Bold)
  - Title Medium: `16sp` / `text-base` (FontWeight.SemiBold)
  - Body Text: `14sp` / `text-sm` (FontWeight.Normal)
  - Monospace Identifiers: `12sp` / `text-xs` (JetBrains Mono / Roboto Mono / font-mono) for UUIDs, MACs, coordinates.
- **Spatial Grid:** Strict 4px rhythm (`4dp`, `8dp`, `12dp`, `16dp`, `20dp`, `24dp`, `32dp`).
- **Touch & Click Boundaries:**
  - Android: Minimum `48dp x 48dp` touch targets. Glove-friendly mode scales buttons to `56dp x 56dp`.
  - Web: Minimum `44px x 44px` clickable areas with distinct 2px focus rings (`focus-visible:ring-2 focus-visible:ring-sky-500`).

---

## 4. Android Tactical Administration Blueprint (Phase 2)

### 4.1 Authentication & Session Escalation
- **BiometricPrompt Integration:** Uses AndroidX Biometric (`BiometricManager.Authenticators.BIOMETRIC_STRONG or DEVICE_CREDENTIAL`) as an optional instant-unlock mechanism. PIN remains the cryptographic fallback and initial provisioning mechanism.
- **Escalating Lockout Backoff:**
  - 5 failed attempts $\rightarrow$ 30 seconds lockout.
  - 10 failed attempts $\rightarrow$ 1 minute lockout.
  - 15 failed attempts $\rightarrow$ 5 minutes lockout.
  - $\ge 20$ failed attempts $\rightarrow$ 15 minutes lockout.
- **Session Auto-Lock & Countdown:**
  - 5-minute inactivity timer with real-time countdown display in top bar (e.g., `04:32`).
  - When remaining time $\le 60$ seconds, renders an ambient amber alert bar with an **"Extend Session (+5m)"** button.
- **PIN Length Standardization:** Strict 4–8 numerical digits.

### 4.2 Modular Screen Architecture
Split monolithic `AdminDashboardScreen.kt` (885 lines) into discrete, previewable components:
- `app/src/main/java/com/meshlink/app/ui/admin/`
  - `AdminDashboardScreen.kt`: Root Scaffold, TopAppBar, Session Countdown, TabRow coordination.
  - `AdminAuthView.kt`: PIN entry, Biometric trigger, lockout backoff banner.
  - `tabs/AdminOverviewTab.kt`: At-a-glance situation header, health cards, audit trail view.
  - `tabs/AdminNodesTab.kt`: Search, sort (status, signal, name), node detail bottom sheet.
  - `tabs/AdminAssignmentsTab.kt`: Quick status transitions (`OFFERED` $\rightarrow$ `ACCEPTED` $\rightarrow$ `COMPLETED`) with undo snackbar.
  - `tabs/AdminConfigTab.kt`: Grouped transport toggles with plain-language tradeoffs and "Reset Defaults" dialog.
  - `components/AdminStatChip.kt`: Ergonomic metric chips ($\ge 48\text{dp}$).
  - `components/AdminEmptyState.kt`: Honest empty states with semantic icons.
  - `components/AdminConfirmDialog.kt`: Destructive-action confirmation dialogs.

### 4.3 Persistent Room Audit Trail & Export
- **Database Entity:** `AdminAuditEntity` stored in Room database `admin_audit_logs`.
- **Fields:** `id` (UUID), `timestamp` (Long), `action` (String), `detail` (String), `actor` (String), `signature` (HMAC-SHA256).
- **Export Action:** Generates encrypted/signed JSON file to `cacheDir` / `Documents/MeshLink/` with Android Share Sheet trigger.

### 4.4 Ergonomics, Glove Mode & Sunlight Theme
- **Glove Mode Toggle:** Increases all card insets, padding (+4dp), and elevates button heights to 56dp for gloved touch accuracy.
- **Sunlight Mode:** High-contrast tactical theme with stark white background, jet black typography, and bold outlines.
- **Strings Localization:** 100% of user-facing strings migrated to `app/src/main/res/values/strings.xml`.

---

## 5. Web Tactical Command Center Blueprint (Phase 3)

### 5.1 Security Hardening (`LoginTerminal.jsx`)
- **Purge of Production Fallback Tokens:** Remove hardcoded credentials (`meshlink_op_dev_secret`, `demo`, `op_token_valid_1`) from client source.
- **Dev-Only Flag:** Dev helper tokens are only active when `import.meta.env.DEV === true`. In production builds, invalid tokens return generic sanitized errors: `Invalid operator credentials. Please check with your communications coordinator.`

### 5.2 Resizable & Collapsible Multi-Pane Workspace
- **Pane Management:** Three collapsible panes (Incident Queue, Tactical Radar, Dispatch Panel) with persistent width state in `localStorage`:
  - Left Queue: `320px` (Collapsible to icon rail `48px`).
  - Center Radar: Flexible flex-1 canvas with Leaflet clustering.
  - Right Dispatch: `360px` (Collapsible to timeline rail).
- **Responsive Tablet Fallback:** Below `1024px`, layout switches to single-pane tabbed view (`QUEUE`, `MAP`, `DISPATCH`, `TIMELINE`).

### 5.3 Incident Queue & Keyboard Accelerators
- **Elapsed SLA Timers:** Live counting badge (`T+00:04:12`) color-coded by urgency.
- **Keyboard Shortcuts:**
  - `j` / `k`: Navigate next/previous incident.
  - `a`: Focus dispatch responder selector.
  - `r`: Quick mark resolved.
  - `/`: Focus search input.
  - `?`: Toggle keyboard shortcuts cheat-sheet modal.
- **Bulk Actions:** Select multiple incidents for batch dispatch or status resolution.

### 5.4 Dispatch Panel & Map Clustering
- **Responder Distance Telemetry:** Displays calculated Euclidean / Haversine distance from incident pin only where GPS fix is present. If unavailable, displays `"Distance: Location pending"`.
- **P10 Confirm-Before-Dispatch:** Dispatches on critical incidents prompt a tactical confirmation modal with a 5-second undo toast window.
- **Marker Clustering:** Uses Leaflet marker cluster group to prevent pin overlapping during mass-casualty simulations.
- **Accessible List Alternate:** Accessible toggle switching radar map to structured tabular view for screen readers and tabular scanning.

### 5.5 High-Contrast Sunlight Mode (Web)
- **1-Click Sunlight Mode:** Toggle in Top HUD switching the entire DOM between `dark` (Tactical Slate `#0B0F19`) and `light` (Stark Tactical Sunlight `#F8FAFC`).
- **Persisted:** Stored in `localStorage.getItem('meshlink_ui_theme')`.

---

## 6. Verification & Test Plan (Phase 4)

1. **Android Automated Suites:**
   - `AdminAuthManagerTest`: Test escalating backoff (30s $\rightarrow$ 1m $\rightarrow$ 5m $\rightarrow$ 15m), sliding session expiry, Keystore Tink encryption.
   - `AdminDashboardViewModelTest`: Privileged actions rejected when locked, biometric unlock integration, audit trail append and query.
   - Compose Preview & Unit Tests: Verify 48dp minimum targets across all tabs.
2. **Web Automated Suites:**
   - `LoginTerminal.test.jsx`: Verify zero production hardcoded token leaks.
   - `IncidentQueue.test.jsx`: Search, keyboard shortcuts, SLA timers.
   - `DispatchPanel.test.jsx`: Confirm modal and undo window execution.
3. **WCAG Contrast Ratios:** All color combinations verified $\ge 4.5:1$ (normal text) and $\ge 3:1$ (large text / icons) in both Dark and Sunlight themes.
