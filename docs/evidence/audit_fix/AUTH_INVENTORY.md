# Phase 0 FastAPI Route-by-Route Authorization & Tenant Inventory

Generated from live FastAPI `app.router.routes` inspection (`76` routes: `74` HTTP, `2` WebSocket) at commit `e9737ed`.

## Public / Operational Endpoints

| Method | Path | Auth Dependency | Permission Check | Tenant (`organization_id`) Scoping | Notes / Weakness |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `GET` | `/health`, `/healthz` | None (Intentional health probe) | Public | N/A | Returns DB status, migration head |
| `GET` | `/readyz`, `/health/ready` | None (Intentional readiness) | Public | N/A | DB, Redis, outbox lag |
| `GET` | `/metrics` | None (**Gap**: unauthenticated Prometheus scrape) | None | N/A | Should allow internal network / optional bearer guard |
| `POST` | `/api/v1/auth/login` | Public login entrypoint | N/A | Resolves user's `organization_id` | Accepts bootstrap token outside `IS_DEV` if `username in ("operator","admin")` and no DB user (**C6/N2**) |
| `POST` | `/api/auth/token` | Public legacy login | N/A | Hardcoded/static token | **C1**: Hands static `OPERATOR_TOKEN` (`commander`) to `viewer`; **N2**: matches bootstrap token regardless of username/env |
| `POST` | `/api/auth/logout` | None | None | Clears cookies only | Does NOT bump `token_version` (**C4**) |

## Legacy & Gateway Sync Endpoints (`cloud/backend/app/api/legacy_auth.py`, `gateway_sync.py`, `ws_stream.py`)

