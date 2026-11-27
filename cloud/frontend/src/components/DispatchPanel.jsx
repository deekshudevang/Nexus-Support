import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Activity,
  AlertTriangle,
  Archive,
  Battery,
  CheckCircle2,
  Clock,
  Pencil,
  Plus,
  Radio,
  RotateCcw,
  Send,
  Shield,
  Users,
  X,
} from 'lucide-react';
import {
  archiveV1Role,
  createV1Assignment,
  createV1Role,
  updateV1Role,
} from '../api';

const DEFAULT_ROLES = [
  { code: 'LEAD', label: 'Lead Coordinator', description: 'Scene command lead', is_default: true },
  { code: 'MEDIC', label: 'Combat / Field Medic', description: 'Trauma & triage care', is_default: true },
  { code: 'RESCUE', label: 'USAR Rescue', description: 'Search & extrication', is_default: true },
  { code: 'HAZMAT', label: 'HazMat Tech', description: 'Containment & decon', is_default: true },
  { code: 'SUPPORT', label: 'Logistics Support', description: 'Supply & relay unit', is_default: true },
];

const UNDO_WINDOW_SECONDS = 5;

function formatTelemetry(responder, authorized, fieldNames, unit = '') {
  if (authorized === false) return 'Restricted';
  for (const name of fieldNames) {
    const val = responder?.[name];
    if (val !== undefined && val !== null && val !== '') {
      return `${val}${unit}`;
    }
  }
  return 'Not reported';
}

