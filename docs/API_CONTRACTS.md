# Nexus Support (RescueMesh) — Canonical API & Contract Specification

**Specification Version:** 1.0  
**Effective Date:** 2026-11-01  
**Status:** Approved / Enforced  

---

## 1. Authentication & Role Separation

The platform strictly isolates write ingestion capabilities from operations center monitoring to prevent unauthorized injection of false SOS beacons or telemetry poisoning.

| Role | Permitted Headers | Permissions | Endpoints |
|---|---|---|---|
| **Gateway Node** | `X-Device-Id`, `X-Device-Timestamp`, `X-Device-Nonce`, `X-Device-Signature` (ECDSA P-256), or `X-Gateway-Key` (`ENVIRONMENT=development` only) | WRITE-ONLY (Device SOS/Node/Location sync, scoped by DB `organization_id`) | `POST /api/v1/sync/sos`, `POST /api/sync/nodes`, `POST /api/v1/sync/location` |
| **Tactical Operator** | `Authorization: Bearer <jwt>` (`PyJWT HS256`) or HttpOnly session cookie + `X-CSRF-Token` (static `OPERATOR_TOKENS` pinned to `OPERATOR_TOKEN_ORG`) | RBAC-scoped per role (`viewer`, `responder`, `dispatcher`, `commander`, `admin`) | `GET /api/sos`, `GET /api/nodes`, `POST /api/v1/auth/ws-ticket`, `/api/v1/*` |
| **Anonymous/Client** | None | Public health probe only (`/metrics` requires `METRICS_BEARER_TOKEN` or production admin `AUDIT_READ` JWT) | `GET /health`, `GET /health/ready` |

---

## 2. Gateway Ingestion Contracts

### 2.1 SOS Packet Ingestion Envelope
- **Endpoint:** `POST /api/v1/sync/sos` (Alias: `POST /api/sync/sos`)
- **Headers:** `X-Gateway-Key: <secret>`
- **Content-Type:** `application/json`
- **Batch Limit:** 500 items per request

#### Payload Schema
```json
[
  {
    "uuid": "550e8400-e29b-41d4-a716-446655440000",
    "senderId": "node-alpha-99",
    "senderName": "Search Team Lead",
    "emergencyType": "MEDICAL",
    "severity": 8,
    "latitude": 37.774929,
    "longitude": -122.419416,
    "gpsFixAvailable": true,
    "message": "Trauma victim stabilized, stretcher required",
    "timestamp": 1726815600000,
    "status": "PENDING",
    "hopCount": 2
  }
]
```

#### Field Specifications:
- `uuid` (string, 1-128 chars, required): Cryptographically unique UUID.
- `senderId` (string, 1-128 chars, required): Public cryptographic identity or node ID.
- `senderName` (string, 0-128 chars): Human-readable alias or unit name.
- `emergencyType` (string, required): `MEDICAL` | `FIRE` | `FLOOD` | `EARTHQUAKE` | `SECURITY` | `TRAPPED` | `LOST` | `OTHER`.
- `severity` (integer, 1-10, required): Triage priority level (1 = lowest, 10 = critical).
- `latitude` (float, nullable, -90.0 to 90.0): GPS latitude or `null` if no fix available.
- `longitude` (float, nullable, -180.0 to 180.0): GPS longitude or `null` if no fix available.
- `gpsFixAvailable` (boolean, optional, default true): Explicit indication of whether GPS hardware had a truthful fix when beacon was created.
- `message` (string, max 4096 chars, required): Emergency text or triage notes.
- `timestamp` (integer, epoch milliseconds or seconds, required).
- `status` (string, required): `PENDING` | `SENT` | `DELIVERED` | `ACKNOWLEDGED` | `RELAYED` | `CANCELLED`.
- `hopCount` (integer, 0-255, optional, default 0): Number of mesh hops traversed.

#### Ingestion Response Schema (Per-Packet Sync Receipts):
Accepted packets return `"synced": true`; rejected packets (cross-tenant UUID conflict, `senderId` mismatch, or invalid timestamp bounds) return `"synced": false` without failing valid packets in the same batch:
```json
{
  "status": "success",
  "synced_count": 1,
  "receipts": [
    {
      "uuid": "550e8400-e29b-41d4-a716-446655440000",
      "status": "ACKNOWLEDGED",
      "synced": true
    }
  ]
}
```

---

## 3. WebSocket Real-Time Alert Stream

- **Endpoint:** `GET /ws/alerts?ticket=<ticket>`
- **Ticket Expiration:** 30 seconds, single-use, tenant-bound, issued via `POST /api/v1/auth/ws-ticket` (deprecated alias: `POST /api/auth/ws-ticket`). Per-organization cap (`MAX_WS_CONNECTIONS_PER_ORG`) and live mid-session `token_version` / logout revocation are enforced.
- **Payload Event Type:** `sos_alert`

```json
{
  "type": "sos_alert",
  "packet": {
    "uuid": "550e8400-e29b-41d4-a716-446655440000",
    "senderId": "node-alpha-99",
    "senderName": "Search Team Lead",
    "emergencyType": "MEDICAL",
    "severity": 8,
    "latitude": 37.774929,
    "longitude": -122.419416,
    "gpsFixAvailable": true,
    "message": "Trauma victim stabilized, stretcher required",
    "timestamp": 1726815600000,
    "status": "PENDING",
    "hopCount": 2
  }
}
```

