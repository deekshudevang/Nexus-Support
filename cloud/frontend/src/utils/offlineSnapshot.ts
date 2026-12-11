import type { OfflineTacticalSnapshot } from '../types/tactical';

const SNAPSHOT_STORAGE_KEY = 'meshlink_last_snapshot_v1';
const MAX_SNAPSHOT_INCIDENTS = 200;

export function saveOfflineSnapshot(snapshot: OfflineTacticalSnapshot): void {
  if (typeof localStorage === 'undefined') return;
  try {
    const trimmed: OfflineTacticalSnapshot = {
      incidents: Array.isArray(snapshot.incidents) ? snapshot.incidents.slice(0, MAX_SNAPSHOT_INCIDENTS) : [],
      nodes: Array.isArray(snapshot.nodes) ? snapshot.nodes.slice(0, MAX_SNAPSHOT_INCIDENTS) : [],
      responders: Array.isArray(snapshot.responders) ? snapshot.responders : [],
      teams: Array.isArray(snapshot.teams) ? snapshot.teams : [],
      adminHealth: snapshot.adminHealth ?? null,
      lastSyncedAtMs: Number.isFinite(snapshot.lastSyncedAtMs) ? snapshot.lastSyncedAtMs : Date.now(),
    };
    localStorage.setItem(SNAPSHOT_STORAGE_KEY, JSON.stringify(trimmed));
  } catch {
    // Ignore storage quota or private browsing errors
  }
}

export function loadOfflineSnapshot(): OfflineTacticalSnapshot | null {
  if (typeof localStorage === 'undefined') return null;
  try {
    const raw = localStorage.getItem(SNAPSHOT_STORAGE_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as Partial<OfflineTacticalSnapshot> | null;
    if (!parsed || typeof parsed !== 'object') return null;
    if (!Number.isFinite(parsed.lastSyncedAtMs)) return null;
    return {
      incidents: Array.isArray(parsed.incidents) ? parsed.incidents : [],
      nodes: Array.isArray(parsed.nodes) ? parsed.nodes : [],
      responders: Array.isArray(parsed.responders) ? parsed.responders : [],
      teams: Array.isArray(parsed.teams) ? parsed.teams : [],
      adminHealth: parsed.adminHealth ?? null,
      lastSyncedAtMs: Number(parsed.lastSyncedAtMs),
    };
  } catch {
    return null;
  }
}

export function clearOfflineSnapshot(): void {
  if (typeof localStorage === 'undefined') return;
  try {
    localStorage.removeItem(SNAPSHOT_STORAGE_KEY);
  } catch {
    // Ignore
  }
}

export function formatStaleAge(lastSyncedAtMs: number | null, nowMs: number = Date.now()): string {
  if (!lastSyncedAtMs || !Number.isFinite(lastSyncedAtMs)) return '--';
  const diffSec = Math.max(0, Math.floor((nowMs - lastSyncedAtMs) / 1000));
  if (diffSec < 60) return `${diffSec}s`;
  const diffMin = Math.floor(diffSec / 60);
  if (diffMin < 60) return `${diffMin}m`;
  const diffHr = Math.floor(diffMin / 60);
  if (diffHr < 24) return `${diffHr}h`;
  return `${Math.floor(diffHr / 24)}d`;
}
