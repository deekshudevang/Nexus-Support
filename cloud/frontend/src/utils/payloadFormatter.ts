import type { FormattedPayload, StreamEvent } from '../types/tactical';

const MAX_PAYLOAD_CHARS = 32768;

type JsonRecord = Record<string, unknown>;

function isPlainRecord(val: unknown): val is JsonRecord {
  return typeof val === 'object' && val !== null && !Array.isArray(val);
}

/**
 * Safely parse JSON strings or pass through plain objects up to bounded size.
 */
export function safeParseJson(raw: unknown): unknown {
  if (raw == null) return null;
  if (typeof raw === 'object') return raw;
  if (typeof raw !== 'string') return null;
  const trimmed = raw.trim();
  if (!trimmed || trimmed.length > MAX_PAYLOAD_CHARS) return null;
  if (!trimmed.startsWith('{') && !trimmed.startsWith('[')) return null;
  try {
    return JSON.parse(trimmed) as unknown;
  } catch {
    return null;
  }
}

function stripRawJsonText(value: unknown, fallback = ''): string {
  if (typeof value !== 'string') return fallback;
  const trimmed = value.trim();
  if (!trimmed) return fallback;
  if (trimmed.startsWith('{') || trimmed.startsWith('[')) return fallback;
  return trimmed;
}

function formatCoords(lat: unknown, lon: unknown): string | null {
  if (
    typeof lat === 'number' &&
    typeof lon === 'number' &&
    Number.isFinite(lat) &&
    Number.isFinite(lon) &&
    lat >= -90 &&
    lat <= 90 &&
    lon >= -180 &&
    lon <= 180 &&
    (lat !== 0 || lon !== 0)
  ) {
    return `${lat.toFixed(4)}, ${lon.toFixed(4)}`;
  }
  return null;
}

/**
 * Shared typed payload formatter for IncidentQueue, EventTimeline, and DispatchPanel.
 * Never returns raw JSON `{...}` in user-facing labels or summaries.
 */
