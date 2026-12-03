# Nexus Support — Security Policy & Threat Model

## 1. STRIDE Threat Model Summary

In an emergency disaster environment, wireless communications and field infrastructure face physical disruption, compromised edge devices, and potentially hostile or adversarial network conditions. The security architecture addresses the STRIDE threat model as follows:

| Threat Category | Specific Threat in Emergency Context | Architectural Mitigation | Code Location |
| :--- | :--- | :--- | :--- |
| **Spoofing Identity** | Attacker injects fraudulent distress beacons or impersonates authorized incident dispatchers. | • Digital signatures & session handshakes via `HandshakeManager.kt` / `ProductionKeyManager.kt`; BLE beacon HMAC-SHA256 via `SosBeaconAuthenticator.kt`.<br>• Gateway authentication using per-device / configured `X-Gateway-Key` token.<br>• JWT Bearer & HttpOnly session cookies for web dispatchers. | `core/crypto/.../HandshakeManager.kt`<br>`core/mesh/.../SosBeaconAuthenticator.kt`<br>`cloud/backend/app/core/security.py` |
| **Tampering with Data** | Rogue node alters GPS coordinates or emergency severity during multi-hop relay. | • AEAD authenticated encryption (AES-256-GCM GHASH/GMAC authentication tags in `EncryptionService.kt`) prevents in-transit tampering without detection. | `core/crypto/.../EncryptionService.kt` |
| **Repudiation** | Field unit claims they did not receive dispatch instructions or status was dropped. | • State transition audit logs in PostgreSQL.<br>• Signed delivery receipts and immutable assignment transitions (`PROPOSED` $\to$ `DISPATCHED` $\to$ `ACCEPTED` $\to$ `COMPLETED`). | `cloud/backend/app/services/dispatch_service.py` |
| **Information Disclosure** | Adversary eavesdrops on distress communications or captures lost responder phone. | • End-to-end payload encryption over mesh RF.<br>• SQLCipher 4.9.0 256-bit AES database encryption at rest with Android Keystore derived key (`SecureDbPassphraseProvider.kt`). | `core/data/.../DatabaseModule.kt`<br>`core/crypto/.../EncryptionService.kt` |
| **Denial of Service (DoS)** | Attacker floods mesh with spam messages or loops packets to deplete node batteries. | • **P10 SOS Priority Preemption**: under queue congestion, low-priority packets are preempted and dropped.<br>• Hybrid `SeenMessageCache` (200-entry LRU + `BloomFilterDedup`, critical SOS/ACK bypass), bounded outbox (`MAX_PENDING_QUEUE_SIZE = 100`), and hop-limit / TTL decrementing. | `core/mesh/.../MeshRouter.kt`<br>`core/mesh/.../SeenMessageCache.kt` |
| **Elevation of Privilege** | User from Org A attempts to view or dispatch responders belonging to Org B. | • Strict tenant isolation: all queries scoped by `organization_id` foreign key.<br>• Backend returns 403/404 as appropriate for cross-tenant resource access. | `cloud/backend/app/api/v1/`<br>`cloud/backend/test_step2_tenant_and_zero_fab.py` |

---

## 2. Protected Subsystems & Safety Invariants

### 2.1 SOS Priority Preemption (P10 Emergency Invariant)
In `core/mesh/src/main/java/com/meshlink/app/mesh/routing/MeshRouter.kt`, emergency beacons are assigned a priority of 10 (`SOS_EMERGENCY`). The routing engine enforces:
- SOS packets immediately jump to the head of transmission queues.
- When the outbox queue exceeds capacity, non-emergency packets (telemetry, chat, pings) are evicted to guarantee transmission of distress signals.
- Packets with TTL $\le 0$ or corrupted formats are safely dropped to prevent queue starvation.

### 2.2 Zero-Fabrication Charter (Location Integrity)
The system strictly prohibits estimating, interpolating, or default-zeroing GPS coordinates:
- **Android Client (`LocationTracker.kt`)**: Distinguishes between explicit GPS fixes and absent fixes. Null coordinates are preserved as null.
- **Web Dashboard (`TacticalMap.jsx`)**: Filters incidents and field units; entities with null, undefined, NaN, or explicit $(0.0, 0.0)$ coordinates are quarantined into an "AWAITING GPS FIX" flyout drawer rather than rendered at "Null Island" (Gulf of Guinea).

