# NEXUS-SUPPORT: ADMINISTRATIVE SURFACES UX & ENGINEERING SPECIFICATION (v2)

**Document Classification:** UI/UX & Tactical Systems Architecture Specification  
**Version:** 2.0.0  
**Target:** Nexus-Support Emergency Mesh Communication Platform (Android + Web)  
**Design Standard:** `ui-ux-pro-max` + `unslop` + `ponytail` + Emergency CAD Ergonomics (WCAG 2.1 AA/AAA)  
**Branch:** `feature/admin-panel-v2`  

---

## 1. Personas & Operational Tasks

### Persona 1: Field Administrator (Android Handset)
- **Operational Context:** Disaster ground zero under smoke, direct sunlight glare, driving rain, tactical gloves, single-handed operation, and high cognitive stress.
- **Constraints:** Cannot wait for cloud connectivity; accidental taps must not destroy data or broadcast unconfirmed alerts; TalkBack and 200% font scale must not truncate controls.
- **Top Tasks & Before/After Efficiency:**

| Task | Baseline (Before v2) | Target (After v2) | Delta |
|---|---|---|---|
| **T-A1: Unlock Admin Gate** | 6–9 taps (PIN entry + submit, no biometric prompt) | **1–2 taps** (`BiometricPrompt` 1-tap or 4–8 digit PIN) | **-75% taps** |
| **T-A2: Situation Check (1-Second Glance)** | 4 taps / scroll across tabs | **0 taps** (1-sec glance header + tappable stat chips) | **-100% taps** |
| **T-A3: Transition Assignment Status** | 4 taps (open, pick, confirm, save) | **1 tap** + 5s Undo Snackbar | **-75% taps** |
| **T-A4: Toggle Sunlight / Glove Mode** | Partial / incomplete theme propagation | **1 tap** TopAppBar toggle propagated to all tabs | **1 tap (Fixed)** |
| **T-A5: Export Signed Encrypted Audit Log** | Plain unsigned JSON share | **1 tap** AES-GCM encrypted + ECDSA-signed debrief export | **Verified Security** |

### Persona 2: Incident Commander (Web Dispatch Console)
- **Operational Context:** Tactical Operations Center (TOC), vehicle-mounted rugged laptop, or field tent on 1366×768 to 3840×2160 displays, loud background radio chatter.
- **Constraints:** Must stay responsive at 2,000+ simultaneous SOS packets ($\le 16\text{ms}$ frame budget); zero fabricated telemetry; full keyboard operability without mouse dependency.
- **Top Tasks & Before/After Efficiency:**

| Task | Baseline (Before v2) | Target (After v2) | Delta |
|---|---|---|---|
| **T-W1: Authenticate Terminal** | 2 actions (no token reveal toggle, generic fail) | **2 actions** + 10s auto-hide show-token + server lockout countdown | **Safer UX** |
| **T-W2: Bulk Acknowledge Routine Incidents** | $N \times 2$ clicks individually | **2 clicks** (`Ctrl/Cmd+A` or Shift+click + Confirm Bulk Ack) | **Up to -95% clicks** |
| **T-W3: Dispatch Unit with True Cancel Window** | 3 clicks (sent immediately; Undo was cosmetic) | **3 clicks** + **True 5-second delayed commit** (real cancel) | **True Cancel** |
| **T-W4: Create & Assign Custom Tactical Role** | Impossible (5 hardcoded roles) | **2 clicks** (server-validated custom role manager) | **New Capability** |
| **T-W5: Draw Evacuation Sector / View Cluster** | Unclustered overlap; no sectors; no list alt | **2 clicks** (severity-colored clusters, Geoman sectors, list view) | **New Capability** |

---

## 2. Information Hierarchy (The 1-Second Rule)

Within **1 second** of landing on either console, the operator must perceive without scrolling:
1. **Life-Safety State:** Active P10 / Critical SOS count (unmissable non-flashing high-contrast crimson banner with explicit icon + text).
2. **Mesh Connectivity & Freshness:** Live peer/node ratio (`connected / total`), WebSocket sync state + attempt/next-retry + stale-data timestamp warning when disconnected.
3. **Authorization & Session Window:** Lock state, remaining inactivity countdown (`mm:ss`) + 1-tap Extend button.
4. **Actionable Queue:** Priority-sorted incidents (Web) or tappable vital stat chips jumping straight to filtered lists (Android).

