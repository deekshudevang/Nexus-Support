// API client configuration for MeshLink Dashboard
// HARD RULE: Zero secrets in VITE_* environment variables, sessionStorage, or localStorage.

import type {
  AcknowledgementRecord,
  ActorProfile,
  AdminHealth,
  NodeTelemetry,
  ResponderUnit,
  SosIncident,
  StatusChainResponse,
  StreamEvent,
  TeamSummary,
} from './types/tactical';

export const COOKIE_SESSION_MARKER = '__cookie_session__';
const CSRF_COOKIE_NAME = 'meshlink_csrf';
let inMemoryCsrfToken: string | null = null;

export interface RuntimeConfig {
  apiUrl?: string;
  wsUrl?: string;
}

export type HttpError = Error & {
  status?: number;
  detail?: unknown;
};

interface ErrorBody {
  detail?: unknown;
}

declare global {
  var __MESHLINK_CONFIG__: RuntimeConfig | undefined;
}

export function setCsrfToken(value: string | null | undefined): void {
  inMemoryCsrfToken = value || null;
}

export function getCsrfToken(): string | null {
  if (typeof document !== 'undefined' && document.cookie) {
    const cookies = document.cookie.split(';');
    for (const part of cookies) {
      const idx = part.indexOf('=');
      if (idx === -1) continue;
      const key = part.slice(0, idx).trim();
      if (key === CSRF_COOKIE_NAME) {
        return decodeURIComponent(part.slice(idx + 1).trim());
      }
    }
  }
  return inMemoryCsrfToken;
}

export function buildAuthHeaders(
  token: string | null | undefined,
  method = 'GET',
  extra: Record<string, string> = {}
): Record<string, string> {
  const headers: Record<string, string> = {
    Accept: 'application/json',
    ...extra,
  };
  if (token && token !== COOKIE_SESSION_MARKER) {
    headers.Authorization = `Bearer ${token}`;
  }
  if (['POST', 'PUT', 'PATCH', 'DELETE'].includes(String(method || 'GET').toUpperCase())) {
    const csrf = getCsrfToken();
    if (csrf) {
      headers['X-CSRF-Token'] = csrf;
    }
  }
  return headers;
}

let runtimeConfig: RuntimeConfig = {};

export function setRuntimeConfig(config: RuntimeConfig = {}): void {
  runtimeConfig = config && typeof config === 'object' ? { ...config } : {};
}

export async function loadRuntimeConfig(
  fetchImpl: typeof globalThis.fetch = globalThis.fetch
): Promise<RuntimeConfig> {
  if (typeof fetchImpl !== 'function') return runtimeConfig;
  try {
    const res = await fetchImpl('/config.json', { cache: 'no-store' });
    if (res && res.ok) {
      const data = (await res.json()) as RuntimeConfig;
      setRuntimeConfig(data);
    }
  } catch {
    // Fallback cleanly to Vite build-time env vars when /config.json is unavailable
  }
  return runtimeConfig;
}

export const getApiBaseUrl = (): string => {
  const runtimeApi = runtimeConfig.apiUrl || globalThis.__MESHLINK_CONFIG__?.apiUrl;
  if (runtimeApi && String(runtimeApi).trim()) {
    return String(runtimeApi).trim().replace(/\/+$/, '');
  }
  if (import.meta.env.VITE_API_URL && import.meta.env.VITE_API_URL.trim()) {
    return import.meta.env.VITE_API_URL.trim().replace(/\/+$/, '');
  }
  if (import.meta.env.DEV || import.meta.env.MODE === 'test') {
    return 'http://localhost:8000';
  }
  throw new Error('VITE_API_URL is not configured for production dashboard bundle.');
};

export const getWsBaseUrl = (): string => {
  const runtimeWs = runtimeConfig.wsUrl || globalThis.__MESHLINK_CONFIG__?.wsUrl;
  if (runtimeWs && String(runtimeWs).trim()) {
    return String(runtimeWs).trim().replace(/\/+$/, '');
  }
  if (import.meta.env.VITE_WS_URL && import.meta.env.VITE_WS_URL.trim()) {
    return import.meta.env.VITE_WS_URL.trim().replace(/\/+$/, '');
  }
  const apiBase = getApiBaseUrl();
  if (apiBase.startsWith('https://')) {
    return apiBase.replace('https://', 'wss://');
  }
  return apiBase.replace('http://', 'ws://');
};

