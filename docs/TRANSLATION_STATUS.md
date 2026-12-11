# TRANSLATION_STATUS.md — Localization & Native-Speaker Review Ledger

**Policy (Phase 3 Launch Gate):**
- Minimum Android & Web locales: `en`, `hi`, `kn`, `ta`, `te`, `bn`, `mr`, plus Android synthetic pseudo-locales (`en-rXA` / `ar-rXB` via `isPseudoLocalesEnabled = true` in debug).
- All emergency-critical copy (SOS button states, ACK stage descriptions, medical profile instructions, peer verification warnings, hardware keystore warnings, global emergency broadcasts, and life-safety guides) **must be reviewed by native speakers** before production promotion.
- Unreviewed non-English emergency-critical strings are explicitly marked **`DRAFT`** below and must never be treated as medically/safety-certified without human sign-off.

---

## 1. Android Resource Catalog Status (`app/src/main/res/values*/strings.xml`)

| Locale | Resource Folder | Keys Present | Non-Emergency Copy | Emergency-Critical Copy (`142` keys) | Verification Gate |
|---|---|---:|---|---|---|
| **English (`en`)** | `values/strings.xml` | 614 / 614 | `VERIFIED` (Source) | `VERIFIED` (Source) | Base canonical copy |
| **Hindi (`hi`)** | `values-hi/strings.xml` | 614 / 614 | `TRANSLATED` | **`DRAFT`** (Pending native review) | Format/XML parity verified; human safety review open |
| **Kannada (`kn`)** | `values-kn/strings.xml` | 614 / 614 | `TRANSLATED` | **`DRAFT`** (Pending native review) | Format/XML parity verified; human safety review open |
| **Tamil (`ta`)** | `values-ta/strings.xml` | 614 / 614 | `TRANSLATED` | **`DRAFT`** (Pending native review) | Format/XML parity verified; human safety review open |
| **Telugu (`te`)** | `values-te/strings.xml` | 614 / 614 | `TRANSLATED` | **`DRAFT`** (Pending native review) | Format/XML parity verified; human safety review open |
| **Bengali (`bn`)** | `values-bn/strings.xml` | 614 / 614 | `TRANSLATED` | **`DRAFT`** (Pending native review) | Format/XML parity verified; human safety review open |
| **Marathi (`mr`)** | `values-mr/strings.xml` | 614 / 614 | `TRANSLATED` | **`DRAFT`** (Pending native review) | Format/XML parity verified; human safety review open |
| **Pseudo-Locales (`en-rXA`, `ar-rXB`)** | Synthetic (AGP `debug`) | Complete | `AUTO` | `AUTO` | Verified in `AccessibilityAndLocalizationUiTest` (RTL + expansion) |

---

## 2. Emergency-Critical `DRAFT` Key Registry (115 Keys Pending Native Review)

These keys are translated for all 6 non-English locales (`hi`, `kn`, `ta`, `te`, `bn`, `mr`) and tagged `DRAFT` pending native speaker sign-off:

| Key | English Reference | Status (`hi`, `kn`, `ta`, `te`, `bn`, `mr`) | Reviewer Sign-Off |
|---|---|---|---|
| `admin_distress_no_msg` | Distress signal without message | **`DRAFT`** | Unassigned |
| `admin_incident_sev` | %1$s (SEV %2$d) | **`DRAFT`** | Unassigned |
| `ai_disclaimer` | AI-generated: Verify before acting. In life-threatening emergencies, trigger SOS immediately. | **`DRAFT`** | Unassigned |
| `ai_verified_sources` | Verified Emergency Sources: | **`DRAFT`** | Unassigned |
| `assign_fallback_title` | Emergency Incident #%1$s | **`DRAFT`** | Unassigned |
| `assign_sev` | SEV %1$d/10 | **`DRAFT`** | Unassigned |
| `broadcast_send` | SEND BROADCAST | **`DRAFT`** | Unassigned |
| `broadcast_subtitle` | Message every node in the mesh network. Use only for critical alerts. | **`DRAFT`** | Unassigned |
| `broadcast_title` | Global Broadcast | **`DRAFT`** | Unassigned |
| `chat_acknowledge` | Acknowledge | **`DRAFT`** | Unassigned |
| `chat_no_messages_unverified` | Send a message to start the conversation. Verify this peer via QR or SAS before trusting identity. | **`DRAFT`** | Unassigned |
| `chat_sev_alert` | ALERT | **`DRAFT`** | Unassigned |
| `chat_sev_critical` | CRITICAL | **`DRAFT`** | Unassigned |
| `chat_sev_urgent` | URGENT | **`DRAFT`** | Unassigned |
| `chat_sos_cd` | SOS %1$s severity %2$d, from %3$s, %4$s, location %5$s | **`DRAFT`** | Unassigned |
| `chat_sos_empty_msg` | Distress signal triggered without voice or text note. | **`DRAFT`** | Unassigned |
| `chat_sos_header` | SOS • %1$s • %2$s (%3$d) | **`DRAFT`** | Unassigned |
| `chat_sos_status` | Status: %1$s | **`DRAFT`** | Unassigned |
| `chat_unverified_desc_has_sas` | Identity unconfirmed (SAS/QR pending). Messages & SOS are delivered, but confirm QR/SAS before trusting. | **`DRAFT`** | Unassigned |
| `chat_unverified_desc_no_sas` | Identity not yet verified via QR or SAS. Messages & SOS are delivered without peer authentication. | **`DRAFT`** | Unassigned |
| `chat_unverified_peer` | Unverified Peer | **`DRAFT`** | Unassigned |
| `chat_unverified_upper` | UNVERIFIED PEER | **`DRAFT`** | Unassigned |
| `chat_verified_cd` | Verified | **`DRAFT`** | Unassigned |
| `chat_verified_encrypted` | Verified & Encrypted | **`DRAFT`** | Unassigned |
| `chat_verify_peer` | Verify Peer | **`DRAFT`** | Unassigned |
| `chat_verify_short` | Verify | **`DRAFT`** | Unassigned |
| `common_warning` | Warning | **`DRAFT`** | Unassigned |
| `dashboard_needs_help` | Needs Help: %1$s | **`DRAFT`** | Unassigned |
| `disc_auth_confirm_hint` | Confirm both phones show the exact same token before accepting. | **`DRAFT`** | Unassigned |
| `disc_auth_token_label` | Nearby Authentication Token | **`DRAFT`** | Unassigned |
| `disc_incoming_req` | Incoming Connection Request | **`DRAFT`** | Unassigned |
| `disc_unverified_sas` | UNVERIFIED PEER • SAS: %1$s | **`DRAFT`** | Unassigned |
| `disc_verified_sas` | Verified & Encrypted • SAS: %1$s | **`DRAFT`** | Unassigned |
| `disc_verify_conn` | Verify Peer Connection | **`DRAFT`** | Unassigned |
| `disc_verify_qr_sas` | Verify Peer (QR / SAS) | **`DRAFT`** | Unassigned |
| `guide_critical_warnings` | Critical Warnings | **`DRAFT`** | Unassigned |
| `guide_step_count` | %1$d steps | **`DRAFT`** | Unassigned |
| `guide_step_instructions` | Step-by-Step Instructions | **`DRAFT`** | Unassigned |
| `guide_title` | Emergency Guides | **`DRAFT`** | Unassigned |
| `home_battery_low_msg` | Battery is critically low. | **`DRAFT`** | Unassigned |
| `home_broadcast_to_all` | Broadcast to All | **`DRAFT`** | Unassigned |
| `keystore_degraded_cd` | Hardware Keystore degraded | **`DRAFT`** | Unassigned |
| `keystore_degraded_title` | Security Warning: Software Keyset Fallback | **`DRAFT`** | Unassigned |
| `med_allergies_hint` | e.g. Penicillin, Peanuts, Latex… | **`DRAFT`** | Unassigned |
| `med_encryption_notice` | Your medical data is encrypted and stored locally. It will only be shared during active SOS signals. | **`DRAFT`** | Unassigned |
| `med_meds_hint` | List dosage if known… | **`DRAFT`** | Unassigned |
| `med_official_id_hint` | Ensure this matches your official identification for responders. | **`DRAFT`** | Unassigned |
| `med_section_allergies` | CRITICAL ALLERGIES | **`DRAFT`** | Unassigned |
| `med_section_blood` | BLOOD GROUP | **`DRAFT`** | Unassigned |
| `med_section_contacts` | EMERGENCY CONTACTS | **`DRAFT`** | Unassigned |
| `med_section_identity` | FULL IDENTITY | **`DRAFT`** | Unassigned |
| `med_section_meds` | CURRENT MEDICATIONS | **`DRAFT`** | Unassigned |
| `med_title` | Medical Profile | **`DRAFT`** | Unassigned |
| `nav_sos` | SOS | **`DRAFT`** | Unassigned |
| `settings_ai_kill_switch` | EMERGENCY AI KILL SWITCH | **`DRAFT`** | Unassigned |
| `sos_ack_gateway` | Gateway-ACK | **`DRAFT`** | Unassigned |
| `sos_ack_hop_hops` | Hop-ACK (%1$dh) | **`DRAFT`** | Unassigned |
| `sos_ack_responder` | Responder-ACK | **`DRAFT`** | Unassigned |
| `sos_active_alert_cd` | Active Alert | **`DRAFT`** | Unassigned |
| `sos_alert_title` | %1$s • %2$s (%3$d) | **`DRAFT`** | Unassigned |
| `sos_beacon_no_coords` | No coordinates | **`DRAFT`** | Unassigned |
| `sos_beacon_reason` | Reason: %1$s | **`DRAFT`** | Unassigned |
| `sos_beacon_title` | %1$s • %2$s (sev %3$d) | **`DRAFT`** | Unassigned |
| `sos_cancel_sos_cd` | Cancel SOS | **`DRAFT`** | Unassigned |
| `sos_chip_hop_ack` | Hop-ACK | **`DRAFT`** | Unassigned |
| `sos_conn_method` | Connection method | **`DRAFT`** | Unassigned |
| `sos_delivery_stage_cd` | SOS delivery stage: %1$s | **`DRAFT`** | Unassigned |
| `settings_update_required` | Update required (minimum build %1$d; latest v%2$s). | **`DRAFT`** | Unassigned |
| `sos_desc_label` | Emergency description (optional) | **`DRAFT`** | Unassigned |
| `sos_desc_placeholder` | Injuries, floor/room, number of people | **`DRAFT`** | Unassigned |
| `sos_emergency_service_disclaimer` | Supplements and does not replace 112 or local emergency services. Dial 112 if cellular signal is available. | **`DRAFT`** | Unassigned |
| `sos_gps_disabled` | GPS disabled by toggle | **`DRAFT`** | Unassigned |
| `sos_gps_fix` | GPS fix acquired | **`DRAFT`** | Unassigned |
| `sos_gps_no_fix` | No GPS fix (will send without coordinates) | **`DRAFT`** | Unassigned |
| `sos_gps_status_cd` | GPS Status | **`DRAFT`** | Unassigned |
| `sos_hold_send_cd` | Hold to send SOS | **`DRAFT`** | Unassigned |
| `sos_hold_to_send` | HOLD TO SEND | **`DRAFT`** | Unassigned |
| `sos_hold_to_stop` | HOLD TO STOP | **`DRAFT`** | Unassigned |
| `sos_last_status` | Last SOS status | **`DRAFT`** | Unassigned |
| `sos_method_lora` | LoRa RF (+ BLE Mesh) | **`DRAFT`** | Unassigned |
| `sos_method_nearby` | Nearby Direct (BLE/Wi-Fi) | **`DRAFT`** | Unassigned |
| `sos_nature` | Nature of emergency | **`DRAFT`** | Unassigned |
| `sos_no_location` | No location | **`DRAFT`** | Unassigned |
| `sos_quarantine_hint` | Silent quarantine only — no alarm sound or notification escalation. | **`DRAFT`** | Unassigned |
| `sos_quarantined_ble` | Quarantined Unauthenticated BLE (%1$d) | **`DRAFT`** | Unassigned |
| `sos_queued_direct` | Queued (Direct) | **`DRAFT`** | Unassigned |
| `sos_queued_hops` | Queued (%1$dh) | **`DRAFT`** | Unassigned |
| `sos_received_alerts` | Received SOS alerts (%1$d) | **`DRAFT`** | Unassigned |
| `sos_screen_cd` | SOS Emergency Screen | **`DRAFT`** | Unassigned |
| `sos_send_alert_label` | Send SOS alert | **`DRAFT`** | Unassigned |
| `sos_severity_label` | Severity (1-5) | **`DRAFT`** | Unassigned |
| `sos_share_location` | Share location | **`DRAFT`** | Unassigned |
| `sos_share_medical` | Share medical info | **`DRAFT`** | Unassigned |
| `sos_signal_active` | Emergency signal active | **`DRAFT`** | Unassigned |
| `sos_stage_expired_desc` | Signal expired | **`DRAFT`** | Unassigned |
| `sos_stage_failed_desc` | Transmission paused (queued in durable outbox) | **`DRAFT`** | Unassigned |
| `sos_stage_gateway_desc` | Gateway-ACK: Received by cloud command | **`DRAFT`** | Unassigned |
| `sos_stage_hop_desc` | Hop-ACK: Relayed by mesh peer (awaiting gateway) | **`DRAFT`** | Unassigned |
| `sos_stage_pending_desc` | Enqueued: waiting for peer or gateway | **`DRAFT`** | Unassigned |
| `sos_stage_responder_desc` | Responder-ACK: Responder confirmed dispatch | **`DRAFT`** | Unassigned |
| `sos_stage_transmitting_desc` | Broadcasting (awaiting hop-ACK) | **`DRAFT`** | Unassigned |
| `sos_stop_broadcast_label` | Stop SOS broadcast | **`DRAFT`** | Unassigned |
| `sos_tx_summary` | Transmissions sent: %1$d • Connected peers: %2$d | **`DRAFT`** | Unassigned |
| `sos_type_danger` | In Danger | **`DRAFT`** | Unassigned |
| `sos_type_equipment` | Equipment | **`DRAFT`** | Unassigned |
| `sos_type_lost` | Lost | **`DRAFT`** | Unassigned |
| `sos_type_medical` | Medical | **`DRAFT`** | Unassigned |
| `sos_unverified_banner` | UNVERIFIED PEER — Identity unconfirmed (QR/SAS pending) | **`DRAFT`** | Unassigned |
| `sos_verified_peer_upper` | VERIFIED PEER | **`DRAFT`** | Unassigned |
| `verify_banner_msg` | Unverified peer: %1$s (%2$s). Compare QR or 6-digit code in person before trusting identity. | **`DRAFT`** | Unassigned |
| `verify_confirm_btn` | Confirm Match & Verify | **`DRAFT`** | Unassigned |
| `verify_input_label` | Enter 6-digit SAS or paste QR (optional) | **`DRAFT`** | Unassigned |
| `verify_key_fingerprint` | Key Fingerprint: %1$s | **`DRAFT`** | Unassigned |
| `verify_mismatch_error` | Code does not match peer SAS or key fingerprint | **`DRAFT`** | Unassigned |
| `verify_qr_cd` | QR verification code for %1$s | **`DRAFT`** | Unassigned |
| `verify_sas_heading` | 6-DIGIT SAS SECURITY CODE | **`DRAFT`** | Unassigned |
| `verify_title` | Verify Peer Identity | **`DRAFT`** | Unassigned |