### 2.3 Offline AI Prompt Injection Defense & Life-Safety Guardrails
In `app/src/main/java/com/meshlink/app/ai/rag/EmergencyRagServiceImpl.kt`, `RagConstants.kt`, `MessageSummaryServiceImpl.kt`, and `app/src/main/java/com/meshlink/app/ai/security/AiSafetyGuard.kt`, on-device language models provide triage and first-aid instructions based on local emergency guides. To prevent prompt injection and degraded model output:
- User queries, retrieved triage passages, and mesh transcripts are escaped via `RagConstants.escapeFenceContent` (`<`/`>` -> `&lt;`/`&gt;`) and fenced inside `<context id="passage_N">`, `<mesh_messages>`, and `<start_of_turn>`/`<end_of_turn>` delimiters.
- The system prompt forbids tool execution, file access, and modification of SOS or dispatch states.
- Adversarial jailbreak and tag-breakout patterns trigger an immediate deterministic refusal response (`AiSafetyGuard.isPromptInjection`).
- Generated outputs are bounded (`MAX_OUTPUT_CHARS = 1800`) and checked by `AiSafetyGuard.hasRepetitionLoop`; if a 1B model degrades into a repetition loop, `EmergencyRagServiceImpl` suppresses the output and falls back directly to verified static first-aid steps with the `"AI-generated guidance"` safety disclaimer.

### 2.4 Multi-Tenant Data Isolation
In `cloud/backend/main.py` and `app/services/dispatch_service.py`:
- All incident ingestion, assignment updates, and responder status changes validate the caller's `organization_id`.
- The database schema indexes `organization_id` on all primary tables.
- Cross-tenant requests produce HTTP 403 Forbidden responses, verified by automated security regression tests (`cloud/backend/test_tenant_isolation.py`).

---

## 3. Trust Boundaries

```
[Ad-Hoc Mesh Peers] 
       │ (Untrusted physical wireless environment: BLE / Wi-Fi Direct)
       ▼
[Edge Mobile Node (:app / :core:mesh)]
       │ (Android Keystore boundary: Hardware-backed key isolation)
       ▼
[Encrypted Storage (:core:data)] ── SQLCipher AES-256
       │
       │ (Boundary: Gateway Network Sync — HTTPS + X-Gateway-Key)
       ▼
[Cloud Gateway Entrypoint (main.py)]
       │ (Boundary: JWT Bearer RBAC + Multi-Tenant Scoping)
       ▼
[Internal Backend & PostgreSQL Database]
```

1. **Mesh Node $\leftrightarrow$ Mesh Node**: Mutual zero-trust. Nodes relay packets without being able to decrypt payload contents.
2. **Gateway Node $\leftrightarrow$ Cloud Backend**: Authenticated via `X-Gateway-Key`. The backend enforces that default development keys (`meshlink_gw_dev_secret`) are strictly rejected in production environments (`ENVIRONMENT=production`).
3. **Dispatcher $\leftrightarrow$ Cloud Backend**: Authenticated via OAuth2 / JWT with role claims (`dispatcher`, `responder`, `admin`).

---

## 4. Known Security Gaps & Limitations (Honest Disclosure)

1. **Device Authentication & Pre-Shared Fallback Boundaries**:
   Enrolled gateway devices authenticate using per-device ECDSA P-256 challenge-response headers (`X-Device-Id`, `X-Device-Timestamp`, `X-Device-Nonce`, `X-Device-Signature`, verified in `cloud/backend/app/core/device_auth.py`), and static `X-Gateway-Key` / bootstrap `OPERATOR_TOKENS` login are strictly rejected when `ENVIRONMENT != development`. For hardware-attested PKI environments, mutual TLS (mTLS) client certificate issuance at the edge proxy remains an additional operational enhancement.