function buildHttpError(response: Response, errorBody: ErrorBody, fallbackMessage: string): HttpError {
  const detailText = typeof errorBody?.detail === 'string' ? errorBody.detail : undefined;
  const err = new Error(detailText || `${fallbackMessage} (${response.status})`) as HttpError;
  err.status = response.status;
  err.detail = errorBody?.detail;
  return err;
}

export async function fetchSosPackets(
  token: string | null,
  severityMin: number | null = null
): Promise<SosIncident[]> {
  const baseUrl = getApiBaseUrl();
  const url = new URL(`${baseUrl}/api/sos`);
  if (severityMin !== null && severityMin !== undefined) {
    url.searchParams.set('severity_min', String(severityMin));
  }

  const response = await fetch(url.toString(), {
    credentials: 'include',
    headers: buildAuthHeaders(token, 'GET'),
  });

  if (!response.ok) {
    const errorBody = (await response.json().catch(() => ({}))) as ErrorBody;
    throw buildHttpError(response, errorBody, 'Failed to fetch SOS packets');
  }

  return (await response.json()) as SosIncident[];
}

export async function fetchNodes(token: string | null): Promise<NodeTelemetry[]> {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(`${baseUrl}/api/nodes`, {
    credentials: 'include',
    headers: buildAuthHeaders(token, 'GET'),
  });

  if (!response.ok) {
    const errorBody = (await response.json().catch(() => ({}))) as ErrorBody;
    throw buildHttpError(response, errorBody, 'Failed to fetch nodes');
  }

  return (await response.json()) as NodeTelemetry[];
}

export async function requestWsTicket(token: string | null): Promise<string> {
  const baseUrl = getApiBaseUrl();
  let response = await fetch(`${baseUrl}/api/v1/auth/ws-ticket`, {
    method: 'POST',
    credentials: 'include',
    headers: buildAuthHeaders(token, 'POST'),
  });

  if (response.status === 404 || response.status === 405) {
    response = await fetch(`${baseUrl}/api/auth/ws-ticket`, {
      method: 'POST',
      credentials: 'include',
      headers: buildAuthHeaders(token, 'POST'),
    });
  }

  if (!response.ok) {
    const errorBody = (await response.json().catch(() => ({}))) as ErrorBody;
    throw buildHttpError(response, errorBody, 'Failed to obtain WebSocket ticket');
  }

  const data = (await response.json()) as { ticket: string };
  return data.ticket;
}

export interface LoginResponse {
  role?: string;
  username?: string;
  csrf_token?: string;
  access_token?: string;
  token?: string;
}

export async function loginOperator(password: string, username = 'operator'): Promise<LoginResponse> {
  const baseUrl = getApiBaseUrl();
  if (username && username.trim() && username.trim() !== 'operator') {
    const v1Resp = await fetch(`${baseUrl}/api/v1/auth/login`, {
      method: 'POST',
      credentials: 'include',
      headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
      body: JSON.stringify({ username: username.trim(), password }),
    });
    if (v1Resp.ok) {
      const data = (await v1Resp.json()) as LoginResponse;
      if (data?.csrf_token) setCsrfToken(data.csrf_token);
      return { role: data.role, username: data.username, csrf_token: data.csrf_token };
    }
    if (v1Resp.status !== 404 && v1Resp.status !== 405) {
      const errorBody = (await v1Resp.json().catch(() => ({}))) as ErrorBody;
      throw buildHttpError(v1Resp, errorBody, 'Invalid operator credentials');
    }
  }
  const response = await fetch(`${baseUrl}/api/auth/token`, {
    method: 'POST',
    credentials: 'include',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'application/json',
    },
    body: JSON.stringify({
      username: username || 'operator',
      password,
    }),
  });

  if (!response.ok) {
    const errorBody = (await response.json().catch(() => ({}))) as ErrorBody;
    throw buildHttpError(response, errorBody, 'Invalid operator credentials');
  }

  const data = (await response.json()) as LoginResponse;
  if (data?.csrf_token) setCsrfToken(data.csrf_token);
  return data;
}

