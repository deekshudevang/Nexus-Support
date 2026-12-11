export type WorkspaceId = 'OPS' | 'HANDOVER' | 'HEALTH' | 'ADMIN' | 'AUDIT';

export type WsConnectionStatus =
  'OFFLINE' | 'CONNECTING' | 'LIVE' | 'DISCONNECTED' | 'RECONNECTING' | 'AUTH_ERROR' | string;

export interface ParsedRoute {
  workspace: WorkspaceId;
  incidentId: string | null;
}

export interface ActorProfile {
  id?: string | number;
  username?: string;
  role?: string;
  organization_id?: string;
  permissions?: string[];
  token_version?: number;
}

export interface SosIncident {
  uuid: string;
  id?: string;
  senderId?: string;
  senderName?: string;
  emergencyType?: string;
  emergency_type?: string;
  severity?: number;
  priority?: number;
  latitude?: number | null;
  longitude?: number | null;
  lat?: number | null;
  lon?: number | null;
  gpsFixAvailable?: boolean | number | null;
  message?: string;
  notes?: string;
  status?: string;
  timestamp?: number;
  hopCount?: number;
  originChannel?: string;
  gatewayDeviceId?: string | null;
  relayDeviceId?: string | null;
  meshAckAt?: number | null;
  organization_id?: string;
  assignment_id?: string | null;
  responder_id?: string | null;
  acknowledged_by?: string | null;
  acknowledged_at?: number | null;
}

export interface NodeTelemetry {
  deviceId: string;
  displayName?: string;
  role?: string;
  batteryLevel?: number;
  needsHelp?: boolean;
  latitude?: number | null;
  longitude?: number | null;
  timestamp?: number;
  organization_id?: string;
}

export interface ResponderUnit {
  id: string;
  callsign: string;
  responder_type?: string;
  skills?: string[];
  availability?: string;
  team_id?: string | null;
  device_id?: string | null;
  last_latitude?: number | null;
  last_longitude?: number | null;
  organization_id?: string;
}

export interface TeamSummary {
  id: string;
  name: string;
  lead_responder_id?: string | null;
  organization_id?: string;
}

export interface AcknowledgementRecord {
  acknowledged_by: string;
  acknowledged_at: number;
}

export interface StatusChainStep {
  event_type?: string;
  from_status?: string | null;
  to_status?: string | null;
  actor_id?: string | null;
  reason?: string | null;
  created_at?: number;
  timestamp?: number;
}

export interface StatusChainResponse {
  incident_id?: string;
  chain?: StatusChainStep[];
  events?: StatusChainStep[];
}

export interface DeviceHealthSummary {
  id: string;
  device_id: string;
  role?: string;
  status?: string;
  last_seen_at?: number | null;
}

export interface AdminHealth {
  status?: string;
  database_status?: string;
  redis_status?: string;
  outbox_lag?: number;
  dlq_pending?: number;
  devices?: DeviceHealthSummary[];
  timestamp?: number;
}

export interface StreamEvent {
  type?: string;
  stream_seq?: number;
  event_id?: string;
  event_type?: string;
  aggregate_type?: string;
  aggregate_id?: string;
  incident_id?: string;
  occurred_at?: number;
  timestamp?: number;
  payload?: unknown;
  packet?: SosIncident;
}

export interface FormattedPayload {
  type: string;
  label: string;
  title: string;
  summary: string;
  isEmergency: boolean;
  isUnsupported: boolean;
  rawJson: string | null;
}

export interface OfflineTacticalSnapshot {
  incidents: SosIncident[];
  nodes: NodeTelemetry[];
  responders: ResponderUnit[];
  teams: TeamSummary[];
  adminHealth: AdminHealth | null;
  lastSyncedAtMs: number;
}