---

## 3. Shared Design Tokens (WCAG 2.1 Verified)

All color tokens were verified with the exact WCAG 2.1 relative luminance formula. Failing pairs from prior iterations (`#64748B` body text on `#111827` at 3.73:1, `#2563EB` focus ring on `#1E293B` at 2.83:1, unmapped light colors in Sunlight mode) are explicitly banned.

### 3.1 Dark Slate Theme (Default Command Palette)
| Semantic Token | Hex Value | Usage | Contrast vs Void (`#0B0F19`) | Contrast vs Surface (`#111827`) | Contrast vs Panel (`#1E293B`) |
|---|---|---|---|---|---|
| `--bg-void` | `#0B0F19` | Root backdrop | — | — | — |
| `--bg-surface` | `#111827` | Cards, TopAppBar, panes | — | — | — |
| `--bg-panel` | `#1E293B` | Elevated containers, inputs | — | — | — |
| `--border-subtle` | `#475569` | Card & input borders ($\ge 3:1$ UI border where needed) / `#334155` divider | 5.47:1 | 4.92:1 | 3.55:1 |
| `--text-primary` | `#F8FAFC` | Primary headings, data values | **18.30:1 (AAA)** | **16.95:1 (AAA)** | **13.99:1 (AAA)** |
| `--text-secondary` | `#CBD5E1` | Body descriptions, card subtitles | **12.90:1 (AAA)** | **11.95:1 (AAA)** | **9.87:1 (AAA)** |
| `--text-muted` | `#94A3B8` | Metadata labels, timestamps (replaces `#64748B`) | **7.47:1 (AAA)** | **6.92:1 (AA)** | **5.71:1 (AA)** |
| `--accent-interactive` | `#38BDF8` | Selected states, links, **Focus Ring** | **8.94:1 (AAA)** | **8.28:1 (AAA)** | **6.83:1 (AA / UI PASS)** |
| `--status-critical-fg` | `#FCA5A5` | Critical badge text on `#450A0A` | **8.63:1** on `#450A0A` | — | — |
| `--status-critical-icon` | `#F87171` | Critical icon on `#111827`/`#1E293B` | **6.31:1 (AA)** | **5.84:1 (AA)** | **4.82:1 (AA)** |
| `--status-ok-fg` | `#34D399` | Operational / Healthy text & icon | **9.96:1 (AAA)** | **9.22:1 (AAA)** | **7.61:1 (AAA)** |
| `--status-warn-fg` | `#FBBF24` | Caution / Offered / Queued text & icon | **11.46:1 (AAA)** | **10.61:1 (AAA)** | **8.76:1 (AAA)** |

### 3.2 Sunlight High-Contrast Theme (Direct Glare Palette)
| Semantic Token | Hex Value | Usage | Contrast vs Light Void (`#F8FAFC`) | Contrast vs White (`#FFFFFF`) | Contrast vs Panel (`#F1F5F9`) |
|---|---|---|---|---|---|
| `--bg-void` | `#F8FAFC` | Root backdrop | — | — | — |
| `--bg-surface` | `#FFFFFF` | Cards, TopAppBar, panes | — | — | — |
| `--bg-panel` | `#F1F5F9` | Elevated rows, chips | — | — | — |
| `--border-subtle` | `#64748B` | Crisp sunlight borders | **4.60:1 (AA)** | **4.76:1 (AA)** | **4.39:1 (UI PASS)** |
| `--text-primary` | `#0F172A` | Primary headings & data | **17.06:1 (AAA)** | **17.85:1 (AAA)** | **16.30:1 (AAA)** |
| `--text-secondary` | `#1E293B` | Body descriptions | **13.97:1 (AAA)** | **14.62:1 (AAA)** | **13.35:1 (AAA)** |
| `--text-muted` | `#334155` | Labels & timestamps | **9.90:1 (AAA)** | **10.36:1 (AAA)** | **9.45:1 (AAA)** |
| `--accent-interactive` | `#0369A1` | Interactive links, **Focus Ring** | **5.71:1 (AA)** | **5.97:1 (AA)** | **5.45:1 (AA)** |
| `--status-critical-fg` | `#B91C1C` | Critical icon/text (replaces `#F87171`/`#EF4444`) | **6.18:1 (AA)** | **6.47:1 (AA)** | **5.91:1 (AA)** |
| `--status-ok-fg` | `#15803D` | Healthy icon/text (replaces `#34D399`) | **4.89:1 (AA)** | **5.12:1 (AA)** | **4.67:1 (AA)** |
| `--status-warn-fg` | `#B45309` | Caution icon/text (replaces `#FBBF24`) | **4.80:1 (AA)** | **5.02:1 (AA)** | **4.58:1 (AA)** |