export async function logoutOperator(token: string = COOKIE_SESSION_MARKER): Promise<void> {
  const baseUrl = getApiBaseUrl();
  try {
    const resp = await fetch(`${baseUrl}/api/v1/auth/logout`, {
      method: 'POST',
      credentials: 'include',
      headers: buildAuthHeaders(token, 'POST'),
    });
    if (resp.status === 404 || resp.status === 405) {
      await fetch(`${baseUrl}/api/auth/logout`, {
        method: 'POST',
        credentials: 'include',
        headers: buildAuthHeaders(token, 'POST'),
      });
    }
  } finally {
    inMemoryCsrfToken = null;
  }
}

export interface IncidentQueryParams {
  status?: string;
  priority?: string | number;
  min_severity?: string | number;
  severity_min?: string | number;
}

export async function fetchV1Incidents(
  token: string | null,
  params: IncidentQueryParams = {}
): Promise<unknown[]> {
  const baseUrl = getApiBaseUrl();
  const url = new URL(`${baseUrl}/api/v1/incidents`);
  if (params.status) url.searchParams.set('status', params.status);
  if (params.priority != null && params.priority !== '')
    url.searchParams.set('priority', String(params.priority));
  const minSeverity = params.min_severity ?? params.severity_min;
  if (minSeverity != null && minSeverity !== '') {
    url.searchParams.set('min_severity', String(minSeverity));
  }

  const response = await fetch(url.toString(), {
    credentials: 'include',
    headers: buildAuthHeaders(token, 'GET'),
  });

  if (!response.ok) {
    const errorBody = (await response.json().catch(() => ({}))) as ErrorBody;
    throw buildHttpError(response, errorBody, 'Failed to fetch v1 incidents');
  }

  return (await response.json()) as unknown[];
}

export interface ResponderQueryParams {
  availability?: string;
  responder_type?: string;
}

export async function fetchV1Responders(
  token: string | null,
  params: ResponderQueryParams = {}
): Promise<ResponderUnit[]> {
  const baseUrl = getApiBaseUrl();
  const url = new URL(`${baseUrl}/api/v1/responders`);
  if (params.availability) url.searchParams.set('availability', params.availability);
  if (params.responder_type) url.searchParams.set('responder_type', params.responder_type);

  const response = await fetch(url.toString(), {
    credentials: 'include',
    headers: buildAuthHeaders(token, 'GET'),
  });

  if (!response.ok) {
    const errorBody = (await response.json().catch(() => ({}))) as ErrorBody;
    throw buildHttpError(response, errorBody, 'Failed to fetch responders');
  }

  return (await response.json()) as ResponderUnit[];
}

export async function fetchV1Teams(token: string | null): Promise<TeamSummary[]> {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(`${baseUrl}/api/v1/teams`, {
    credentials: 'include',
    headers: buildAuthHeaders(token, 'GET'),
  });

  if (!response.ok) {
    const errorBody = (await response.json().catch(() => ({}))) as ErrorBody;
    throw buildHttpError(response, errorBody, 'Failed to fetch teams');
  }

  return (await response.json()) as TeamSummary[];
}

export interface CreateAssignmentPayload {
  incident_id: string;
  responder_id?: string | null;
  team_id?: string | null;
}

export async function createV1Assignment(
  token: string | null,
  assignmentData: CreateAssignmentPayload
): Promise<Record<string, unknown>> {
  const baseUrl = getApiBaseUrl();
  const incidentId = assignmentData.incident_id;
  if (!incidentId) {
    throw new Error('incident_id is required to create an assignment');
  }
  const payload = {
    responder_id: assignmentData.responder_id,
    team_id: assignmentData.team_id || null,
  };
  const response = await fetch(`${baseUrl}/api/v1/incidents/${encodeURIComponent(incidentId)}/assignments`, {
    method: 'POST',
    credentials: 'include',
    headers: buildAuthHeaders(token, 'POST', { 'Content-Type': 'application/json' }),
    body: JSON.stringify(payload),
  });

  if (!response.ok) {
    const errorBody = (await response.json().catch(() => ({}))) as ErrorBody;
    throw buildHttpError(response, errorBody, 'Assignment failed');
  }

  return (await response.json()) as Record<string, unknown>;
}

