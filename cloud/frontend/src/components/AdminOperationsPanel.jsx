import React, { useEffect, useState, useCallback, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import '../i18n';
import {
  Activity,
  Database,
  Wifi,
  Smartphone,
  ShieldCheck,
  UserPlus,
  Download,
  RefreshCw,
  AlertTriangle,
  Ban,
  CheckCircle2,
  Clock,
} from 'lucide-react';
import * as api from '../api';
import { can } from '../utils/permissions';

export default function AdminOperationsPanel({
  token,
  mode = 'HEALTH',
  actor = null,
  adminHealth = null,
  onRefreshHealth,
}) {
  const { t } = useTranslation();
  const [devices, setDevices] = useState([]);
  const [users, setUsers] = useState([]);
  const [auditLogs, setAuditLogs] = useState([]);
  const [pushDlq, setPushDlq] = useState([]);
  const [pushSummary, setPushSummary] = useState(null);
  const [loading, setLoading] = useState(false);
  const [errorMsg, setErrorMsg] = useState(null);
  const [successMsg, setSuccessMsg] = useState(null);
  const [escalationTimeoutSec, setEscalationTimeoutSec] = useState(300);

  // Filters for Audit Log
  const [auditEventType, setAuditEventType] = useState('');
  const [auditActorFilter, setAuditActorFilter] = useState('');

  // Create User form
  const [newUsername, setNewUsername] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [newRole, setNewRole] = useState('dispatcher');

  const canManageDevices = can(actor, 'responder:manage');
  const canManageUsers = can(actor, 'user:manage');
  const canReadAudit = can(actor, 'audit:read');

  const onRefreshHealthRef = useRef(onRefreshHealth);
  onRefreshHealthRef.current = onRefreshHealth;

  const loadPanelData = useCallback(async () => {
    if (!token) return;
    setLoading(true);
    setErrorMsg(null);
    try {
      if (mode === 'HEALTH') {
        const tasks = [];
        if (onRefreshHealthRef.current) tasks.push(onRefreshHealthRef.current());
        if (typeof api.fetchAdminPushDeliveries === 'function') {
          tasks.push(
            api.fetchAdminPushDeliveries(token)
              .then((res) => setPushSummary(res?.summary || null))
              .catch(() => {})
          );
        }
        if (canReadAudit && typeof api.fetchAdminPushDlq === 'function') {
          tasks.push(
            api.fetchAdminPushDlq(token)
              .then((rows) => setPushDlq(Array.isArray(rows) ? rows : []))
              .catch(() => {})
          );
        }
        await Promise.all(tasks);
      } else if (mode === 'ADMIN') {
        const tasks = [api.fetchV1Devices(token)];
        if (canManageUsers) tasks.push(api.fetchAdminUsers(token).catch(() => []));
        const [devRows, userRows] = await Promise.all(tasks);
        setDevices(Array.isArray(devRows) ? devRows : []);
        if (Array.isArray(userRows)) setUsers(userRows);
      } else if (mode === 'AUDIT' && canReadAudit) {
        const rows = await api.fetchAuditLogs(token, {
          event_type: auditEventType || undefined,
          actor_id: auditActorFilter || undefined,
          limit: 100,
        });
        setAuditLogs(Array.isArray(rows) ? rows : []);
      }
    } catch (err) {
      setErrorMsg(err.message || 'Failed to load admin telemetry');
    } finally {
      setLoading(false);
    }
  }, [token, mode, canManageUsers, canReadAudit, auditEventType, auditActorFilter]);

  useEffect(() => {
    let active = true;
    const delayMs = mode === 'AUDIT' ? 200 : 0;
    const timer = setTimeout(() => {
      if (active) loadPanelData();
    }, delayMs);
    return () => {
      active = false;
      clearTimeout(timer);
    };
  }, [loadPanelData, mode]);

  const handleToggleDevice = async (device) => {
    setErrorMsg(null);
    setSuccessMsg(null);
    try {
      if (device.status?.toUpperCase() === 'REVOKED') {
        await api.updateDeviceStatus(token, device.device_id, 'ACTIVE');
        setSuccessMsg(`Device ${device.device_id} reactivated.`);
      } else {
        await api.revokeV1Device(token, device.device_id);
        setSuccessMsg(`Device ${device.device_id} revoked.`);
      }
      await loadPanelData();
    } catch (err) {
      setErrorMsg(err.message);
    }
  };

  const handleCreateUser = async (e) => {
    e.preventDefault();
    if (!newUsername.trim() || !newPassword.trim()) return;
    if (newPassword.length < 12) {
      setErrorMsg('Password must be at least 12 characters long.');
      return;
    }
    setErrorMsg(null);
    setSuccessMsg(null);
    try {
      await api.createAdminUser(token, {
        username: newUsername.trim(),
        password: newPassword,
        role: newRole,
      });
      setNewUsername('');
      setNewPassword('');
      setSuccessMsg(`Created user ${newUsername.trim()} (${newRole}).`);
      await loadPanelData();
    } catch (err) {
      setErrorMsg(err.message);
    }
  };

  const handleToggleUserActive = async (user) => {
    setErrorMsg(null);
    setSuccessMsg(null);
    const nextActive = !(user.is_active !== false && user.status?.toLowerCase() === 'active');
    try {
      await api.updateAdminUser(token, user.id, {
        is_active: nextActive,
        status: nextActive ? 'active' : 'disabled',
      });
      setSuccessMsg(`${user.username} ${nextActive ? 'reactivated' : 'deactivated'} and prior sessions revoked.`);
      await loadPanelData();
    } catch (err) {
      setErrorMsg(err.message);
    }
  };

  const handleRoleChange = async (userId, updatedRole) => {
    setErrorMsg(null);
    setSuccessMsg(null);
    try {
      await api.updateAdminUser(token, userId, { role: updatedRole });
      setSuccessMsg('Updated user role and invalidated prior sessions.');
      await loadPanelData();
    } catch (err) {
      setErrorMsg(err.message);
    }
  };

  const handleCheckEscalations = async () => {
    setErrorMsg(null);
    setSuccessMsg(null);
    try {
      const parsedTimeout = Number(escalationTimeoutSec);
      const timeoutSec = Number.isFinite(parsedTimeout) && parsedTimeout >= 30
        ? Math.min(86400, Math.round(parsedTimeout))
        : 300;
      const res = await api.checkUnacknowledgedEscalations(token, timeoutSec);
      setSuccessMsg(`Checked ${res.checked} stale assignments; escalated ${res.escalated_incidents?.length || 0} incidents.`);
      if (onRefreshHealth) await onRefreshHealth();
    } catch (err) {
      setErrorMsg(err.message);
    }
  };

  const handleExportCsv = async () => {
    setErrorMsg(null);
    try {
      const csvText = await api.exportAuditLogsCsv(token, {
        event_type: auditEventType || undefined,
        actor_id: auditActorFilter || undefined,
      });
      const blob = new Blob([csvText], { type: 'text/csv;charset=utf-8;' });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = 'meshlink_audit_logs.csv';
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      URL.revokeObjectURL(url);
      setSuccessMsg('Audit log CSV downloaded.');
    } catch (err) {
      setErrorMsg(err.message);
    }
  };

  const formatTs = (ts) => {
    if (!ts) return 'Never';
    const ms = ts < 1e12 ? ts * 1000 : ts;
    return new Date(ms).toLocaleString();
  };

  return (
    <section
      data-testid={`admin-panel-${mode.toLowerCase()}`}
      className="flex-1 h-full overflow-y-auto bg-[var(--bg-void)] p-4 space-y-4"
    >
      <div className="flex items-center justify-between gap-3 flex-wrap border-b border-[var(--border-tactical)] pb-3">
        <div>
          <h2 className="text-sm font-bold uppercase tracking-wider text-[var(--text-main)]">
            {mode === 'HEALTH' ? t('admin.health_title') : mode === 'ADMIN' ? t('admin.rbac_title') : t('admin.audit_title')}
          </h2>
          <p className="text-xs text-[var(--text-muted)]">
            {t('admin.subtitle')}
          </p>
        </div>
        <button
          type="button"
          onClick={loadPanelData}
          disabled={loading}
          className="min-h-[44px] px-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-panel)] hover:bg-[var(--bg-panel-hover)] text-xs font-bold flex items-center gap-1.5"
        >
          <RefreshCw className={`w-4 h-4 ${loading ? 'animate-spin' : ''}`} aria-hidden="true" />
          <span>{t('admin.refresh')}</span>
        </button>
      </div>

      {errorMsg && (
        <div role="alert" className="p-3 rounded border border-red-500 bg-red-950/60 text-red-100 text-xs flex items-center gap-2">
          <AlertTriangle className="w-4 h-4 shrink-0" aria-hidden="true" />
          <span>{errorMsg}</span>
        </div>
      )}

      {successMsg && (
        <div role="status" className="p-3 rounded border border-emerald-500 bg-emerald-950/60 text-emerald-100 text-xs flex items-center gap-2">
          <CheckCircle2 className="w-4 h-4 shrink-0" aria-hidden="true" />
          <span>{successMsg}</span>
        </div>
      )}

      {mode === 'HEALTH' && (
        <div className="space-y-4">
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3">
            <div className="p-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)]">
              <div className="flex items-center gap-2 text-xs text-[var(--text-muted)] mb-1">
                <Activity className="w-4 h-4 text-[var(--accent-healthy)]" aria-hidden="true" />
                <span>{t('admin.backend_api')}</span>
              </div>
              <div className="text-base font-mono font-bold uppercase text-[var(--text-main)]">
                {adminHealth?.backend_status || 'checking...'}
              </div>
            </div>
            <div className="p-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)]">
              <div className="flex items-center gap-2 text-xs text-[var(--text-muted)] mb-1">
                <Database className="w-4 h-4 text-[var(--accent-cyan)]" aria-hidden="true" />
                <span>{t('admin.database')}</span>
              </div>
              <div className="text-base font-mono font-bold uppercase text-[var(--text-main)]">
                {adminHealth?.database_status || 'unknown'}
              </div>
            </div>
            <div className="p-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)]">
              <div className="flex items-center gap-2 text-xs text-[var(--text-muted)] mb-1">
                <Wifi className="w-4 h-4 text-[var(--accent-blue)]" aria-hidden="true" />
                <span>{t('admin.ws_subscribers')}</span>
              </div>
              <div className="text-base font-mono font-bold text-[var(--text-main)]">
                {adminHealth?.websocket_subscribers ?? 0}
              </div>
            </div>
            <div className="p-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)]">
              <div className="flex items-center gap-2 text-xs text-[var(--text-muted)] mb-1">
                <Clock className="w-4 h-4 text-[var(--accent-warning)]" aria-hidden="true" />
                <span>{t('admin.outbox_queue')}</span>
              </div>
              <div className="text-base font-mono font-bold text-[var(--text-main)]">
                {t('admin.pending_count', { count: adminHealth?.outbox_queue_size ?? 0 })}
              </div>
            </div>
          </div>

          <div className="p-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] flex flex-col sm:flex-row sm:items-center justify-between gap-3">
            <div>
              <h3 className="text-xs font-bold uppercase text-[var(--text-main)]">{t('admin.watchdog_title')}</h3>
              <p className="text-xs text-[var(--text-muted)]">
                {t('admin.watchdog_desc')}
              </p>
            </div>
            <div className="flex items-center gap-2">
              <label htmlFor="escalation-timeout-input" className="text-xs text-[var(--text-muted)]">{t('admin.timeout_label')}</label>
              <input
                id="escalation-timeout-input"
                type="number"
                min={10}
                value={escalationTimeoutSec}
                onChange={(e) => {
                  const val = e.target.value;
                  setEscalationTimeoutSec(val === '' ? '' : Number(val));
                }}
                className="w-24 min-h-[44px] px-2 rounded border border-[var(--border-tactical)] bg-[var(--bg-void)] text-xs font-mono"
              />
              <button
                type="button"
                data-testid="check-escalations-btn"
                onClick={handleCheckEscalations}
                className="min-h-[44px] px-3 rounded bg-[var(--accent-warning)] text-white text-xs font-bold"
              >
                {t('admin.run_check')}
              </button>
            </div>
          </div>

          <div className="p-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] space-y-2">
            <h3 className="text-xs font-bold uppercase text-[var(--text-main)]">{t('admin.last_error_title')}</h3>
            <p className="text-xs font-mono text-[var(--text-muted)]">
              {adminHealth?.last_error ? `${adminHealth.last_error.source}: ${adminHealth.last_error.message} (${formatTs(adminHealth.last_error.timestamp)})` : t('admin.no_backend_errors')}
            </p>
          </div>

          <div className="p-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] space-y-2">
            <h3 className="text-xs font-bold uppercase text-[var(--text-main)]">{t('admin.device_sync_title')}</h3>
            {(adminHealth?.devices || []).length === 0 ? (
              <p className="text-xs text-[var(--text-dim)]">{t('admin.no_devices_sync')}</p>
            ) : (
              <div className="overflow-x-auto">
                <table className="w-full text-left text-xs">
                  <thead>
                    <tr className="border-b border-[var(--border-tactical)] text-[var(--text-muted)]">
                      <th className="py-2 pr-3">Device ID</th>
                      <th className="py-2 pr-3">Role</th>
                      <th className="py-2 pr-3">Status</th>
                      <th className="py-2 pr-3">Last Sync</th>
                      <th className="py-2">Battery</th>
                    </tr>
                  </thead>
                  <tbody>
                    {adminHealth.devices.map((d) => (
                      <tr key={d.device_id} className="border-b border-[var(--border-tactical)]/40">
                        <td className="py-2 pr-3 font-mono font-bold">{d.device_id}</td>
                        <td className="py-2 pr-3 uppercase">{d.role}</td>
                        <td className="py-2 pr-3">{d.status}</td>
                        <td className="py-2 pr-3 font-mono">{formatTs(d.last_seen_at)}</td>
                        <td className="py-2 font-mono">{d.battery_level != null ? `${d.battery_level}%` : '—'}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>

          <div className="p-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] space-y-2" data-testid="push-dlq-panel">
            <div className="flex items-center justify-between flex-wrap gap-2">
              <h3 className="text-xs font-bold uppercase text-[var(--text-main)]">
                {t('admin.dlq_title', { count: pushDlq.length })}
              </h3>
              {pushSummary && (
                <div className="flex items-center gap-2 text-[11px] font-mono text-[var(--text-muted)]">
                  <span>PENDING_ACK: {pushSummary.PENDING_ACK || 0}</span>
                  <span>ACK: {pushSummary.ACKNOWLEDGED || 0}</span>
                  <span>FAILED_DLQ: {pushSummary.FAILED_DLQ || 0}</span>
                </div>
              )}
            </div>
            {pushDlq.length === 0 ? (
              <p className="text-xs text-[var(--text-dim)]">{t('admin.no_dlq')}</p>
            ) : (
              <div className="overflow-x-auto">
                <table className="w-full text-left text-xs">
                  <thead>
                    <tr className="border-b border-[var(--border-tactical)] text-[var(--text-muted)]">
                      <th className="py-2 pr-3">Message ID</th>
                      <th className="py-2 pr-3">Channel</th>
                      <th className="py-2 pr-3">Recipient</th>
                      <th className="py-2 pr-3">Attempts</th>
                      <th className="py-2 pr-3">Reason</th>
                      <th className="py-2">Action</th>
                    </tr>
                  </thead>
                  <tbody>
                    {pushDlq.map((item) => (
                      <tr key={item.id} className="border-b border-[var(--border-tactical)]/40">
                        <td className="py-2 pr-3 font-mono">{item.message_id}</td>
                        <td className="py-2 pr-3 uppercase">{item.channel}</td>
                        <td className="py-2 pr-3">{item.recipient}</td>
                        <td className="py-2 pr-3 font-mono">{item.attempts}</td>
                        <td className="py-2 pr-3 text-[var(--text-muted)]">{item.reason}</td>
                        <td className="py-2">
                          <button
                            type="button"
                            data-testid={`replay-dlq-${item.id}`}
                            onClick={async () => {
                              setErrorMsg(null);
                              setSuccessMsg(null);
                              try {
                                const res = await api.replayAdminPushDlq(token, item.id);
                                setSuccessMsg(`DLQ ${item.id}: ${res.status}`);
                                await loadPanelData();
                              } catch (err) {
                                setErrorMsg(err.message || 'Replay failed');
                              }
                            }}
                            className="min-h-[36px] px-2.5 rounded bg-[var(--accent-blue)] text-white text-[11px] font-bold"
                          >
                            {t('admin.replay_btn')}
                          </button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        </div>
      )}

      {mode === 'ADMIN' && (
        <div className="grid grid-cols-1 xl:grid-cols-2 gap-4">
          {/* Device Management */}
          <div className="p-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] space-y-3">
            <div className="flex items-center justify-between">
              <h3 className="text-xs font-bold uppercase flex items-center gap-1.5">
                <Smartphone className="w-4 h-4 text-[var(--accent-cyan)]" aria-hidden="true" />
                <span>{t('admin.enrolled_devices', { count: devices.length })}</span>
              </h3>
            </div>
            {devices.length === 0 ? (
              <p className="text-xs text-[var(--text-dim)]">{t('admin.no_devices')}</p>
            ) : (
              <div className="space-y-2">
                {devices.map((d) => {
                  const isRevoked = d.status?.toUpperCase() === 'REVOKED';
                  return (
                    <div key={d.device_id} className="p-2.5 rounded border border-[var(--border-tactical)] bg-[var(--bg-void)] flex items-center justify-between gap-2 flex-wrap">
                      <div>
                        <div className="font-mono text-xs font-bold text-[var(--text-main)]">{d.device_id}</div>
                        <div className="text-[11px] text-[var(--text-muted)]">
                          Role: {d.role} | Status: {d.status} | Last Seen: {formatTs(d.last_seen_at)}
                        </div>
                      </div>
                      {canManageDevices && (
                        <button
                          type="button"
                          onClick={() => handleToggleDevice(d)}
                          className={`min-h-[44px] px-3 rounded text-xs font-bold flex items-center gap-1.5 ${
                            isRevoked
                              ? 'bg-[var(--accent-healthy)] text-white'
                              : 'bg-[var(--accent-sos)] text-white'
                          }`}
                        >
                          <Ban className="w-3.5 h-3.5" aria-hidden="true" />
                          <span>{isRevoked ? t('admin.reactivate') : t('admin.revoke')}</span>
                        </button>
                      )}
                    </div>
                  );
                })}
              </div>
            )}
          </div>

          {/* User & Role Management */}
          <div className="p-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] space-y-3">
            <h3 className="text-xs font-bold uppercase flex items-center gap-1.5">
              <ShieldCheck className="w-4 h-4 text-[var(--accent-blue)]" aria-hidden="true" />
              <span>{t('admin.user_assignments')}</span>
            </h3>
            {!canManageUsers ? (
              <p className="text-xs text-[var(--text-muted)]">
                {t('admin.admin_role_req')}
              </p>
            ) : (
              <>
                <form onSubmit={handleCreateUser} className="grid grid-cols-1 sm:grid-cols-4 gap-2">
                  <input
                    aria-label="New username"
                    type="text"
                    placeholder="Username"
                    value={newUsername}
                    onChange={(e) => setNewUsername(e.target.value)}
                    className="min-h-[44px] px-2.5 rounded border border-[var(--border-tactical)] bg-[var(--bg-void)] text-xs"
                  />
                  <input
                    aria-label="New user password"
                    type="password"
                    minLength={12}
                    placeholder="Password (min 12)"
                    value={newPassword}
                    onChange={(e) => setNewPassword(e.target.value)}
                    className="min-h-[44px] px-2.5 rounded border border-[var(--border-tactical)] bg-[var(--bg-void)] text-xs"
                  />
                  <select
                    aria-label="New user role"
                    value={newRole}
                    onChange={(e) => setNewRole(e.target.value)}
                    className="min-h-[44px] px-2 rounded border border-[var(--border-tactical)] bg-[var(--bg-void)] text-xs"
                  >
                    <option value="dispatcher">dispatcher</option>
                    <option value="commander">commander</option>
                    <option value="responder">responder</option>
                    <option value="viewer">viewer</option>
                    <option value="admin">admin</option>
                  </select>
                  <button
                    type="submit"
                    className="min-h-[44px] px-3 rounded bg-[var(--accent-blue)] text-white text-xs font-bold flex items-center justify-center gap-1.5"
                  >
                    <UserPlus className="w-3.5 h-3.5" aria-hidden="true" />
                    <span>{t('admin.add_user')}</span>
                  </button>
                </form>

                <div className="space-y-2">
                  {users.map((u) => {
                    const userActive = u.is_active !== false && u.status?.toLowerCase() === 'active';
                    return (
                      <div key={u.id} className="p-2.5 rounded border border-[var(--border-tactical)] bg-[var(--bg-void)] flex items-center justify-between gap-2 flex-wrap">
                        <div>
                          <div className="text-xs font-bold">{u.username}</div>
                          <div className="text-[11px] text-[var(--text-muted)]">Status: {u.status}</div>
                        </div>
                        <div className="flex items-center gap-2">
                          <select
                            aria-label={`Role for ${u.username}`}
                            value={u.role}
                            onChange={(e) => handleRoleChange(u.id, e.target.value)}
                            className="min-h-[44px] px-2 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] text-xs"
                          >
                            <option value="dispatcher">dispatcher</option>
                            <option value="commander">commander</option>
                            <option value="responder">responder</option>
                            <option value="viewer">viewer</option>
                            <option value="admin">admin</option>
                          </select>
                          <button
                            type="button"
                            data-testid={`toggle-user-active-${u.id}`}
                            onClick={() => handleToggleUserActive(u)}
                            className={`min-h-[44px] px-3 rounded text-xs font-bold ${
                              userActive
                                ? 'bg-[var(--accent-sos)] text-white'
                                : 'bg-[var(--accent-healthy)] text-white'
                            }`}
                          >
                            {userActive ? t('admin.deactivate') : t('admin.reactivate')}
                          </button>
                        </div>
                      </div>
                    );
                  })}
                </div>
              </>
            )}
          </div>
        </div>
      )}

      {mode === 'AUDIT' && (
        <div className="space-y-3">
          {!canReadAudit ? (
            <p className="text-xs text-[var(--text-muted)]">{t('admin.audit_perm_req')}</p>
          ) : (
            <>
              <div className="flex flex-wrap items-center gap-2">
                <input
                  aria-label="Filter by event type"
                  type="text"
                  placeholder="Event type (e.g. SOS_RECEIVED)"
                  value={auditEventType}
                  onChange={(e) => setAuditEventType(e.target.value)}
                  className="min-h-[44px] px-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] text-xs"
                />
                <input
                  aria-label="Filter by actor ID"
                  type="text"
                  placeholder="Actor ID"
                  value={auditActorFilter}
                  onChange={(e) => setAuditActorFilter(e.target.value)}
                  className="min-h-[44px] px-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] text-xs"
                />
                <button
                  type="button"
                  data-testid="export-audit-csv-btn"
                  onClick={handleExportCsv}
                  className="min-h-[44px] px-3 rounded bg-[var(--accent-blue)] text-white text-xs font-bold flex items-center gap-1.5 ml-auto"
                >
                  <Download className="w-4 h-4" aria-hidden="true" />
                  <span>{t('admin.export_csv')}</span>
                </button>
              </div>

              <div className="space-y-1.5">
                {auditLogs.length === 0 ? (
                  <p className="text-xs text-[var(--text-dim)] p-4 border border-[var(--border-tactical)] rounded">
                    {t('admin.no_audit')}
                  </p>
                ) : (
                  auditLogs.map((log) => (
                    <div key={log.id} className="p-2.5 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] text-xs flex items-start justify-between gap-3">
                      <div className="min-w-0">
                        <div className="font-mono font-bold text-[var(--accent-cyan)]">{log.event_type}</div>
                        <div className="text-[var(--text-muted)]">
                          Actor: {log.actor_id || 'system'} | Target: {log.target_type || '-'} / {log.target_id || '-'}
                        </div>
                      </div>
                      <span className="font-mono text-[11px] text-[var(--text-dim)] shrink-0">
                        {formatTs(log.created_at)}
                      </span>
                    </div>
                  ))
                )}
              </div>
            </>
          )}
        </div>
      )}
    </section>
  );
}
