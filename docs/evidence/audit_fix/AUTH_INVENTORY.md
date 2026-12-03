# Phase 0 & Phase 1 FastAPI Route-by-Route Authorization & Tenant Inventory

Generated from live FastAPI `app.router.routes` inspection (`76` routes: `74` HTTP, `2` WebSocket) at baseline `e9737ed` and updated after Phase 1 auth consolidation (`ec19945`), verified by `test_audit_phase1_authz_matrix.py`.

## Public / Operational Endpoints

| Method | Path | Auth Dependency | Permission Check | Tenant (`organization_id`) Scoping | Notes / Weakness |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `GET` | `/health`, `/healthz` | None (Intentional health probe) | Public | N/A | Returns DB status, migration head |
| `GET` | `/readyz`, `/health/ready` | None (Intentional readiness) | Public | N/A | DB, Redis, outbox lag |
| `GET` | `/metrics` | `METRICS_BEARER_TOKEN` / Prod JWT (`Permission.AUDIT_READ`) | Guarded in prod or when bearer token configured | N/A | **N7** fixed (`b3546ce`); internal dev scrape allowed when unset |
| `POST` | `/api/v1/auth/login` | Public login entrypoint | N/A | Resolves user's `organization_id` | Fixed (`ec19945`): bootstrap `OPERATOR_TOKENS` gated to `IS_DEV` (**C6/N2**); lockout + timing protection + PyJWT HS256 |
| `POST` | `/api/auth/token` | Public legacy login (`deprecated=True`) | N/A | Resolves user's `organization_id` | Fixed (`ec19945`): returns signed per-user PyJWT via `authenticate_user_credentials` (**C1/N2**) |
| `POST` | `/api/auth/logout` | Optional Bearer/Cookie JWT | Revokes active JWT if present | Clears cookies + bumps `token_version` | Fixed (`ec19945`, **C4**) |

## Legacy & Gateway Sync Endpoints (`cloud/backend/app/api/legacy_auth.py`, `gateway_sync.py`, `ws_stream.py`)

| Method | Path | Auth Dependency | Permission Check | Tenant Scoping | Notes / Weakness |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `POST` | `/api/auth/register` | `require_permission(USER_MANAGE)` | `user:manage` + `ROLE_HIERARCHY` | `actor.organization_id` | Fixed (`ec19945`, **C2**): `deprecated=True`, 12+ char policy, zero cross-org/role escalation |
| `POST` | `/api/auth/ws-ticket` | `require_permission(INCIDENT_READ)` | `incident:read` | `actor.organization_id` | Fixed (`ec19945`, **C4**) |
| `POST` | `/api/sync/sos`, `/api/v1/sync/sos` | `verify_gateway_actor` | `DEVICE` role + responder ownership on piggybacked assignment updates | Caller org (`org_id` in DB) + immutable `senderId` + cross-tenant UUID rejection (`REJECTED` receipt) | **C5** fixed (`999ef37`): cross-tenant overwrites blocked per-packet, Zero-Fabrication & monotonicity enforced |
| `POST` | `/api/sync/assignments/{assignment_id}/ack`, `/api/sync/assignments/{assignment_id}/status`, `/api/v1/sync/assignments/{assignment_id}/ack`, `/api/v1/sync/assignments/{assignment_id}/status` | `verify_gateway_actor` | `DEVICE` role implicit + responder ownership + state machine | Verifies `asgn.organization_id == actor.organization_id` (`404`) | Fixed (`999ef37`): shared `_sync_assignment_transition` helper enforces responder ownership and valid state transitions |
| `POST` | `/api/sync/nodes` | `verify_gateway_actor` | `DEVICE` role implicit | Verifies `node_entry.organization_id == caller_org` (`403`) | Zero-Fabrication `(0,0)->None` implemented |
| `POST`, `GET` | `/api/sync/location`, `/api/v1/sync/location` | `verify_gateway_actor` | `DEVICE` role implicit | `GET` filters `organization_id`; `POST` rejects cross-tenant `event_id` collisions (`403`) | **N6** fixed (`999ef37`) |
| `GET` | `/api/sos` | `require_permission(INCIDENT_READ)` | `incident:read` | Filters `organization_id == actor.organization_id` | Fixed (`ec19945`, **C4**) |
| `GET` | `/api/nodes` | `require_permission(RESPONDER_READ)` | `responder:read` | Filters `organization_id == actor.organization_id` | Fixed (`ec19945`, **C4**) |
| `POST` | `/api/v1/sos/{sos_id}/ack` | `require_permission(INCIDENT_TRIAGE)` | `incident:triage` | `_assert_sos_tenant_access` checks org (`404`); missing SOS & delivery record returns `404` | **C4** (`ec19945`) + **2.5** missing-row `404` (`999ef37`) fixed |
| `POST` | `/api/v1/push/subscribe` | `verify_gateway_actor` | `DEVICE` role implicit | Stores `actor.organization_id` | Bound to gateway actor org |
| `POST` | `/api/v1/push/web-subscribe` | `require_permission(INCIDENT_READ)` | `incident:read` | Stores `actor.organization_id` | Fixed (`ec19945`, **C4**) |
| `GET` | `/api/v1/sos/{sos_id}/delivery-status` | `require_permission(INCIDENT_READ)` | `incident:read` | `_assert_sos_tenant_access` + `delivery_records` | Fixed (`ec19945`, **C4**) |
| `WS` | `/ws/alerts`, `/ws/events` | Ticket / `sec-websocket-protocol` / JSON `{type:"auth"}` | `resolve_jwt_actor` + `Permission.INCIDENT_READ` + `IS_DEV` static token gate | `alert_manager` tags `ws_org_id` + `MAX_WS_CONNECTIONS_PER_ORG` + live `token_version` recheck | **C4/C3** (`ec19945`) + **3.2** (`b3546ce`) fixed |