export async function fetchV1Replay(
  token: string | null,
  sinceSeq = 0,
  limit = 50
): Promise<{ events?: StreamEvent[]; latest_seq?: number }> {
  const baseUrl = getApiBaseUrl();
  const url = new URL(`${baseUrl}/api/v1/events/replay`);
  url.searchParams.set('since_seq', String(sinceSeq));
  url.searchParams.set('limit', String(limit));

  const response = await fetch(url.toString(), {
    credentials: 'include',
    headers: buildAuthHeaders(token, 'GET'),
  });

  if (!response.ok) {
    const errorBody = (await response.json().catch(() => ({}))) as ErrorBody;
    throw new Error(
      (typeof errorBody.detail === 'string' && errorBody.detail) ||
        `Failed to replay events (${response.status})`
    );
  }

  return (await response.json()) as { events?: StreamEvent[]; latest_seq?: number };
}

interface JsonRequestOptions extends Omit<RequestInit, 'headers'> {
  headers?: Record<string, string>;
}

async function authJsonFetch<T = Record<string, unknown>>(
  token: string | null,
  path: string,
  options: JsonRequestOptions = {}
): Promise<T> {
  const baseUrl = getApiBaseUrl();
  const method = options.method || 'GET';
  const response = await fetch(`${baseUrl}${path}`, {
    ...options,
    credentials: 'include',
    headers: buildAuthHeaders(token, method, {
      ...(options.body ? { 'Content-Type': 'application/json' } : {}),
      ...(options.headers || {}),
    }),
  });
  if (!response.ok) {
    const errorBody = (await response.json().catch(() => ({}))) as ErrorBody;
    throw buildHttpError(response, errorBody, `Request failed: ${path}`);
  }
  return (await response.json()) as T;
}

export const fetchCurrentActor = (token: string | null): Promise<ActorProfile> =>
  authJsonFetch<ActorProfile>(token, '/api/v1/auth/me');

export const fetchAdminHealth = (token: string | null): Promise<AdminHealth> =>
  authJsonFetch<AdminHealth>(token, '/api/v1/admin/health');

export const fetchIncidentStatusChain = (
  token: string | null,
  incidentId: string
): Promise<StatusChainResponse> =>
  authJsonFetch<StatusChainResponse>(
    token,
    `/api/v1/admin/incidents/${encodeURIComponent(incidentId)}/status-chain`
  );

export const reassignV1Assignment = (
  token: string | null,
  incidentId: string,
  data: Record<string, unknown>
): Promise<Record<string, unknown>> =>
  authJsonFetch(token, `/api/v1/incidents/${encodeURIComponent(incidentId)}/reassign`, {
    method: 'POST',
    body: JSON.stringify(data),
  });

export const escalateIncident = (
  token: string | null,
  incidentId: string,
  reason?: string | null
): Promise<Record<string, unknown>> =>
  authJsonFetch(token, `/api/v1/incidents/${encodeURIComponent(incidentId)}/escalate`, {
    method: 'POST',
    body: JSON.stringify({ reason: reason || null }),
  });

export const closeIncidentWithNotes = (
  token: string | null,
  incidentId: string,
  notes: string,
  targetStatus = 'RESOLVED'
): Promise<Record<string, unknown>> =>
  authJsonFetch(token, `/api/v1/incidents/${encodeURIComponent(incidentId)}/close`, {
    method: 'POST',
    body: JSON.stringify({ notes, target_status: targetStatus }),
  });

export const checkUnacknowledgedEscalations = (
  token: string | null,
  timeoutSec = 300
): Promise<Record<string, unknown>> =>
  authJsonFetch(token, '/api/v1/admin/escalations/check', {
    method: 'POST',
    body: JSON.stringify({ timeout_sec: timeoutSec }),
  });

export const fetchV1Devices = (token: string | null): Promise<unknown[]> =>
  authJsonFetch<unknown[]>(token, '/api/v1/devices');

export const updateDeviceStatus = (
  token: string | null,
  deviceId: string,
  status: string
): Promise<Record<string, unknown>> =>
  authJsonFetch(token, `/api/v1/devices/${encodeURIComponent(deviceId)}/status`, {
    method: 'PATCH',
    body: JSON.stringify({ status }),
  });