### 3.3 Typography, Spacing & Touch Targets
- **Fonts:** System Sans-Serif (`Roboto`/`Inter`/UI sans) + Monospace (`Roboto Mono`/`JetBrains Mono`/system mono) for IDs, coordinates, timers, hashes. **Zero external CDN font imports** (Offline-first Invariant 5).
- **Spacing Scale:** Multiples of `4dp` / `4px` (`4`, `8`, `12`, `16`, `20`, `24`, `32`, `48`).
- **Minimum Touch Targets:**
  - Android: `48dp` default, `56dp` in **Glove Mode** (`AdminStatChip`, `FilterChip`, `Button`, `OutlinedButton`, `IconButton`, `Switch` rows, `Tab`).
  - Web: `min-h-[44px]` (`min-w-[44px]` on icon controls) for all primary buttons, tabs, map layer toggles, filter chips, and dispatch actions on touch-capable displays.

---

## 4. Component Inventory & State Matrix

Every primary component implements explicit states: `default`, `pressed/active`, `disabled`, `loading`, `error`, and `empty`.

| Component | Default | Pressed / Active | Disabled | Loading | Error | Empty |
|---|---|---|---|---|---|---|
| **Auth Gate (`AdminAuthView` / `LoginTerminal`)** | Masked PIN/token input + Biometric / Show-10s toggle | Active border `--accent-interactive` + focus ring | Dimmed `--bg-panel`, `enabled=false` during lockout | Spinner + `"VERIFYING..."` | Non-leaky red banner + lockout timer | Validation prompt `"Enter 4-8 digit PIN"` |
| **Stat Chip (`AdminStatChip`)** | Value + Icon + Label (`48dp`/`56dp`) | Ripple / surface step + border highlight | N/A | `"--"` placeholder | N/A | `"0/0"` truthful count |
| **Status Badge (`StatusBadge`)** | Color + Icon + Uppercase Text | Selected chip `#2563EB` / `#0369A1` | Subtle mute | N/A | N/A | N/A |
| **Incident Queue Card (`IncidentQueue`)** | Left severity bar + Checkbox + SLA + Hop + GPS/Unmapped | Selected `#1E293B` + `#38BDF8` border | N/A | Skeleton cards (`animate-pulse` on skeleton only) | ErrorBoundary fallback per pane | `"No incidents matching criteria"` |
| **Dispatch Modal (`DispatchPanel`)** | Unit + Role (incl. custom) + Notes + Haversine Distance | Submit commits to 5s delayed send queue | Disabled until unit selected | `"COMMITTING..."` | 409 Conflict / Validation banner | `"No field units online"` |
| **Map View (`TacticalMap`)** | Clustered markers (max severity color) + Sector overlay + Legend | Selected marker popup + Sector draw mode | Disabled draw when unauth | Map skeleton overlay | `"NO MAP TILES"` banner when offline w/o local URL | `"AWAITING GPS FIX"` drawer + Accessible List toggle |
| **Event Timeline (`EventTimeline`)** | Virtualized log rows + Replay + Pin + Filter + Export | Expanded half (`40vh`) or full (`75vh`) height | Export disabled when 0 events | `"PULLING..."` | Replay error text | `"No stream events received"` |

---

## 5. Destructive & High-Consequence Action Pattern

