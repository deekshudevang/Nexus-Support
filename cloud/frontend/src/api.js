// API client configuration for MeshLink Dashboard
// HARD RULE: Zero secrets in VITE_* environment variables or client bundle.

export const getApiBaseUrl = () => {
  if (import.meta.env.VITE_API_URL) {
    return import.meta.env.VITE_API_URL.replace(/\/+$/, '');
  }
  return 'http://localhost:8000';
};

export const getWsBaseUrl = () => {
  if (import.meta.env.VITE_WS_URL) {
    return import.meta.env.VITE_WS_URL.replace(/\/+$/, '');
  }
  const apiBase = getApiBaseUrl();
  if (apiBase.startsWith('https://')) {
    return apiBase.replace('https://', 'wss://');
  }
  return apiBase.replace('http://', 'ws://');
};

async function parseError(response, fallbackMsg) {
  const errorBody = await response.json().catch(() => ({}));
  const detail = errorBody.detail;
  const msg =
    typeof detail === 'string'
      ? detail
      : detail?.message || fallbackMsg;
  const err = new Error(msg);
  err.status = response.status;
  err.detail = detail;
  if (response.status === 429) {
    const hdr = response.headers?.get?.('Retry-After');
    err.retryAfterSeconds = Number(detail?.retry_after_seconds || hdr || 30);
  }
  return err;
}

export async function fetchSosPackets(token, severityMin = null) {
  const baseUrl = getApiBaseUrl();
  const url = new URL(`${baseUrl}/api/sos`);
  if (severityMin !== null && severityMin !== undefined) {
    url.searchParams.set('severity_min', severityMin);
  }

  const response = await fetch(url.toString(), {
    headers: {
      Authorization: `Bearer ${token}`,
      Accept: 'application/json',
    },
  });

  if (!response.ok) {
    throw await parseError(response, `Failed to fetch SOS packets (${response.status})`);
  }

  return response.json();
}

export async function fetchNodes(token) {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(`${baseUrl}/api/nodes`, {
    headers: {
      Authorization: `Bearer ${token}`,
      Accept: 'application/json',
    },
  });

  if (!response.ok) {
    throw await parseError(response, `Failed to fetch nodes (${response.status})`);
  }

  return response.json();
}

export async function requestWsTicket(token) {
  const baseUrl = getApiBaseUrl();
  let response = await fetch(`${baseUrl}/api/v1/auth/ws-ticket`, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${token}`,
      Accept: 'application/json',
    },
  }).catch(() => null);

  if (!response || !response.ok) {
    response = await fetch(`${baseUrl}/api/auth/ws-ticket`, {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${token}`,
        Accept: 'application/json',
      },
    });
  }

  if (!response.ok) {
    throw await parseError(response, `Failed to obtain WebSocket ticket (${response.status})`);
  }

  const data = await response.json();
  return data.ticket;
}

export async function loginOperator(password) {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(`${baseUrl}/api/auth/token`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'application/json',
    },
    body: JSON.stringify({
      username: 'operator',
      password,
    }),
  });

  if (!response.ok) {
    throw await parseError(response, 'Invalid operator credentials');
  }

  return response.json();
}

// --- V1 Enhanced API Services (aligned with backend /api/v1 routes) ---

export async function fetchV1Incidents(token, params = {}) {
  const baseUrl = getApiBaseUrl();
  const url = new URL(`${baseUrl}/api/v1/incidents`);
  if (params.status) url.searchParams.set('status', params.status);
  if (params.priority) url.searchParams.set('priority', params.priority);
  if (params.severity_min) url.searchParams.set('min_severity', params.severity_min);

  const response = await fetch(url.toString(), {
    headers: {
      Authorization: `Bearer ${token}`,
      Accept: 'application/json',
    },
  });

  if (!response.ok) {
    throw await parseError(response, `Failed to fetch incidents (${response.status})`);
  }

  return response.json();
}

export async function bulkAcknowledgeV1Incidents(token, incidentIds, notes = '') {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(`${baseUrl}/api/v1/incidents/bulk-acknowledge`, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${token}`,
      'Content-Type': 'application/json',
      Accept: 'application/json',
    },
    body: JSON.stringify({ incident_ids: incidentIds, notes }),
  });

  if (!response.ok) {
    throw await parseError(response, `Bulk acknowledge failed (${response.status})`);
  }

  return response.json();
}

export async function transitionV1Incident(token, incidentId, newStatus, notes = '') {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(
    `${baseUrl}/api/v1/incidents/${encodeURIComponent(incidentId)}/transition`,
    {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${token}`,
        'Content-Type': 'application/json',
        Accept: 'application/json',
      },
      body: JSON.stringify({ new_status: newStatus, notes }),
    }
  );

  if (!response.ok) {
    throw await parseError(response, `Incident transition failed (${response.status})`);
  }

  return response.json();
}