export default function DispatchPanel({
  incident = null,
  isOpen = true,
  onClose,
  token,
  responders = [],
  teams = [],
  roles = [],
  onRolesChanged,
  onDispatchSuccess,
}) {
  const [selectedResponderId, setSelectedResponderId] = useState('');
  const [selectedTeamId, setSelectedTeamId] = useState('');
  const [selectedRoleCode, setSelectedRoleCode] = useState('LEAD');
  const [errorMsg, setErrorMsg] = useState('');
  const [isSubmitting, setIsSubmitting] = useState(false);

  // Delayed-commit 5-second undo state (no API call until timer expires or flush clicked)
  const [pendingDispatch, setPendingDispatch] = useState(null);
  const [dispatchOutcome, setDispatchOutcome] = useState(null);

  // Role management modal/drawer state
  const [showRoleManager, setShowRoleManager] = useState(false);
  const [newRoleCode, setNewRoleCode] = useState('');
  const [newRoleLabel, setNewRoleLabel] = useState('');
  const [editingRoleId, setEditingRoleId] = useState(null);
  const [editingRoleLabel, setEditingRoleLabel] = useState('');
  const [roleError, setRoleError] = useState('');
  const [roleBusy, setRoleBusy] = useState(false);

  const commitTimeoutRef = useRef(null);
  const countdownIntervalRef = useRef(null);
  const outcomeTimeoutRef = useRef(null);

  const clearPendingTimers = () => {
    if (commitTimeoutRef.current) {
      clearTimeout(commitTimeoutRef.current);
      commitTimeoutRef.current = null;
    }
    if (countdownIntervalRef.current) {
      clearInterval(countdownIntervalRef.current);
      countdownIntervalRef.current = null;
    }
  };

  useEffect(() => {
    return () => {
      clearPendingTimers();
      if (outcomeTimeoutRef.current) clearTimeout(outcomeTimeoutRef.current);
    };
  }, []);

  const availableRoles = useMemo(() => {
    const merged = [...DEFAULT_ROLES];
    const seen = new Set(merged.map((r) => r.code));
    for (const r of roles) {
      const roleName = (r.name || r.code || '').toUpperCase();
      if (!r.is_archived && roleName && !seen.has(roleName)) {
        seen.add(roleName);
        merged.push({ ...r, code: roleName, label: r.description || r.label || roleName });
      } else if (!r.is_archived && roleName && seen.has(roleName)) {
        const idx = merged.findIndex((m) => m.code === roleName);
        if (idx >= 0) merged[idx] = { ...merged[idx], ...r, code: roleName, label: r.description || r.label || merged[idx].label };
      }
    }
    return merged;
  }, [roles]);

  const executeCommit = async (payload) => {
    clearPendingTimers();
    setPendingDispatch(null);
    setIsSubmitting(true);
    setErrorMsg('');
    try {
      const result = await createV1Assignment(token, {
        incident_id: payload.incidentId,
        responder_id: payload.responderId || undefined,
        team_id: payload.teamId || undefined,
        role: payload.roleCode,
      });
      setDispatchOutcome({
        type: 'success',
        message: `Tactical assignment successfully committed and relayed to field mesh (#${payload.incidentId} -> ${payload.targetName}).`,
      });
      onDispatchSuccess?.(result);
      outcomeTimeoutRef.current = setTimeout(() => setDispatchOutcome(null), 5000);
    } catch (err) {
      const message =
        err.status === 409
          ? `CONCURRENCY CONFLICT (HTTP 409): ${err.message || 'Responder is already assigned or unavailable.'}`
          : err.message || 'Dispatch assignment failed.';
      setErrorMsg(message);
      setDispatchOutcome({
        type: 'error',
        message,
      });
    } finally {
      setIsSubmitting(false);
    }
  };

  const handleQueueDispatch = () => {
    if (!incident) return;
    if (!selectedResponderId && !selectedTeamId) {
      setErrorMsg('Select a field unit/responder or team before dispatching.');
      return;
    }

    clearPendingTimers();
    const chosenResponder = responders.find(
      (r) => String(r.id) === String(selectedResponderId)
    );
    const chosenTeam = teams.find((t) => String(t.id) === String(selectedTeamId));
    const targetName =
      chosenResponder?.name ||
      chosenResponder?.callsign ||
      chosenTeam?.name ||
      'Selected Unit';

    const payload = {
      incidentId: incident.id || incident.uuid,
      incidentTitle: incident.title || incident.incident_type || `Incident #${incident.id}`,
      responderId: selectedResponderId ? Number(selectedResponderId) || selectedResponderId : null,
      teamId: selectedTeamId ? Number(selectedTeamId) || selectedTeamId : null,
      roleCode: selectedRoleCode,
      targetName,
      secondsLeft: UNDO_WINDOW_SECONDS,
    };

    setErrorMsg('');
    setDispatchOutcome(null);
    setPendingDispatch(payload);

    // Close modal immediately for non-blocking triage while giving 5s to cancel
    onClose?.();

    countdownIntervalRef.current = setInterval(() => {
      setPendingDispatch((prev) =>
        prev && prev.secondsLeft > 1
          ? { ...prev, secondsLeft: prev.secondsLeft - 1 }
          : prev
      );
    }, 1000);

    commitTimeoutRef.current = setTimeout(() => {
      executeCommit(payload);
    }, UNDO_WINDOW_SECONDS * 1000);
  };

  const handleUndoDispatch = () => {
    clearPendingTimers();
    setPendingDispatch(null);
    setDispatchOutcome({
      type: 'cancelled',
      message: 'Dispatch cancelled before server transmission.',
    });
    outcomeTimeoutRef.current = setTimeout(() => setDispatchOutcome(null), 4000);
  };

  const handleCreateCustomRole = async (e) => {
    e.preventDefault();
    const name = newRoleCode.trim().toUpperCase().replace(/\s+/g, '_');
    const description = newRoleLabel.trim();
    if (!name) {
      setRoleError('Role code/name is required.');
      return;
    }
    setRoleBusy(true);
    setRoleError('');
    try {
      await createV1Role(token, { name, description });
      setNewRoleCode('');
      setNewRoleLabel('');
      onRolesChanged?.();
    } catch (err) {
      setRoleError(err.message || 'Failed to create role (Commander permissions required).');
    } finally {
      setRoleBusy(false);
    }
  };

  const handleSaveRoleRename = async (roleId) => {
    if (!editingRoleLabel.trim()) return;
    setRoleBusy(true);
    setRoleError('');
    try {
      await updateV1Role(token, roleId, {
        name: editingRoleLabel.trim().toUpperCase().replace(/\s+/g, '_'),
      });
      setEditingRoleId(null);
      setEditingRoleLabel('');
      onRolesChanged?.();
    } catch (err) {
      setRoleError(err.message || 'Failed to update role.');
    } finally {
      setRoleBusy(false);
    }
  };

  const handleArchiveRole = async (roleId) => {
    setRoleBusy(true);
    setRoleError('');
    try {
      await archiveV1Role(token, roleId);
      onRolesChanged?.();
    } catch (err) {
      setRoleError(err.message || 'Failed to archive role.');
    } finally {
      setRoleBusy(false);
    }
  };

  if (!isOpen && !pendingDispatch && !dispatchOutcome) {
    return null;
  }

  return (
    <>
      {/* Main Dispatch Modal */}
      {isOpen && (
        <div
          role="dialog"
          aria-modal="true"
          aria-labelledby="dispatch-modal-title"
          className="fixed inset-0 z-[1200] bg-black/75 flex items-center justify-center p-4"
        >
          <div className="w-full max-w-2xl max-h-[90vh] flex flex-col bg-[#111827] border border-[#475569] rounded-md shadow-2xl overflow-hidden">
            {/* Header */}
            <div className="px-4 py-3 bg-[#0f172a] border-b border-[#334155] flex items-center justify-between gap-3">
              <div className="min-w-0">
                <h2
                  id="dispatch-modal-title"
                  className="text-sm font-bold text-[#f8fafc] uppercase tracking-wider flex items-center gap-2 truncate"
                >
                  <Send className="w-4 h-4 text-[#38bdf8] shrink-0" aria-hidden="true" />
                  <span>
                    {incident
                      ? `DISPATCH ASSIGNMENT // COMMAND OVERRIDE (#${incident.id || incident.uuid})`
                      : 'FIELD RESPONDER ROSTER & DISPATCH'}
                  </span>
                </h2>
                <p className="text-xs text-[#cbd5e1] truncate mt-0.5">
                  {incident
                    ? `${incident.title || incident.incident_type || 'Emergency SOS'} — Severity P${
                        incident.severity ?? incident.priority_score ?? '?'
                      }`
                    : 'Zero-Fabrication live responder status monitor'}
                </p>
              </div>
              {onClose && (
                <button
                  type="button"
                  aria-label="Close dispatch modal"
                  onClick={onClose}
                  className="min-w-[44px] min-h-[44px] flex items-center justify-center bg-[#1e293b] hover:bg-[#334155] text-[#f8fafc] border border-[#475569] rounded"
                >
                  <X className="w-4 h-4" aria-hidden="true" />
                </button>
              )}
            </div>

            {/* Body */}
            <div className="flex-1 overflow-y-auto p-4 space-y-4">
              {errorMsg && (
                <div
                  role="alert"
                  data-testid="dispatch-error-banner"
                  className="p-3 bg-[#450a0a] border border-[#dc2626] rounded text-xs text-[#fecaca] flex items-center gap-2"
                >
                  <AlertTriangle className="w-4 h-4 shrink-0" aria-hidden="true" />
                  <span>{errorMsg}</span>
                </div>
              )}

              {/* Role Selection + Manager Toggle */}
              <div>
                <div className="flex items-center justify-between mb-2">
                  <span className="text-xs font-bold uppercase tracking-wider text-[#cbd5e1]">
                    Mission Role Assignment
                  </span>
                  <button
                    type="button"
                    data-testid="manage-roles-btn"
                    onClick={() => setShowRoleManager((v) => !v)}
                    className="min-h-[44px] px-3 py-1.5 text-xs font-semibold bg-[#1e293b] hover:bg-[#334155] text-[#e0f2fe] border border-[#475569] rounded flex items-center gap-1.5"
                  >
                    <Shield className="w-3.5 h-3.5 text-[#38bdf8]" aria-hidden="true" />
                    <span>{showRoleManager ? 'Hide Role Manager' : 'Manage Roles'}</span>
                  </button>
                </div>

                <div className="flex flex-wrap gap-2">
                  {availableRoles.map((role) => {
                    const active = selectedRoleCode === role.code;
                    return (
                      <button
                        key={role.code}
                        type="button"
                        onClick={() => setSelectedRoleCode(role.code)}
                        className={`min-h-[44px] px-3 py-2 rounded border text-xs font-bold transition-colors ${
                          active
                            ? 'bg-[#0369a1] text-[#f8fafc] border-[#38bdf8]'
                            : 'bg-[#1e293b] text-[#cbd5e1] border-[#475569] hover:bg-[#334155]'
                        }`}
                      >
                        {role.code}
                      </button>
                    );
                  })}
                </div>
              </div>

              {/* Custom Role CRUD Drawer (Commanders Only server-enforced) */}
              {showRoleManager && (
                <div
                  data-testid="role-manager-panel"
                  className="p-3 bg-[#0f172a] border border-[#475569] rounded space-y-3"
                >
                  <h3 className="text-xs font-bold uppercase text-[#f8fafc]">
                    Tactical Role Registry
                  </h3>
                  {roleError && (
                    <div
                      role="alert"
                      className="p-2 bg-[#450a0a] border border-[#dc2626] rounded text-xs text-[#fecaca]"
                    >
                      {roleError}
                    </div>
                  )}

                  <form onSubmit={handleCreateCustomRole} className="flex flex-wrap gap-2">
                    <input
                      type="text"
                      aria-label="New role code"
                      placeholder="CODE (e.g. K9_SAR)"
                      value={newRoleCode}
                      onChange={(e) => setNewRoleCode(e.target.value)}
                      className="w-32 min-h-[44px] bg-[#111827] border border-[#475569] rounded px-2.5 text-xs text-[#f8fafc] font-mono uppercase"
                    />
                    <input
                      type="text"
                      aria-label="New role label"
                      placeholder="Role title (e.g. K9 Search Team)"
                      value={newRoleLabel}
                      onChange={(e) => setNewRoleLabel(e.target.value)}
                      className="flex-1 min-w-[160px] min-h-[44px] bg-[#111827] border border-[#475569] rounded px-2.5 text-xs text-[#f8fafc]"
                    />
                    <button
                      type="submit"
                      disabled={roleBusy}
                      className="min-h-[44px] px-3 py-2 bg-[#047857] hover:bg-[#059669] disabled:opacity-50 text-[#f8fafc] border border-[#34d399] rounded text-xs font-bold flex items-center gap-1"
                    >
                      <Plus className="w-3.5 h-3.5" aria-hidden="true" />
                      <span>Add Role</span>
                    </button>
                  </form>

                  <div className="space-y-1.5 max-h-40 overflow-y-auto">
                    {roles.map((r) => {
                      const rName = r.name || r.code;
                      const rDesc = r.description || r.label || '';
                      return (
                      <div
                        key={r.id || rName}
                        className="flex items-center justify-between gap-2 p-2 bg-[#111827] border border-[#334155] rounded text-xs"
                      >
                        <div className="flex items-center gap-2 min-w-0 flex-1">
                          <span className="font-mono font-bold text-[#38bdf8] shrink-0">
                            {rName}
                          </span>
                          {editingRoleId === r.id ? (
                            <input
                              type="text"
                              value={editingRoleLabel}
                              onChange={(e) => setEditingRoleLabel(e.target.value)}
                              className="min-h-[44px] flex-1 bg-[#0f172a] border border-[#38bdf8] rounded px-2 text-xs text-[#f8fafc]"
                            />
                          ) : (
                            <span className="text-[#e2e8f0] truncate">
                              {rDesc}
                              {r.is_archived ? ' (Archived)' : ''}
                            </span>
                          )}
                        </div>
                        {!r.is_default && r.id && !r.is_archived && (
                          <div className="flex items-center gap-1 shrink-0">
                            {editingRoleId === r.id ? (
                              <button
                                type="button"
                                onClick={() => handleSaveRoleRename(r.id)}
                                className="min-h-[44px] px-2.5 bg-[#0369a1] text-[#f8fafc] rounded font-semibold"
                              >
                                Save
                              </button>
                            ) : (
                              <button
                                type="button"
                                aria-label={`Rename role ${rName}`}
                                onClick={() => {
                                  setEditingRoleId(r.id);
                                  setEditingRoleLabel(rName);
                                }}
                                className="min-w-[44px] min-h-[44px] flex items-center justify-center bg-[#1e293b] text-[#e2e8f0] border border-[#475569] rounded"
                              >
                                <Pencil className="w-3.5 h-3.5" aria-hidden="true" />
                              </button>
                            )}
                            <button
                              type="button"
                              aria-label={`Archive role ${rName}`}
                              onClick={() => handleArchiveRole(r.id)}
                              className="min-w-[44px] min-h-[44px] flex items-center justify-center bg-[#450a0a] text-[#fecaca] border border-[#dc2626] rounded"
                            >
                              <Archive className="w-3.5 h-3.5" aria-hidden="true" />
                            </button>
                          </div>
                        )}
                      </div>
                      );
                    })}
                  </div>
                </div>
              )}

              {/* Team Selection */}
              {teams.length > 0 && (
                <div>
                  <label
                    htmlFor="team-select"
                    className="block text-xs font-bold uppercase tracking-wider text-[#cbd5e1] mb-1.5"
                  >
                    Optional Team Dispatch
                  </label>
                  <select
                    id="team-select"
                    value={selectedTeamId}
                    onChange={(e) => setSelectedTeamId(e.target.value)}
                    className="w-full min-h-[44px] bg-[#0f172a] border border-[#475569] rounded px-3 text-xs text-[#f8fafc]"
                  >
                    <option value="">-- Individual Unit Only --</option>
                    {teams.map((team) => (
                      <option key={team.id} value={team.id}>
                        {team.name} ({team.team_type || 'Field Team'})
                      </option>
                    ))}
                  </select>
                </div>
              )}

              {/* Responder Cards (Strict Truthful Telemetry & Authorized Vitals Only) */}
              <div>
                <div className="flex flex-wrap items-center justify-between gap-2 mb-2">
                  <label
                    htmlFor="responder-select-dropdown"
                    className="text-xs font-bold uppercase tracking-wider text-[#cbd5e1]"
                  >
                    Available Responders ({responders.length})
                  </label>
                  <select
                    id="responder-select-dropdown"
                    data-testid="responder-select"
                    value={selectedResponderId}
                    onChange={(e) => setSelectedResponderId(e.target.value)}
                    className="min-h-[44px] bg-[#0f172a] border border-[#475569] rounded px-3 text-xs text-[#f8fafc]"
                  >
                    <option value="">-- Select Field Unit --</option>
                    {responders.map((resp) => (
                      <option key={resp.id} value={String(resp.id)}>
                        {resp.name || resp.callsign || `Unit #${resp.id}`} ({resp.availability || resp.status || 'UNKNOWN'})
                      </option>
                    ))}
                  </select>
                </div>
                {responders.length === 0 ? (
                  <div
                    data-testid="empty-responders"
                    className="p-4 bg-[#0f172a] border border-dashed border-[#475569] rounded text-center text-xs text-[#cbd5e1]"
                  >
                    <Users className="w-6 h-6 mx-auto mb-1.5 text-[#94a3b8]" aria-hidden="true" />
                    <p className="font-bold text-[#f8fafc] uppercase">NO FIELD ASSETS ONLINE</p>
                    <p className="text-[11px] text-[#94a3b8] mt-1">
                      Zero-Fabrication active. Connect field radios or register SAR personnel to populate live telemetry.
                    </p>
                  </div>
                ) : (
                  <div className="space-y-2">
                    {responders.map((resp) => {
                      const isSelected = String(selectedResponderId) === String(resp.id);
                      const avail = (resp.availability || resp.status || 'UNKNOWN').toUpperCase();
                      const authVitals = resp.authorized_vitals;

                      const hrText = formatTelemetry(resp, authVitals, ['heart_rate', 'heartRate'], ' BPM');
                      const o2Text = formatTelemetry(resp, authVitals, ['o2_level', 'o2Level'], '%');
                      const battText = formatTelemetry(resp, authVitals, ['battery_level', 'battery'], '%');
                      const rssiText = formatTelemetry(resp, authVitals, ['rssi'], ' dBm');

                      return (
                        <button
                          key={resp.id}
                          type="button"
                          data-testid={`responder-option-${resp.id}`}
                          onClick={() => setSelectedResponderId(String(resp.id))}
                          className={`w-full text-left p-3 rounded border transition-colors ${
                            isSelected
                              ? 'bg-[#082f49] border-[#38bdf8]'
                              : 'bg-[#0f172a] border-[#334155] hover:border-[#64748b]'
                          }`}
                        >
                          <div className="flex items-center justify-between gap-2 mb-1.5">
                            <span className="text-xs font-bold text-[#f8fafc]">
                              {resp.callsign ? `${resp.callsign} // ` : ''}
                              {resp.name || `Unit #${resp.id}`}
                              {resp.responder_type ? ` (${resp.responder_type})` : ''}
                            </span>
                            <span
                              className={`px-2 py-0.5 rounded border text-[10px] font-mono font-bold ${
                                avail === 'AVAILABLE'
                                  ? 'bg-[#064e3b] text-[#a7f3d0] border-[#059669]'
                                  : avail === 'BUSY' || avail === 'DEPLOYED'
                                  ? 'bg-[#451a03] text-[#fde68a] border-[#d97706]'
                                  : 'bg-[#1e293b] text-[#cbd5e1] border-[#475569]'
                              }`}
                            >
                              {avail}
                            </span>
                          </div>
                          <div className="grid grid-cols-2 sm:grid-cols-4 gap-2 text-[11px] font-mono text-[#cbd5e1]">
                            <span className="flex items-center gap-1">
                              <Activity className="w-3 h-3 text-[#f87171]" aria-hidden="true" />
                              <span>HR: {hrText}</span>
                            </span>
                            <span className="flex items-center gap-1">
                              <Shield className="w-3 h-3 text-[#38bdf8]" aria-hidden="true" />
                              <span>SpO2: {o2Text}</span>
                            </span>
                            <span className="flex items-center gap-1">
                              <Battery className="w-3 h-3 text-[#34d399]" aria-hidden="true" />
                              <span>Batt: {battText}</span>
                            </span>
                            <span className="flex items-center gap-1">
                              <Radio className="w-3 h-3 text-[#fbbf24]" aria-hidden="true" />
                              <span>RSSI: {rssiText}</span>
                            </span>
                          </div>
                        </button>
                      );
                    })}
                  </div>
                )}
              </div>
            </div>

            {/* Footer */}
            <div className="px-4 py-3 bg-[#0f172a] border-t border-[#334155] flex flex-wrap items-center justify-between gap-2">
              <span className="text-[11px] text-[#cbd5e1]">
                {responders.length === 0 && !selectedTeamId
                  ? 'No responders online — register a field unit or select a team to enable dispatch.'
                  : !selectedResponderId && !selectedTeamId
                  ? 'Select a responder or team above to enable dispatch (5s undo window).'
                  : 'Delayed commit: 5-second undo window before mesh transmission.'}
              </span>
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  onClick={onClose}
                  className="min-h-[44px] px-4 py-2 bg-[#1e293b] hover:bg-[#334155] text-[#e2e8f0] border border-[#475569] rounded text-xs font-bold"
                >
                  CANCEL
                </button>
                <button
                  type="button"
                  data-testid="confirm-dispatch-btn"
                  disabled={isSubmitting || (!selectedResponderId && !selectedTeamId)}
                  onClick={handleQueueDispatch}
                  className="min-h-[44px] px-4 py-2 bg-[#0284c7] hover:bg-[#0369a1] disabled:opacity-40 text-[#f8fafc] border border-[#38bdf8] rounded text-xs font-bold flex items-center gap-1.5"
                >
                  <Send className="w-3.5 h-3.5" aria-hidden="true" />
                  <span>CONFIRM DISPATCH</span>
                </button>
              </div>
            </div>
          </div>
        </div>
      )}

      {/* True Delayed-Commit Floating Undo Toast */}
      {pendingDispatch && (
        <div
          role="status"
          aria-live="polite"
          data-testid="undo-dispatch-toast"
          className="fixed bottom-4 right-4 z-[1300] max-w-md bg-[#111827] border-2 border-[#f59e0b] rounded-md p-3 shadow-2xl flex items-center justify-between gap-3"
        >
          <div className="flex items-center gap-2.5 min-w-0">
            <Clock className="w-5 h-5 text-[#fbbf24] shrink-0" aria-hidden="true" />
            <div className="min-w-0">
              <p className="text-xs font-bold text-[#f8fafc] truncate">
                Dispatching {pendingDispatch.targetName} ({pendingDispatch.roleCode})
              </p>
              <p className="text-[11px] text-[#fde68a] font-mono">
                Transmitting in {pendingDispatch.secondsLeft}s — #
                {pendingDispatch.incidentId}
              </p>
            </div>
          </div>
          <div className="flex items-center gap-1.5 shrink-0">
            <button
              type="button"
              data-testid="undo-dispatch-btn"
              onClick={handleUndoDispatch}
              className="min-h-[44px] px-3 py-1.5 bg-[#7f1d1d] hover:bg-[#991b1b] text-[#fecaca] border border-[#dc2626] rounded text-xs font-bold flex items-center gap-1"
            >
              <RotateCcw className="w-3.5 h-3.5" aria-hidden="true" />
              <span>UNDO</span>
            </button>
            <button
              type="button"
              data-testid="flush-dispatch-btn"
              onClick={() => executeCommit(pendingDispatch)}
              className="min-h-[44px] px-3 py-1.5 bg-[#0369a1] hover:bg-[#0284c7] text-[#f8fafc] border border-[#38bdf8] rounded text-xs font-bold"
            >
              SEND NOW
            </button>
          </div>
        </div>
      )}

      {/* Post-Dispatch Outcome Banner */}
      {dispatchOutcome && !pendingDispatch && (
        <div
          role={dispatchOutcome.type === 'error' ? 'alert' : 'status'}
          data-testid="dispatch-outcome-toast"
          className={`fixed bottom-4 right-4 z-[1300] max-w-md rounded-md p-3 shadow-2xl border flex items-center gap-2.5 text-xs font-semibold ${
            dispatchOutcome.type === 'success'
              ? 'bg-[#064e3b] border-[#34d399] text-[#ecfdf5]'
              : dispatchOutcome.type === 'error'
              ? 'bg-[#450a0a] border-[#dc2626] text-[#fecaca]'
              : 'bg-[#1e293b] border-[#475569] text-[#e2e8f0]'
          }`}
        >
          {dispatchOutcome.type === 'success' ? (
            <CheckCircle2 className="w-4 h-4 text-[#34d399] shrink-0" aria-hidden="true" />
          ) : dispatchOutcome.type === 'error' ? (
            <AlertTriangle className="w-4 h-4 text-[#f87171] shrink-0" aria-hidden="true" />
          ) : (
            <RotateCcw className="w-4 h-4 text-[#94a3b8] shrink-0" aria-hidden="true" />
          )}
          <span>{dispatchOutcome.message}</span>
          <button
            type="button"
            aria-label="Dismiss notification"
            onClick={() => setDispatchOutcome(null)}
            className="min-w-[44px] min-h-[44px] -my-2 -mr-2 flex items-center justify-center"
          >
            <X className="w-3.5 h-3.5" aria-hidden="true" />
          </button>
        </div>
      )}
    </>
  );
}
