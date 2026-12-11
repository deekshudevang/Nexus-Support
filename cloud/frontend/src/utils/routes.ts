import type { ParsedRoute, WorkspaceId } from '../types/tactical';

export function parseRoutePath(pathname = '/'): ParsedRoute {
  const clean = String(pathname || '/').replace(/\/+$/, '') || '/';
  if (clean.startsWith('/incidents/')) {
    const rawId = clean.slice('/incidents/'.length).split('/')[0];
    return { workspace: 'OPS', incidentId: rawId ? decodeURIComponent(rawId) : null };
  }
  if (clean === '/handover') return { workspace: 'HANDOVER', incidentId: null };
  if (clean === '/health') return { workspace: 'HEALTH', incidentId: null };
  if (clean === '/admin' || clean.startsWith('/admin/')) return { workspace: 'ADMIN', incidentId: null };
  if (clean === '/audit') return { workspace: 'AUDIT', incidentId: null };
  return { workspace: 'OPS', incidentId: null };
}

export function buildRoutePath(
  workspace: WorkspaceId | string = 'OPS',
  incidentId: string | null = null
): string {
  const ws = String(workspace || 'OPS').toUpperCase();
  if (ws === 'HANDOVER') return '/handover';
  if (ws === 'HEALTH') return '/health';
  if (ws === 'ADMIN') return '/admin';
  if (ws === 'AUDIT') return '/audit';
  if (incidentId) return `/incidents/${encodeURIComponent(incidentId)}`;
  return '/';
}