## Versioned API (`/api/v1/*`) Endpoints

| Method | Path | Auth Dependency | Permission Check | Tenant Scoping | Notes / Weakness |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/auth/logout` | `get_current_actor` | Valid actor | Clears cookies + bumps `user.token_version` | Unified `rbac.py` |
| `GET` | `/api/v1/auth/me` | `get_current_actor` | Valid actor | Returns `actor.organization_id` | **C3** fixed (`ec19945`): static token pins `OPERATOR_TOKEN_ORG` |
| `POST` | `/api/v1/auth/ws-ticket` | `require_permission(INCIDENT_READ)` | `incident:read` | Binds ticket to `actor.organization_id` | **C3** fixed (`ec19945`) |
| `POST` | `/api/v1/devices/enroll` | `_authorize_device_key_rotation` / open in `IS_DEV` | `RESPONDER_MANAGE` or `DEVICE_ENROLL` when authed | Uses `resolve_jwt_actor` or `OPERATOR_TOKEN_ORG` | **C6/N1** fixed (`ec19945`) |
| `GET` | `/api/v1/devices` | `require_permission(TEAM_READ)` | `team:read` | Filters `DeviceModel.organization_id == actor.organization_id` | Clean |
| `GET` | `/api/v1/devices/{device_id}` | `require_permission(TEAM_READ)` | `team:read` | Filters `organization_id` (`404`) | Clean |
| `PATCH` | `/api/v1/devices/{device_id}/status` | `require_permission(RESPONDER_MANAGE)` | `responder:manage` | Filters `organization_id` (`404`) | Clean |
| `DELETE` | `/api/v1/devices/{device_id}` | `require_permission(RESPONDER_MANAGE)` | `responder:manage` | Filters `organization_id` (`404`) | Clean |
| `POST` | `/api/v1/devices/{device_id}/heartbeat` | `require_permission(DEVICE_TELEMETRY)` | `device:telemetry` | Filters `DeviceModel.organization_id == actor.organization_id` | Fixed (`ec19945`, **N4**) |
| `POST` | `/api/v1/incidents` | `require_permission(INCIDENT_CREATE)` | `incident:create` | Uses `actor.organization_id` | **C3** fixed (`ec19945`) |
| `GET`, `GET` | `/api/v1/incidents`, `/api/v1/incidents/{incident_id}` | `require_permission(INCIDENT_READ)` | `incident:read` | Scoped by `actor.organization_id` | Clean |
| `POST` | `/api/v1/incidents/{incident_id}/transition` | `get_current_actor` | Explicit `INCIDENT_CLOSE` or `INCIDENT_TRIAGE` inside handler | Passed `organization_id=actor.organization_id` | Uses runtime perm check cleanly |
| `POST` | `/api/v1/incidents/{incident_id}/links` | `require_permission(INCIDENT_TRIAGE)` | `incident:triage` | Both incidents scoped by `actor.organization_id` | Clean |
| `GET` | `/api/v1/incidents/{incident_id}/timeline` | `require_permission(INCIDENT_READ)` | `incident:read` | Incident scoped by `actor.organization_id` | Clean |
| `POST`, `GET`, `GET` | `/api/v1/responders`, `/api/v1/responders/{responder_id}` | `require_permission(RESPONDER_MANAGE / READ)` | Strict RBAC | Scoped by `actor.organization_id` | Clean |
| `POST`, `GET`, `POST` | `/api/v1/teams`, `/api/v1/teams/{team_id}/members` | `require_permission(TEAM_MANAGE / READ)` | Strict RBAC | Scoped by `actor.organization_id` | Clean |
| `POST`, `GET` | `/api/v1/incidents/{incident_id}/assignments` | `require_permission(ASSIGNMENT_DISPATCH / READ)` | Strict RBAC | Scoped by `actor.organization_id` | Clean |
| `POST` | `/api/v1/assignments/{assignment_id}/transition` | `get_current_actor` | Checked inside `dispatch_service.transition_assignment` | Scoped in service (`dispatch_service.py`) | Verify 404 vs 403 consistency |
| `GET` | `/api/v1/events/replay` | `require_permission(INCIDENT_READ)` | `incident:read` | Filters `StreamEventModel.organization_id == actor.organization_id` | Clean |
| `GET`..`POST` | All `14` routes under `/api/v1/admin/*` and `/api/v1/incidents/{id}/{reassign,escalate,close,ack}` (`admin.py`, `handover.py`) | `require_permission(...)` | Strict RBAC (`USER_MANAGE`, `AUDIT_READ`, `INCIDENT_*`, `ASSIGNMENT_DISPATCH`) | Scoped by `actor.organization_id` | Note `admin.py:348` queries `IncidentModel` by `asgn.incident_id` after `AssignmentModel.organization_id` check |
| `POST`, `GET` | All `5` routes under `/api/v1/maps/*` (`regions`, `retry`, `download`, `health`) | `verify_map_client` -> `get_current_actor` | Any authenticated actor (explicit allowlist in authz matrix) | Shared cell-snapped map cache (`0.08°` privacy grid; no raw coords) | No cross-tenant PII exposed; consider rate cap in Phase 3 |