export async function fetchV1Responders(token, params = {}) {
  const baseUrl = getApiBaseUrl();
  const url = new URL(`${baseUrl}/api/v1/responders`);
  if (params.status) url.searchParams.set('availability', params.status);
  if (params.responder_type) url.searchParams.set('responder_type', params.responder_type);

  const response = await fetch(url.toString(), {
    headers: {
      Authorization: `Bearer ${token}`,
      Accept: 'application/json',
    },
  });

  if (!response.ok) {
    throw await parseError(response, `Failed to fetch responders (${response.status})`);
  }

  return response.json();
}

export async function fetchV1Teams(token) {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(`${baseUrl}/api/v1/teams`, {
    headers: {
      Authorization: `Bearer ${token}`,
      Accept: 'application/json',
    },
  });

  if (!response.ok) {
    throw await parseError(response, `Failed to fetch teams (${response.status})`);
  }

  return response.json();
}

export async function createV1Assignment(token, assignmentData) {
  const baseUrl = getApiBaseUrl();
  const incidentId = assignmentData.incident_id;
  const response = await fetch(`${baseUrl}/api/v1/incidents/${encodeURIComponent(incidentId)}/assignments`, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${token}`,
      'Content-Type': 'application/json',
      Accept: 'application/json',
    },
    body: JSON.stringify({
      responder_id: assignmentData.responder_id,
      team_id: assignmentData.team_id || null,
    }),
  });

  if (!response.ok) {
    throw await parseError(response, `Assignment failed (${response.status})`);
  }

  return response.json();
}

export async function fetchV1Replay(token, sinceSeq = 0, limit = 50) {
  const baseUrl = getApiBaseUrl();
  const url = new URL(`${baseUrl}/api/v1/events/replay`);
  url.searchParams.set('since_seq', sinceSeq);
  url.searchParams.set('limit', limit);

  const response = await fetch(url.toString(), {
    headers: {
      Authorization: `Bearer ${token}`,
      Accept: 'application/json',
    },
  });

  if (!response.ok) {
    throw await parseError(response, `Failed to replay events (${response.status})`);
  }

  return response.json();
}

export async function fetchV1Roles(token, includeArchived = false) {
  const baseUrl = getApiBaseUrl();
  const url = new URL(`${baseUrl}/api/v1/roles`);
  if (includeArchived) url.searchParams.set('include_archived', 'true');
  const response = await fetch(url.toString(), {
    headers: { Authorization: `Bearer ${token}`, Accept: 'application/json' },
  });
  if (!response.ok) throw await parseError(response, `Failed to fetch roles (${response.status})`);
  return response.json();
}

export async function createV1Role(token, roleData) {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(`${baseUrl}/api/v1/roles`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json', Accept: 'application/json' },
    body: JSON.stringify(roleData),
  });
  if (!response.ok) throw await parseError(response, `Failed to create role (${response.status})`);
  return response.json();
}

export async function updateV1Role(token, roleId, roleData) {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(`${baseUrl}/api/v1/roles/${encodeURIComponent(roleId)}`, {
    method: 'PATCH',
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json', Accept: 'application/json' },
    body: JSON.stringify(roleData),
  });
  if (!response.ok) throw await parseError(response, `Failed to update role (${response.status})`);
  return response.json();
}

export async function archiveV1Role(token, roleId) {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(`${baseUrl}/api/v1/roles/${encodeURIComponent(roleId)}/archive`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}`, Accept: 'application/json' },
  });
  if (!response.ok) throw await parseError(response, `Failed to archive role (${response.status})`);
  return response.json();
}

export async function fetchV1Sectors(token) {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(`${baseUrl}/api/v1/sectors`, {
    headers: { Authorization: `Bearer ${token}`, Accept: 'application/json' },
  });
  if (!response.ok) throw await parseError(response, `Failed to fetch sectors (${response.status})`);
  return response.json();
}

export async function createV1Sector(token, sectorData) {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(`${baseUrl}/api/v1/sectors`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json', Accept: 'application/json' },
    body: JSON.stringify(sectorData),
  });
  if (!response.ok) throw await parseError(response, `Failed to create sector (${response.status})`);
  return response.json();
}

export async function deleteV1Sector(token, sectorId) {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(`${baseUrl}/api/v1/sectors/${encodeURIComponent(sectorId)}`, {
    method: 'DELETE',
    headers: { Authorization: `Bearer ${token}`, Accept: 'application/json' },
  });
  if (!response.ok) throw await parseError(response, `Failed to delete sector (${response.status})`);
  return response.json();
}

export async function fetchV1CapAlerts(token) {
  const baseUrl = getApiBaseUrl();
  const response = await fetch(`${baseUrl}/api/v1/alerts/feed`, {
    headers: { Authorization: `Bearer ${token}`, Accept: 'application/json' },
  });
  if (!response.ok) throw await parseError(response, `Failed to fetch alert feed (${response.status})`);
  return response.json();
}