export function formatPayload(rawInput: unknown, eventTypeHint: string | null = null): FormattedPayload {
  if (rawInput == null || rawInput === '') {
    return {
      type: eventTypeHint || 'SYSTEM',
      label: 'INFO',
      title: 'Event recorded',
      summary: 'No additional details recorded.',
      isEmergency: false,
      isUnsupported: false,
      rawJson: null,
    };
  }

  if (typeof rawInput === 'string') {
    const trimmed = rawInput.trim();
    if (trimmed.length > MAX_PAYLOAD_CHARS) {
      return {
        type: 'UNKNOWN',
        label: 'OVERSIZED',
        title: 'Payload too large to display',
        summary: 'Message exceeds safe display limit.',
        isEmergency: false,
        isUnsupported: true,
        rawJson: `${trimmed.slice(0, 256)}...`,
      };
    }
    if (!trimmed.startsWith('{') && !trimmed.startsWith('[')) {
      return {
        type: eventTypeHint || 'CHAT',
        label: 'MESSAGE',
        title: 'Message',
        summary: trimmed,
        isEmergency: false,
        isUnsupported: false,
        rawJson: null,
      };
    }
    const parsed = safeParseJson(trimmed);
    if (!parsed) {
      return {
        type: 'UNKNOWN',
        label: 'UNSUPPORTED',
        title: 'Unsupported message format',
        summary: 'Unsupported or malformed message payload',
        isEmergency: false,
        isUnsupported: true,
        rawJson: trimmed,
      };
    }
    return formatPayload(parsed, eventTypeHint);
  }

  if (Array.isArray(rawInput)) {
    const first = isPlainRecord(rawInput[0]) ? rawInput[0] : null;
    const coords = first ? formatCoords(first.latitude ?? first.lat, first.longitude ?? first.lon) : null;
    if (coords) {
      return {
        type: 'LOCATION_SYNC',
        label: 'LOCATION',
        title: 'Location Batch Sync',
        summary: `${rawInput.length} GPS point${rawInput.length === 1 ? '' : 's'} synced (${coords})`,
        isEmergency: false,
        isUnsupported: false,
        rawJson: JSON.stringify(rawInput, null, 2),
      };
    }
    return {
      type: 'UNKNOWN',
      label: 'UNSUPPORTED',
      title: 'Unsupported batch payload',
      summary: `Batch event (${rawInput.length} records)`,
      isEmergency: false,
      isUnsupported: true,
      rawJson: JSON.stringify(rawInput, null, 2),
    };
  }

  if (!isPlainRecord(rawInput)) {
    return {
      type: 'UNKNOWN',
      label: 'UNSUPPORTED',
      title: 'Unsupported payload',
      summary: String(rawInput),
      isEmergency: false,
      isUnsupported: true,
      rawJson: null,
    };
  }

  if (typeof rawInput.content === 'string' && rawInput.content.trim().startsWith('{')) {
    const inner = safeParseJson(rawInput.content);
    if (isPlainRecord(inner)) {
      const hint = typeof rawInput.type === 'string' ? rawInput.type : eventTypeHint;
      return formatPayload(inner, hint);
    }
  }

  const rawJson = JSON.stringify(rawInput, null, 2);
  const type = String(rawInput.type ?? eventTypeHint ?? '')
    .toUpperCase()
    .trim();

  if (
    type === 'SOS' ||
    type === 'SOS.RECEIVED' ||
    type === 'INCIDENT.CREATED' ||
    Boolean(rawInput.emergencyType) ||
    Boolean(rawInput.emergency_type)
  ) {
    const eType = String(rawInput.emergencyType ?? rawInput.emergency_type ?? 'SOS').toUpperCase();
    const sev = rawInput.severity != null ? `Sev ${String(rawInput.severity)}` : null;
    const msg = stripRawJsonText(rawInput.message ?? rawInput.notes, '');
    const coords = formatCoords(rawInput.latitude ?? rawInput.lat, rawInput.longitude ?? rawInput.lon);
    const channel =
      rawInput.originChannel === 'MESH_RELAY'
        ? 'Mesh Relay'
        : rawInput.originChannel === 'DIRECT_CLOUD'
          ? 'Direct Cloud'
          : null;
    const parts = [
      `${eType}${sev ? ` (${sev})` : ''}`,
      msg || 'Distress signal triggered',
      coords ? `GPS ${coords}` : null,
      channel,
    ].filter((part): part is string => Boolean(part));
    return {
      type: 'SOS',
      label: eType,
      title: `SOS • ${eType}`,
      summary: parts.join(' | '),
      isEmergency: true,
      isUnsupported: false,
      rawJson,
    };
  }

  if (
    type === 'INCIDENT.STATUS_CHANGED' ||
    type === 'STATUS_UPDATE' ||
    (Boolean(rawInput.from_status) && Boolean(rawInput.to_status)) ||
    (Boolean(rawInput.deviceId) && Boolean(rawInput.role))
  ) {
    const parts: string[] = [];
    if (rawInput.from_status && rawInput.to_status) {
      parts.push(`Status ${String(rawInput.from_status)} -> ${String(rawInput.to_status)}`);
    } else if (rawInput.role) {
      parts.push(`${String(rawInput.role).toUpperCase()} (${String(rawInput.status ?? 'ONLINE')})`);
    } else if (rawInput.status) {
      parts.push(`Status: ${String(rawInput.status)}`);
    }
    if (rawInput.notes) parts.push(stripRawJsonText(rawInput.notes));
    if (rawInput.reason) parts.push(stripRawJsonText(rawInput.reason));
    return {
      type: 'STATUS_UPDATE',
      label: 'STATUS',
      title: 'Status Change',
      summary: parts.filter(Boolean).join(' | ') || 'Incident status updated',
      isEmergency: false,
      isUnsupported: false,
      rawJson,
    };
  }

  if (type === 'INCIDENT.ESCALATED' || Boolean(rawInput.escalated_by)) {
    return {
      type: 'ESCALATION',
      label: 'ESCALATED',
      title: 'Incident Escalated',
      summary: stripRawJsonText(rawInput.reason ?? rawInput.notes, 'Priority escalation triggered'),
      isEmergency: true,
      isUnsupported: false,
      rawJson,
    };
  }

  if (
    type === 'ASSIGNMENT' ||
    type === 'ASSIGNMENT.DISPATCHED' ||
    type === 'ASSIGNMENT.STATUS_CHANGED' ||
    Boolean(rawInput.callsign) ||
    Boolean(rawInput.assignment_id) ||
    Boolean(rawInput.responder_id)
  ) {
    const unit = rawInput.callsign ? `Unit ${String(rawInput.callsign)}` : 'Responder assigned';
    const st = String(rawInput.status ?? 'DISPATCHED');
    const notes = stripRawJsonText(rawInput.notes ?? rawInput.reason, '');
    return {
      type: 'ASSIGNMENT',
      label: 'DISPATCH',
      title: `${unit} (${st})`,
      summary: [unit, st, notes].filter(Boolean).join(' | '),
      isEmergency: false,
      isUnsupported: false,
      rawJson,
    };
  }

  if (type === 'ACK' || Boolean(rawInput.ackMessageId) || Boolean(rawInput.ack_message_id)) {
    const id = String(rawInput.ackMessageId ?? rawInput.ack_message_id ?? rawInput.messageId ?? '');
    const st = String(rawInput.status ?? 'ACKNOWLEDGED');
    return {
      type: 'ACK',
      label: 'ACK',
      title: 'Delivery Receipt',
      summary: id ? `Delivery ${st.toLowerCase()} (${id.slice(0, 8)})` : `Delivery ${st.toLowerCase()}`,
      isEmergency: false,
      isUnsupported: false,
      rawJson,
    };
  }

  if (type === 'HEARTBEAT' || (rawInput.battery != null && Array.isArray(rawInput.neighbors))) {
    const linkCount = Array.isArray(rawInput.neighbors) ? rawInput.neighbors.length : 0;
    return {
      type: 'HEARTBEAT',
      label: 'HEARTBEAT',
      title: 'Mesh Heartbeat',
      summary: `Battery ${String(rawInput.battery ?? '--')}% | ${linkCount} peer link${linkCount === 1 ? '' : 's'}`,
      isEmergency: false,
      isUnsupported: false,
      rawJson,
    };
  }

  if (
    type === 'LOCATION_SYNC' ||
    type === 'LOCATION' ||
    formatCoords(rawInput.latitude ?? rawInput.lat, rawInput.longitude ?? rawInput.lon)
  ) {
    const coords = formatCoords(rawInput.latitude ?? rawInput.lat, rawInput.longitude ?? rawInput.lon);
    return {
      type: 'LOCATION_SYNC',
      label: 'LOCATION',
      title: 'Location Update',
      summary: coords ? `Coordinates ${coords}` : 'Location unavailable',
      isEmergency: false,
      isUnsupported: false,
      rawJson,
    };
  }

  if (type === 'CHAT' || type === 'ROUTED_CHAT' || typeof rawInput.text === 'string') {
    const txt = stripRawJsonText(rawInput.text ?? rawInput.message ?? rawInput.content, 'Empty message');
    return {
      type: 'CHAT',
      label: 'CHAT',
      title: 'Message',
      summary: txt,
      isEmergency: false,
      isUnsupported: false,
      rawJson,
    };
  }

  return {
    type: 'UNKNOWN',
    label: 'UNSUPPORTED',
    title: 'Unsupported payload',
    summary: 'Unsupported message format',
    isEmergency: false,
    isUnsupported: true,
    rawJson,
  };
}