export const revokeV1Device = (token: string | null, deviceId: string): Promise<Record<string, unknown>> =>
  authJsonFetch(token, `/api/v1/devices/${encodeURIComponent(deviceId)}`, { method: 'DELETE' });

export const fetchAdminUsers = (token: string | null): Promise<unknown[]> =>
  authJsonFetch<unknown[]>(token, '/api/v1/admin/users');

export const createAdminUser = (
  token: string | null,
  userData: Record<string, unknown>
): Promise<Record<string, unknown>> =>
  authJsonFetch(token, '/api/v1/admin/users', { method: 'POST', body: JSON.stringify(userData) });

export const updateAdminUser = (
  token: string | null,
  userId: string | number,
  patch: Record<string, unknown>
): Promise<Record<string, unknown>> =>
  authJsonFetch(token, `/api/v1/admin/users/${encodeURIComponent(userId)}`, {
    method: 'PATCH',
    body: JSON.stringify(patch),
  });

export interface AuditLogFilters {
  event_type?: string;
  actor_id?: string;
  target_type?: string;
  limit?: number;
}

export const fetchAuditLogs = (token: string | null, filters: AuditLogFilters = {}): Promise<unknown[]> => {
  const qs = new URLSearchParams();
  if (filters.event_type) qs.set('event_type', filters.event_type);
  if (filters.actor_id) qs.set('actor_id', filters.actor_id);
  if (filters.target_type) qs.set('target_type', filters.target_type);
  if (filters.limit) qs.set('limit', String(filters.limit));
  const query = qs.toString();
  return authJsonFetch<unknown[]>(token, `/api/v1/admin/audit-logs${query ? `?${query}` : ''}`);
};

export const fetchAdminPushDeliveries = (token: string | null): Promise<unknown[]> =>
  authJsonFetch<unknown[]>(token, '/api/v1/admin/push/deliveries');

export const fetchAdminPushDlq = (token: string | null): Promise<unknown[]> =>
  authJsonFetch<unknown[]>(token, '/api/v1/admin/push/dlq');

export const replayAdminPushDlq = (
  token: string | null,
  dlqId: string | number
): Promise<Record<string, unknown>> =>
  authJsonFetch(token, `/api/v1/admin/push/dlq/${encodeURIComponent(dlqId)}/replay`, { method: 'POST' });

export async function exportAuditLogsCsv(
  token: string | null,
  filters: AuditLogFilters = {}
): Promise<string> {
  const baseUrl = getApiBaseUrl();
  const url = new URL(`${baseUrl}/api/v1/admin/audit-logs/export`);
  if (filters.event_type) url.searchParams.set('event_type', filters.event_type);
  if (filters.actor_id) url.searchParams.set('actor_id', filters.actor_id);
  if (filters.target_type) url.searchParams.set('target_type', filters.target_type);
  const response = await fetch(url.toString(), {
    credentials: 'include',
    headers: buildAuthHeaders(token, 'GET', { Accept: 'text/csv' }),
  });
  if (!response.ok) {
    throw new Error(`Audit CSV export failed (${response.status})`);
  }
  return response.text();
}

export const fetchShiftHandovers = (token: string | null, limit = 50): Promise<unknown[]> =>
  authJsonFetch<unknown[]>(token, `/api/v1/admin/shift-handover?limit=${encodeURIComponent(limit)}`);

export const createShiftHandover = (
  token: string | null,
  payload: Record<string, unknown>
): Promise<Record<string, unknown>> =>
  authJsonFetch(token, '/api/v1/admin/shift-handover', {
    method: 'POST',
    body: JSON.stringify(payload),
  });

export const acknowledgeIncident = (
  token: string | null,
  incidentId: string,
  note: string | null = null
): Promise<Partial<AcknowledgementRecord>> =>
  authJsonFetch<Partial<AcknowledgementRecord>>(
    token,
    `/api/v1/incidents/${encodeURIComponent(incidentId)}/ack`,
    {
      method: 'POST',
      body: JSON.stringify({ note: note || null }),
    }
  );