2. **Sensitive Local Storage Fail-Closed**:
   `MedicalProfileStore.kt` encrypts profile & emergency contact data via Google Tink AEAD (`AES-256-GCM`) and throws `SecurityException` fail-closed if Tink storage is unavailable (never falling back to plaintext `SharedPreferences`).
2. **Ad-Hoc Mesh Peer Discovery Metadata**:
   While packet contents are encrypted with Tink AEAD, Nearby Connections advertisements and BLE beacon metadata are unencrypted at the physical radio layer. An adversary with a spectrum analyzer or BLE sniffer can detect the physical presence and packet frequency of mesh devices in their immediate vicinity.
3. **Decentralized Key Distribution & Web-of-Trust**:
   Public keys are currently exchanged during direct pairing. In the absence of a global certificate authority or established web-of-trust, initial ad-hoc key exchanges without out-of-band verification remain vulnerable to active local man-in-the-middle attacks.

---

## 5. TLS Certificate Pinning & Pin-Rotation Procedure

- **Enforcement Policy:** `core/data/build.gradle.kts` enables `BuildConfig.ENABLE_TLS_PINNING = true` strictly for `release` and `staging` build types (only `debug` builds leave pinning disabled so local `10.0.2.2` / HTTP dev testing works without a runtime bypass flag).
- **Primary + Backup Pin Configuration:** Set both SPKI SHA-256 hashes at build time via Gradle properties, `local.properties`, or environment variables:
  - `MESHLINK_TLS_HOST=api.yourdomain.org`
  - `MESHLINK_TLS_PIN_PRIMARY=sha256/<current-leaf-or-intermediate-spki-base64>`
  - `MESHLINK_TLS_PIN_BACKUP=sha256/<next-standby-key-spki-base64>`
- **Zero-Downtime Pin Rotation Runbook:**
  1. Generate a standby keypair offline and compute its SPKI hash (`openssl x509 -in cert.pem -pubkey -noout | openssl pkey -pubin -outform der | openssl dgst -sha256 -binary | base64`).
  2. Ship an app release with `MESHLINK_TLS_PIN_PRIMARY` (live cert) and `MESHLINK_TLS_PIN_BACKUP` (standby cert).
  3. Wait for active field installs to adopt the release containing the backup pin, then deploy the standby certificate on Caddy/ingress.
  4. In the following app release, promote the new live pin to `MESHLINK_TLS_PIN_PRIMARY` and rotate in a fresh `MESHLINK_TLS_PIN_BACKUP`.

---

## 6. Secret Audit, Git History Findings & Key Rotation Checklist

1. **Working Tree & History Scan Scope:**
   - Verified zero `.jks`, `.keystore`, `.pem`, `.p12`, `.env`, or `local.properties` files tracked in git (`git ls-files` and `git log --all --stat --full-history`).
   - Verified zero leaked third-party cloud/API secrets (`AKIA...`, `AIza...`, `ghp_...`, `sk-...`, `hf_...`) across non-log commits (`git grep` over `git rev-list --all`).
   - **Historical Logcat Finding:** Commits prior to `6bcf7e1` tracked `logs/startup_logcat.txt` containing Nearby Connections runtime log output (`ClientCert` / `serverCert` `-----BEGIN PRIVATE KEY-----` markers). `logs/` was untracked and gitignored in `6bcf7e1`.
   - **Development Placeholder Tokens:** Dev defaults (`meshlink_gw_dev_secret`, `meshlink_op_dev_secret`, `op_token_valid_1`) remain in `.env.example`, dev docs, and test fixtures only; `validate_production_configuration()` rejects startup in production/staging if any dev default is active.
2. **Mandatory Pre-Production Rotation List:**
   - Replace and rotate `JWT_SECRET`, `OPERATOR_TOKENS`, `GATEWAY_API_KEYS` (and `POSTGRES_PASSWORD`) with high-entropy secrets injected solely via deployment environment / secret store.
   - Re-enroll any physical field devices that ever synced with development keys via per-device ECDSA P-256 enrollment (`/api/v1/devices/enroll`) and leave legacy static `X-Gateway-Key` disabled in production.
   - Keep Android release signing keystores (`*.jks` / `*.keystore`) and `local.properties` strictly outside git and backup only in encrypted offline key vaults.