/**
 * Formats an incident card message field safely even if an upstream relay sent embedded JSON.
 */
export function formatIncidentMessage(rawMessage: unknown): string {
  if (!rawMessage) return 'Distress signal triggered without voice message.';
  if (typeof rawMessage === 'string') {
    const trimmed = rawMessage.trim();
    if (!trimmed) return 'Distress signal triggered without voice message.';
    if (!trimmed.startsWith('{') && !trimmed.startsWith('[')) return trimmed;
    const parsed = safeParseJson(trimmed);
    if (isPlainRecord(parsed)) {
      const inner = stripRawJsonText(parsed.message ?? parsed.text ?? parsed.notes, '');
      if (inner) return inner;
      return formatPayload(parsed, 'SOS').summary;
    }
    return 'Unsupported message format';
  }
  return formatPayload(rawMessage, 'SOS').summary;
}

export interface GroupedEventsResult<T extends StreamEvent = StreamEvent> {
  ordered: T[];
  groups: Map<string, T[]>;
}

/**
 * Deterministically orders events by occurred_at/timestamp and stream_seq, and groups by aggregate/incident id.
 */
export function groupAndSortEvents<T extends StreamEvent>(
  events: Array<T | null | undefined> = [],
  { order = 'DESC' }: { order?: 'ASC' | 'DESC' } = {}
): GroupedEventsResult<T> {
  const dir = order === 'ASC' ? 1 : -1;
  const deduped = new Map<string, T>();
  for (const ev of events) {
    if (!ev) continue;
    const key =
      ev.event_id ||
      (ev.stream_seq != null ? `seq-${ev.stream_seq}` : `${ev.occurred_at ?? 0}-${ev.event_type ?? 'ev'}`);
    deduped.set(key, ev);
  }
  const ordered = Array.from(deduped.values()).sort((a, b) => {
    const ta = Number(a.occurred_at || a.timestamp || 0);
    const tb = Number(b.occurred_at || b.timestamp || 0);
    if (ta !== tb) return (ta - tb) * dir;
    const sa = Number(a.stream_seq || 0);
    const sb = Number(b.stream_seq || 0);
    return (sa - sb) * dir;
  });

  const groups = new Map<string, T[]>();
  for (const ev of ordered) {
    const groupKey = ev.aggregate_id || ev.incident_id || 'general';
    const existing = groups.get(groupKey) ?? [];
    existing.push(ev);
    groups.set(groupKey, existing);
  }
  return { ordered, groups };
}
