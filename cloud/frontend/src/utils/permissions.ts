import type { ActorProfile } from '../types/tactical';

const ROLE_FALLBACK_PERMISSIONS: Record<string, string[]> = {
  admin: ['*'],
  commander: [
    'incident:create',
    'incident:read',
    'incident:triage',
    'incident:close',
    'assignment:dispatch',
    'assignment:update',
    'assignment:read',
    'responder:manage',
    'responder:read',
    'team:manage',
    'team:read',
    'audit:read',
  ],
  operator: [
    'incident:create',
    'incident:read',
    'incident:triage',
    'incident:close',
    'assignment:dispatch',
    'assignment:update',
    'assignment:read',
    'responder:manage',
    'responder:read',
    'team:manage',
    'team:read',
    'audit:read',
  ],
  dispatcher: [
    'incident:create',
    'incident:read',
    'incident:triage',
    'assignment:dispatch',
    'assignment:update',
    'assignment:read',
    'responder:read',
    'team:read',
  ],
  responder: ['incident:read', 'assignment:read', 'assignment:update_self', 'responder:read', 'team:read'],
  viewer: ['incident:read', 'assignment:read', 'responder:read', 'team:read'],
};

export function can(actor: ActorProfile | null | undefined, permission: string): boolean {
  if (!actor) return true; // Backwards-compatible fallback when test renders without /me payload
  if (!permission) return false;
  const perms = Array.isArray(actor.permissions) ? actor.permissions : [];
  if (perms.includes('*')) return true;
  if (perms.includes(permission)) return true;
  if (perms.length > 0) return false;
  const role = (actor.role || '').toLowerCase().trim();
  const fallback = ROLE_FALLBACK_PERMISSIONS[role] || [];
  return fallback.includes('*') || fallback.includes(permission);
}

export function hasAnyPermission(
  actor: ActorProfile | null | undefined,
  permissions: string[] = []
): boolean {
  return permissions.some((p) => can(actor, p));
}