| Method | Path | Auth Dependency | Permission Check | Tenant Scoping | Notes / Weakness |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `POST` | `/api/auth/register` | `verify_operator_read` | **NONE** (`verify_operator_read` only) | Hardcodes `"org-default"` | **C2**: Any operator/dispatcher/viewer with read token can mint `role=admin`; weak 6-char min password |
| `POST` | `/api/auth/ws-ticket` | `get_operator_read_org` | **NONE** | Uses JWT `org_id` or `"org-default"` | **C4**: JWT revocation/inactive user NOT checked in `get_operator_read_org` |
| `POST` | `/api/sync/sos`, `/api/v1/sync/sos` | `verify_gateway_actor` | `DEVICE` role implicit | Caller org (`org_id` in DB) | **C5**: Unscoped `SosPacketModel.uuid` & `IncidentModel.id` lookup lets Org B overwrite Org A; allows `X-Organization-Id` for un-enrolled dev gateway keys |
| `POST` | `/api/sync/assignments/{assignment_id}/ack`, `/api/sync/assignments/{assignment_id}/status`, `/api/v1/sync/assignments/{assignment_id}/ack`, `/api/v1/sync/assignments/{assignment_id}/status` | `verify_gateway_actor` | `DEVICE` role implicit | Verifies `asgn.organization_id == actor.organization_id` (`404`) | Safe tenant check post-lookup; relies on `verify_gateway_actor` |
| `POST` | `/api/sync/nodes` | `verify_gateway_actor` | `DEVICE` role implicit | Verifies `node_entry.organization_id == caller_org` (`403`) | Zero-Fabrication `(0,0)->None` implemented |
| `POST`, `GET` | `/api/sync/location`, `/api/v1/sync/location` | `verify_gateway_actor` | `DEVICE` role implicit | `GET` filters `organization_id`; **`POST` lookup by `event_id` unscoped!** | **Gap (Phase 2)**: `LocationEventModel.event_id == ev.eventId` lookup (`gateway_sync.py:526`) is unscoped across tenants |
| `GET` | `/api/sos` | `get_operator_read_org` | **NONE** (accepts JWT without role check) | Filters `organization_id == caller_org` | **C4**: `get_operator_read_org` ignores `is_active`, `status`, and `token_version` |
| `GET` | `/api/nodes` | `get_operator_read_org` | **NONE** | Filters `organization_id == caller_org` | **C4**: `get_operator_read_org` ignores JWT revocation/active status |
| `POST` | `/api/v1/sos/{sos_id}/ack` | `get_operator_read_org` | **NONE** (write operation callable by `viewer`!) | `_assert_sos_tenant_access` allows missing row (`None`) | **C4** (revoked JWT) + **2.5** (viewer acks; missing SOS doesn't 404) |
| `POST` | `/api/v1/push/subscribe` | `verify_gateway_actor` | `DEVICE` role implicit | Stores `actor.organization_id` | Bound to gateway actor org |
| `POST` | `/api/v1/push/web-subscribe` | `get_operator_read_org` | **NONE** (missing write/subscription check) | Stores `caller_org` | **C4**: JWT revocation bypassed |
| `GET` | `/api/v1/sos/{sos_id}/delivery-status` | `get_operator_read_org` | **NONE** | `_assert_sos_tenant_access` + `delivery_records` | **C4**: JWT revocation bypassed; in-memory dict lookup after access check |
| `WS` | `/ws/alerts`, `/ws/events` | Ticket / `sec-websocket-protocol` / JSON `{type:"auth"}` | **NONE** | `alert_manager` tags connection with `ws_org_id` | **C4**: JWT in WS auth message ignores `is_active`, `status`, `token_version`; static operator token allowed (`3.2`), global `50` cap |

## Versioned API (`/api/v1/*`) Endpoints

| Method | Path | Auth Dependency | Permission Check | Tenant Scoping | Notes / Weakness |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/auth/logout` | `get_current_actor` | Valid actor | Clears cookies + bumps `user.token_version` | Secure on v1 routes; legacy routes still ignore `token_version` (**C4**) |
| `GET` | `/api/v1/auth/me` | `get_current_actor` | Valid actor | Returns `actor.organization_id` implicitly via claims/DB | Affected by **C3** (static operator token + `X-Organization-Id` spoofs org) |
| `POST` | `/api/v1/auth/ws-ticket` | `require_permission(INCIDENT_READ)` | `incident:read` | Binds ticket to `actor.organization_id` | Affected by **C3** when using static token |
| `POST` | `/api/v1/devices/enroll` | Custom `_authorize_device_key_rotation` / open in `IS_DEV` | `RESPONDER_MANAGE` or `DEVICE_ENROLL` when authed | Rejects non-default `X-Organization-Id` if unauthed | **C6/N1**: `_authorize_device_key_rotation` omits `token_version` check & lets static operator token override org via `return ""` |
| `GET` | `/api/v1/devices` | `require_permission(TEAM_READ)` | `team:read` | Filters `DeviceModel.organization_id == actor.organization_id` | Clean |
| `GET` | `/api/v1/devices/{device_id}` | `require_permission(TEAM_READ)` | `team:read` | Filters `organization_id` (`404`) | Clean |
| `PATCH` | `/api/v1/devices/{device_id}/status` | `require_permission(RESPONDER_MANAGE)` | `responder:manage` | Filters `organization_id` (`404`) | Clean |
| `DELETE` | `/api/v1/devices/{device_id}` | `require_permission(RESPONDER_MANAGE)` | `responder:manage` | Filters `organization_id` (`404`) | Clean |
| `POST` | `/api/v1/devices/{device_id}/heartbeat` | `require_permission(DEVICE_TELEMETRY)` | `device:telemetry` | **MISSING** `organization_id` filter on `DeviceModel` query! | **N4**: Operator/device with telemetry perm can update any org's device heartbeat (`devices.py:345`) |
| `POST` | `/api/v1/incidents` | `require_permission(INCIDENT_CREATE)` | `incident:create` | Uses `actor.organization_id` | Affected by **C3** if static operator token used |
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
| `POST`, `GET` | All `5` routes under `/api/v1/maps/*` (`regions`, `retry`, `download`, `health`) | `verify_map_client` -> `get_current_actor` | **No `Permission` check** (`viewer` or any role allowed) | Shared cell-snapped map cache (`0.08°` privacy grid; no raw coords) | Recommend adding `Permission` / rate bounds; no cross-tenant PII exposed |