---

## 3. Web Command Console Catalog Status (`cloud/frontend/src/locales/*.json`)

| Locale | Resource Catalog | Keys Present | Non-Emergency Copy | Emergency-Critical Copy (`38` keys) | Verification Gate |
|---|---|---:|---|---|---|
| **English (`en`)** | `cloud/frontend/src/locales/en.json` | 194 / 194 | `VERIFIED` (Source) | `VERIFIED` (Source) | Base canonical copy |
| **Hindi (`hi`)** | `cloud/frontend/src/locales/hi.json` | 194 / 194 | `TRANSLATED` | **`DRAFT`** (Pending native review) | Vitest parity & UI switch verified; human safety review open |
| **Kannada (`kn`)** | `cloud/frontend/src/locales/kn.json` | 194 / 194 | `TRANSLATED` | **`DRAFT`** (Pending native review) | Vitest parity & UI switch verified; human safety review open |
| **Tamil (`ta`)** | `cloud/frontend/src/locales/ta.json` | 194 / 194 | `TRANSLATED` | **`DRAFT`** (Pending native review) | Vitest parity & UI switch verified; human safety review open |
| **Telugu (`te`)** | `cloud/frontend/src/locales/te.json` | 194 / 194 | `TRANSLATED` | **`DRAFT`** (Pending native review) | Vitest parity & UI switch verified; human safety review open |
| **Bengali (`bn`)** | `cloud/frontend/src/locales/bn.json` | 194 / 194 | `TRANSLATED` | **`DRAFT`** (Pending native review) | Vitest parity & UI switch verified; human safety review open |
| **Marathi (`mr`)** | `cloud/frontend/src/locales/mr.json` | 194 / 194 | `TRANSLATED` | **`DRAFT`** (Pending native review) | Vitest parity & UI switch verified; human safety review open |

- Web Command Console localization (`i18next` + `react-i18next`) enforces `VERIFIED` (`en`) / **`DRAFT`** (`hi`, `kn`, `ta`, `te`, `bn`, `mr`) native-speaker review status across all 38 incident triage, SOS queue, connection-lost warning, ETA, and dispatch confirmation strings (`queue.*`, `hud.unread_sos_aria`, `hud.new_count`, `hud.active_label`, `hud.wss_live`, `hud.connection_lost_banner`, `hud.db_degraded_banner`, `status.*`, `map.status_no_tiles`, `map.awaiting_gps`, `map.no_tiles_warning`, `map.unmapped_title`, `map.dispatch_asset`, `map.eta_badge`, `map.no_gps_fix`, `dispatch.modal_title`, `dispatch.confirm_*`, `handover.active_incidents_card`, `handover.critical_card`).
