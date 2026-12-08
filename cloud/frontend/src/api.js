// API client configuration for MeshLink Dashboard
// HARD RULE: Zero secrets in VITE_* environment variables, sessionStorage, or localStorage.

export const COOKIE_SESSION_MARKER = '__cookie_session__';
const CSRF_COOKIE_NAME = 'meshlink_csrf';
let inMemoryCsrfToken = null;

export function setCsrfToken(value) {
  inMemoryCsrfToken = value || null;
}

export function getCsrfToken() {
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

export function buildAuthHeaders(token, method = 'GET', extra = {}) {
  const headers = {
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

let runtimeConfig = {};

export function setRuntimeConfig(config = {}) {
  runtimeConfig = config && typeof config === 'object' ? { ...config } : {};
}

export async function loadRuntimeConfig(fetchImpl = globalThis.fetch) {
  if (typeof fetchImpl !== 'function') return runtimeConfig;
  try {
    const res = await fetchImpl('/config.json', { cache: 'no-store' });
    if (res && res.ok) {
      const data = await res.json();
      setRuntimeConfig(data);
    }
  } catch {
    // Fallback cleanly to Vite build-time env vars when /config.json is unavailable
  }
  return runtimeConfig;
}

export const getApiBaseUrl = () => {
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

export const getWsBaseUrl = () => {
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

function buildHttpError(response, errorBody, fallbackMessage) {
  const err = new Error(errorBody?.detail || `${fallbackMessage} (${response.status})`);
  err.status = response.status;
  err.detail = errorBody?.detail;
  return err;
}

// Legacy compatible fetch for SOS packets
export async function fetchSosPackets(token, severityMin = null) {
  const baseUrl = getApiBaseUrl();
  const url = new URL(`${baseUrl}/api/sos`);
  if (severityMin !== null && severityMin !== undefined) {
    url.searchParams.set('severity_min', severityMin);
  }

  const response = await fetch(url.toString(), {
    credentials: 'include',
    headers: buildAuthHeaders(token, 'GET'),
  });

  if (!response.ok) {
    const errorBody = await response.json().catch(() => ({}));
    throw buildHttpError(response, errorBody, 'Failed to fetch SOS packets');
  }

  return response.json();
}

// Legacy compatible fetch for mesh nodes
export async function fetchNodes(token) {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(`${baseUrl}/api/nodes`, {
    credentials: 'include',
    headers: buildAuthHeaders(token, 'GET'),
  });

  if (!response.ok) {
    const errorBody = await response.json().catch(() => ({}));
    throw buildHttpError(response, errorBody, 'Failed to fetch nodes');
  }

  return response.json();
}

// Request single-use ticket for WebSocket authorization
export async function requestWsTicket(token) {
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
    const errorBody = await response.json().catch(() => ({}));
    throw buildHttpError(response, errorBody, 'Failed to obtain WebSocket ticket');
  }

  const data = await response.json();
  return data.ticket;
}

export async function loginOperator(password, username = 'operator') {
  const baseUrl = getApiBaseUrl();
  // Prefer canonical v1 auth when non-default username is supplied, fall back to legacy operator token endpoint
  if (username && username.trim() && username.trim() !== 'operator') {
    const v1Resp = await fetch(`${baseUrl}/api/v1/auth/login`, {
      method: 'POST',
      credentials: 'include',
      headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
      body: JSON.stringify({ username: username.trim(), password }),
    });
    if (v1Resp.ok) {
      const data = await v1Resp.json();
      if (data?.csrf_token) setCsrfToken(data.csrf_token);
      return { role: data.role, username: data.username, csrf_token: data.csrf_token };
    }
    if (v1Resp.status !== 404 && v1Resp.status !== 405) {
      const errorBody = await v1Resp.json().catch(() => ({}));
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
      password: password,
    }),
  });

  if (!response.ok) {
    const errorBody = await response.json().catch(() => ({}));
    throw buildHttpError(response, errorBody, 'Invalid operator credentials');
  }

  const data = await response.json();
  if (data?.csrf_token) setCsrfToken(data.csrf_token);
  return data;
}

export async function logoutOperator(token = COOKIE_SESSION_MARKER) {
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

// --- V1 Enhanced API Services ---

export async function fetchV1Incidents(token, params = {}) {
  const baseUrl = getApiBaseUrl();
  const url = new URL(`${baseUrl}/api/v1/incidents`);
  if (params.status) url.searchParams.set('status', params.status);
  if (params.priority) url.searchParams.set('priority', params.priority);
  const minSeverity = params.min_severity ?? params.severity_min;
  if (minSeverity != null && minSeverity !== '') {
    url.searchParams.set('min_severity', minSeverity);
  }

  const response = await fetch(url.toString(), {
    credentials: 'include',
    headers: buildAuthHeaders(token, 'GET'),
  });

  if (!response.ok) {
    const errorBody = await response.json().catch(() => ({}));
    throw buildHttpError(response, errorBody, 'Failed to fetch v1 incidents');
  }

  return response.json();
}

export async function fetchV1Responders(token, params = {}) {
  const baseUrl = getApiBaseUrl();
  const url = new URL(`${baseUrl}/api/v1/responders`);
  if (params.availability) url.searchParams.set('availability', params.availability);
  if (params.responder_type) url.searchParams.set('responder_type', params.responder_type);

  const response = await fetch(url.toString(), {
    credentials: 'include',
    headers: buildAuthHeaders(token, 'GET'),
  });

  if (!response.ok) {
    const errorBody = await response.json().catch(() => ({}));
    throw buildHttpError(response, errorBody, 'Failed to fetch responders');
  }

  return response.json();
}

export async function fetchV1Teams(token) {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(`${baseUrl}/api/v1/teams`, {
    credentials: 'include',
    headers: buildAuthHeaders(token, 'GET'),
  });

  if (!response.ok) {
    const errorBody = await response.json().catch(() => ({}));
    throw buildHttpError(response, errorBody, 'Failed to fetch teams');
  }

  return response.json();
}

export async function createV1Assignment(token, assignmentData) {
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
    const errorBody = await response.json().catch(() => ({}));
    throw buildHttpError(response, errorBody, 'Assignment failed');
  }

  return response.json();
}

export async function fetchV1Replay(token, sinceSeq = 0, limit = 50) {
  const baseUrl = getApiBaseUrl();
  const url = new URL(`${baseUrl}/api/v1/events/replay`);
  url.searchParams.set('since_seq', sinceSeq);
  url.searchParams.set('limit', limit);

  const response = await fetch(url.toString(), {
    credentials: 'include',
    headers: buildAuthHeaders(token, 'GET'),
  });

  if (!response.ok) {
    const errorBody = await response.json().catch(() => ({}));
    throw new Error(errorBody.detail || `Failed to replay events (${response.status})`);
  }

  return response.json();
}

async function authJsonFetch(token, path, options = {}) {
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
    const errorBody = await response.json().catch(() => ({}));
    throw buildHttpError(response, errorBody, `Request failed: ${path}`);
  }
  return response.json();
}

export const fetchCurrentActor = (token) => authJsonFetch(token, '/api/v1/auth/me');
export const fetchAdminHealth = (token) => authJsonFetch(token, '/api/v1/admin/health');
export const fetchIncidentStatusChain = (token, incidentId) =>
  authJsonFetch(token, `/api/v1/admin/incidents/${encodeURIComponent(incidentId)}/status-chain`);

export const reassignV1Assignment = (token, incidentId, data) =>
  authJsonFetch(token, `/api/v1/incidents/${encodeURIComponent(incidentId)}/reassign`, {
    method: 'POST',
    body: JSON.stringify(data),
  });

export const escalateIncident = (token, incidentId, reason) =>
  authJsonFetch(token, `/api/v1/incidents/${encodeURIComponent(incidentId)}/escalate`, {
    method: 'POST',
    body: JSON.stringify({ reason: reason || null }),
  });

export const closeIncidentWithNotes = (token, incidentId, notes, targetStatus = 'RESOLVED') =>
  authJsonFetch(token, `/api/v1/incidents/${encodeURIComponent(incidentId)}/close`, {
    method: 'POST',
    body: JSON.stringify({ notes, target_status: targetStatus }),
  });

export const checkUnacknowledgedEscalations = (token, timeoutSec = 300) =>
  authJsonFetch(token, '/api/v1/admin/escalations/check', {
    method: 'POST',
    body: JSON.stringify({ timeout_sec: timeoutSec }),
  });

export const fetchV1Devices = (token) => authJsonFetch(token, '/api/v1/devices');
export const updateDeviceStatus = (token, deviceId, status) =>
  authJsonFetch(token, `/api/v1/devices/${encodeURIComponent(deviceId)}/status`, {
    method: 'PATCH',
    body: JSON.stringify({ status }),
  });
export const revokeV1Device = (token, deviceId) =>
  authJsonFetch(token, `/api/v1/devices/${encodeURIComponent(deviceId)}`, { method: 'DELETE' });

export const fetchAdminUsers = (token) => authJsonFetch(token, '/api/v1/admin/users');
export const createAdminUser = (token, userData) =>
  authJsonFetch(token, '/api/v1/admin/users', { method: 'POST', body: JSON.stringify(userData) });
export const updateAdminUser = (token, userId, patch) =>
  authJsonFetch(token, `/api/v1/admin/users/${encodeURIComponent(userId)}`, {
    method: 'PATCH',
    body: JSON.stringify(patch),
  });

export const fetchAuditLogs = (token, filters = {}) => {
  const qs = new URLSearchParams();
  if (filters.event_type) qs.set('event_type', filters.event_type);
  if (filters.actor_id) qs.set('actor_id', filters.actor_id);
  if (filters.target_type) qs.set('target_type', filters.target_type);
  if (filters.limit) qs.set('limit', String(filters.limit));
  const query = qs.toString();
  return authJsonFetch(token, `/api/v1/admin/audit-logs${query ? `?${query}` : ''}`);
};

export const fetchAdminPushDeliveries = (token) => authJsonFetch(token, '/api/v1/admin/push/deliveries');
export const fetchAdminPushDlq = (token) => authJsonFetch(token, '/api/v1/admin/push/dlq');
export const replayAdminPushDlq = (token, dlqId) =>
  authJsonFetch(token, `/api/v1/admin/push/dlq/${encodeURIComponent(dlqId)}/replay`, { method: 'POST' });

export async function exportAuditLogsCsv(token, filters = {}) {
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

export const fetchShiftHandovers = (token, limit = 50) =>
  authJsonFetch(token, `/api/v1/admin/shift-handover?limit=${encodeURIComponent(limit)}`);

export const createShiftHandover = (token, payload) =>
  authJsonFetch(token, '/api/v1/admin/shift-handover', {
    method: 'POST',
    body: JSON.stringify(payload),
  });

export const acknowledgeIncident = (token, incidentId, note = null) =>
  authJsonFetch(token, `/api/v1/incidents/${encodeURIComponent(incidentId)}/ack`, {
    method: 'POST',
    body: JSON.stringify({ note: note || null }),
  });