Every irreversible or field-impacting action requires explicit confirmation naming **the exact action** and **its consequence**:
1. **Lock Console (`AdminConfirmDialog`):** *"Lock Administrative Console? — Immediately terminates the privileged admin session and clears unlocked state."*
2. **Reset Mesh Config (`AdminConfirmDialog`):** *"Reset Mesh Configuration to Safe Defaults? — Enables Nearby BLE, disables Meshtastic LoRa radio bridge, and enables Battery Saver (max 36h runtime)."*
3. **Bulk Acknowledge Incidents (Web):** Confirmation modal lists exact **count** and **incident IDs/titles** being acknowledged; each generates an audit entry.
4. **Unit Dispatch (Web):** Displays responder, role, Haversine distance, and enters a **true 5-second delayed commit queue** with live `"CANCEL DISPATCH (Xs)"` button — clicking cancel aborts the HTTP/mesh send before transmission.
5. **Archive Custom Role (Web):** *"Archive Role [NAME]? — Existing assignments keep their historical label; new dispatches cannot select this role."*

---

## 6. v3 Web Layering Scale, Pill Tokens & SOS UX Contracts

### 6.1 Z-Index Stacking Scale (`App.css`)
Leaflet panes internally assign `z-index: 400..1000`. Isolating `.leaflet-container` guarantees modals and alerts never render beneath map tiles or controls:
- `--z-map: 0` (`.leaflet-container` uses `isolation: isolate; z-index: 0;`)
- `--z-overlay: 40` (Map Legend, offline map warning, radar badges)
- `--z-sticky: 100` (TopHUD header & CAP ticker, mobile tab bar)
- `--z-modal: 1200` (DispatchPanel, Bulk-Ack confirmation dialog, Incident Detail sheet, Role Manager)
- `--z-toast: 1300` (5-second Delayed-Commit Undo toast, outcome notifications)

### 6.2 Semantic Pill & Filled-CTA Contrast Tokens (Dark vs. Sunlight)
Primary filled CTAs keep `bg-[#0369a1]` + `#FFFFFF` text (`5.93:1` AA) in **both** themes (never overridden to dark text under `.theme-sunlight`). Status pills switch cleanly via semantic CSS variables:

| Pill Tier | Dark (`bg` / `text` / `border`) | Sunlight (`bg` / `text` / `border`) |
|---|---|---|
| **Critical / Reported** | `#7F1D1D` / `#FECACA` / `#DC2626` (`6.93:1`) | `#FEE2E2` / `#991B1B` / `#DC2626` (`6.47:1`) |
| **Caution / Offered / Triaged** | `#451A03` / `#FDE68A` / `#D97706` (`12.03:1`) | `#FEF3C7` / `#92400E` / `#D97706` (`5.92:1`) |
| **Operational / Online / Resolved** | `#064E3B` / `#A7F3D0` / `#059669` (`7.58:1`) | `#DCFCE7` / `#166534` / `#16A34A` (`5.79:1`) |
| **Selected / Info / Acked** | `#082F49` / `#BAE6FD` / `#0284C7` (`9.24:1`) | `#E0F2FE` / `#075985` / `#0284C7` (`5.85:1`) |

### 6.3 v3 Layout, Virtualization & Inspector Contracts
- **Virtualization (`IncidentQueue`):** `ROW_STRIDE = 144px` (`h-[136px]` card + `8px` spacing) so every interactive title button, checkbox, and `DISPATCH` button meets `>= 44x44px` while rendering `<= 25` DOM cards at 2,000+ incidents.
- **Incident Detail Inspector:** Collapsible right drawer on `>= 1280px` (`xl:`), modal/sheet on `< 1280px`. Shows coordinate fix / `AWAITING GPS FIX`, hop path, sender & signature verification (`ECDSA Signed` vs `Unverified Beacon` vs `Suspected Flood`), delivery/ACK timeline, and confirmed `Acknowledge`, `Resolve`, `Dispatch`, `Cancel` actions via `/api/v1/incidents/{id}/transition`.
- **Android SOS Trigger (`SosScreen.kt`):**
  - Supports **1.5s Hold-to-Send circular progress ring + haptic** AND **Tap -> 1.5s Confirm sheet + TalkBack `Role.Button` / custom actions** feeding the identical `SosViewModel.activateSos()` path (`<= 2s` commit latency), with a post-trigger **Cancel SOS** grace control that propagates `CANCELLED by sender` across mesh & cloud.
  - Displays truthful live delivery stepper (`Queued on device` -> `Relayed (hop N)` -> `Reached gateway` -> `Received by command` -> `Acknowledged by dispatcher`), elapsed timer, next retry countdown, and explicit `"Unverified"`/`"No GPS Fix"` states.
