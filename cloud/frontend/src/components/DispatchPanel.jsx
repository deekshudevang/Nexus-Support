import React, { useState, useEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import '../i18n';
import {
  Truck,
  HeartPulse,
  BatteryCharging,
  Radio,
  Shield,
  Send,
  X,
  CheckCircle2,
  AlertTriangle,
  RefreshCw,
} from 'lucide-react';
import { formatIncidentMessage } from '../utils/payloadFormatter';

/** @param {Record<string, any>} props */
export default function DispatchPanel({
  responders = [],
  teams = [],
  selectedIncident = null,
  isModalOpen = false,
  modalMode = 'assign',
  isLoading = false,
  loadError = null,
  onRetry,
  onCloseModal,
  onDispatchSubmit,
  onReassignSubmit,
  onCloseIncidentSubmit,
  actor = null,
}) {
  const { t } = useTranslation();
  const [selectedResponderId, setSelectedResponderId] = useState('');
  const [selectedTeamId, setSelectedTeamId] = useState('');
  const [actionMode, setActionMode] = useState(modalMode || 'assign');
  const [notes, setNotes] = useState('');
  const [isDispatching, setIsDispatching] = useState(false);
  const [dispatchSuccess, setDispatchSuccess] = useState(null);
  const [dispatchError, setDispatchError] = useState(null);
  const closeBtnRef = useRef(null);
  const modalRef = useRef(null);

  const closeTimerRef = useRef(null);

  const perms = new Set(actor?.permissions || []);
  const role = (actor?.role || 'commander').toLowerCase();
  const canClose = !actor || perms.has('incident:close') || role === 'admin' || role === 'commander';

  useEffect(() => {
    if (closeTimerRef.current) {
      clearTimeout(closeTimerRef.current);
      closeTimerRef.current = null;
    }
    setActionMode(modalMode || 'assign');
    setDispatchError(null);
    setDispatchSuccess(null);
    setSelectedResponderId('');
    setSelectedTeamId('');
    setNotes('');
    if (isModalOpen && closeBtnRef.current) {
      closeBtnRef.current.focus();
    }
    return () => {
      if (closeTimerRef.current) {
        clearTimeout(closeTimerRef.current);
        closeTimerRef.current = null;
      }
    };
  }, [isModalOpen, modalMode, selectedIncident?.uuid]);

  useEffect(() => {
    if (!isModalOpen) return;
    const handleKeyDown = (e) => {
      if (e.key === 'Escape' && onCloseModal) {
        onCloseModal();
        return;
      }
      if (e.key === 'Tab' && modalRef.current) {
        const focusable = Array.from(
          modalRef.current.querySelectorAll(
            'button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])'
          )
        );
        if (focusable.length === 0) return;
        const first = focusable[0];
        const last = focusable[focusable.length - 1];
        if (e.shiftKey && (document.activeElement === first || !modalRef.current.contains(document.activeElement))) {
          e.preventDefault();
          last.focus();
        } else if (!e.shiftKey && document.activeElement === last) {
          e.preventDefault();
          first.focus();
        }
      }
    };
    window.addEventListener('keydown', handleKeyDown);
    return () => window.removeEventListener('keydown', handleKeyDown);
  }, [isModalOpen, onCloseModal]);

  const handleDispatch = async (e) => {
    e.preventDefault();
    if (!selectedIncident) return;
    setIsDispatching(true);
    setDispatchError(null);
    setDispatchSuccess(null);

    try {
      if (actionMode === 'close') {
        if (!notes.trim()) {
          throw new Error(t('dispatch.notes_required_err'));
        }
        if (onCloseIncidentSubmit) {
          await onCloseIncidentSubmit({
            incident_id: selectedIncident.uuid,
            notes: notes.trim(),
            target_status: 'RESOLVED',
          });
        }
        setDispatchSuccess(t('dispatch.success_closed'));
      } else if (actionMode === 'reassign') {
        if (!selectedResponderId) return;
        if (onReassignSubmit) {
          await onReassignSubmit({
            incident_id: selectedIncident.uuid,
            responder_id: selectedResponderId,
            team_id: selectedTeamId || null,
            reason: notes.trim() || 'Dispatcher reassignment',
          });
        }
        setDispatchSuccess(t('dispatch.success_reassigned'));
      } else {
        if (!selectedResponderId) return;
        if (onDispatchSubmit) {
          await onDispatchSubmit({
            incident_id: selectedIncident.uuid,
            responder_id: selectedResponderId,
            team_id: selectedTeamId || null,
          });
        }
        setDispatchSuccess(t('dispatch.success_assigned'));
      }
      if (closeTimerRef.current) clearTimeout(closeTimerRef.current);
      closeTimerRef.current = setTimeout(() => {
        closeTimerRef.current = null;
        setDispatchSuccess(null);
        setSelectedResponderId('');
        setSelectedTeamId('');
        setNotes('');
        if (onCloseModal) onCloseModal();
      }, 1000);
    } catch (err) {
      if (err.status === 409) {
        setDispatchError(`CONCURRENCY CONFLICT (HTTP 409): ${err.detail || err.message}`);
      } else if (err.status === 403) {
        setDispatchError(`ACCESS DENIED (HTTP 403): ${err.detail || err.message}`);
      } else {
        setDispatchError(err.message || 'Action failed');
      }
    } finally {
      setIsDispatching(false);
    }
  };

  return (
    <aside className="flex flex-col h-full bg-[var(--bg-surface)] border-l border-[var(--border-tactical)] overflow-hidden">
      <div className="p-3 bg-[var(--bg-void)] border-b border-[var(--border-tactical)] flex items-center justify-between shrink-0">
        <div className="flex items-center gap-2">
          <Truck className="w-4 h-4 text-[var(--accent-cyan)]" aria-hidden="true" />
          <h2 className="text-xs font-bold uppercase tracking-wider text-[var(--text-main)]">
            {t('dispatch.title')}
          </h2>
        </div>
        <span className="text-[11px] font-mono px-2 py-0.5 bg-[var(--bg-panel)] text-[var(--accent-healthy)] border border-[var(--border-tactical)] rounded">
          {t('dispatch.ready_count', { count: responders.filter((r) => (r.availability || r.status) === 'AVAILABLE').length })}
        </span>
      </div>

      <div className="flex-1 overflow-y-auto p-3 space-y-2.5">
        {loadError && (
          <div
            data-testid="responders-error-banner"
            role="alert"
            className="p-2.5 bg-red-950/90 border border-red-500 text-red-100 rounded text-xs flex items-center justify-between gap-2"
          >
            <div className="flex items-center gap-2 min-w-0">
              <AlertTriangle className="w-4 h-4 shrink-0" aria-hidden="true" />
              <span className="truncate">{loadError}</span>
            </div>
            {onRetry && (
              <button
                type="button"
                onClick={onRetry}
                className="min-h-[36px] px-2.5 rounded bg-red-800 hover:bg-red-700 text-white text-[11px] font-bold shrink-0"
              >
                {t('dispatch.retry')}
              </button>
            )}
          </div>
        )}
        {isLoading && responders.length === 0 ? (
          <div
            data-testid="loading-responders"
            className="h-44 flex flex-col items-center justify-center text-center p-4 bg-[var(--bg-void)] border border-[var(--border-tactical)] rounded text-[var(--text-muted)]"
          >
            <RefreshCw className="w-6 h-6 text-[var(--accent-cyan)] animate-spin mb-2" aria-hidden="true" />
            <p className="text-xs font-mono">{t('dispatch.syncing')}</p>
          </div>
        ) : responders.length === 0 ? (
          <div
            data-testid="empty-responders"
            className="h-44 flex flex-col items-center justify-center text-center p-4 bg-[var(--bg-void)] border border-dashed border-[var(--border-tactical)] rounded text-[var(--text-muted)]"
          >
            <Shield className="w-8 h-8 text-[var(--text-dim)] mb-2" aria-hidden="true" />
            <p className="text-xs font-bold uppercase text-[var(--text-main)]">{t('dispatch.empty_title')}</p>
            <p className="text-xs text-[var(--text-muted)] mt-1">
              {t('dispatch.empty_desc')}
            </p>
          </div>
        ) : (
          responders.map((resp) => {
            const avail = (resp.availability || resp.status || 'UNKNOWN').toUpperCase();
            const isAvailable = avail === 'AVAILABLE';
            return (
              <div
                key={resp.id}
                className="p-3 rounded bg-[var(--bg-void)] border border-[var(--border-tactical)] space-y-2 text-xs"
              >
                <div className="flex items-start justify-between gap-2">
                  <div>
                    <span className="font-bold text-[var(--text-main)] text-xs block">{resp.callsign || resp.name}</span>
                    <span className="text-[11px] text-[var(--text-muted)] font-mono">
                      {resp.responder_type || resp.team || 'RESCUE UNIT'}
                    </span>
                  </div>
                  <span
                    className={`px-2 py-0.5 text-[11px] font-mono font-bold rounded border ${
                      isAvailable
                        ? 'bg-emerald-950/90 text-emerald-100 border-emerald-500'
                        : 'bg-sky-950/90 text-sky-100 border-sky-500'
                    }`}
                  >
                    {avail}
                  </span>
                </div>

                {/* Only render real reported telemetry (Zero-Fabrication fallback) */}
                <div className="grid grid-cols-2 gap-1.5 text-[11px] font-mono text-[var(--text-muted)] pt-1 border-t border-[var(--border-tactical)]">
                  <div className="flex items-center gap-1.5">
                    <HeartPulse className="w-3.5 h-3.5 text-[var(--accent-sos)]" aria-hidden="true" />
                    <span>{resp.heartRate != null ? `${resp.heartRate} BPM` : 'HR: N/A'}</span>
                  </div>
                  <div className="flex items-center gap-1.5">
                    <Shield className="w-3.5 h-3.5 text-[var(--accent-cyan)]" aria-hidden="true" />
                    <span>{resp.o2Level != null ? `${resp.o2Level}% SpO2` : 'SpO2: N/A'}</span>
                  </div>
                  <div className="flex items-center gap-1.5">
                    <BatteryCharging className="w-3.5 h-3.5 text-[var(--accent-healthy)]" aria-hidden="true" />
                    <span>{resp.battery != null ? `${resp.battery}%` : 'Bat: N/A'}</span>
                  </div>
                  <div className="flex items-center gap-1.5">
                    <Radio className="w-3.5 h-3.5 text-amber-400" aria-hidden="true" />
                    <span>{resp.rssi != null ? `${resp.rssi} dBm` : 'RSSI: N/A'}</span>
                  </div>
                </div>
              </div>
            );
          })
        )}
      </div>

      {/* Accessible Dispatch / Reassign / Close Modal (z-[60] above TopHUD z-40) */}
      {isModalOpen && selectedIncident && (
        <div
          ref={modalRef}
          role="dialog"
          aria-modal="true"
          aria-labelledby="dispatch-modal-title"
          className="fixed inset-0 z-[60] bg-black/75 backdrop-blur-sm flex items-center justify-center p-4"
        >
          <div className="w-full max-w-md bg-[var(--bg-surface)] border border-[var(--border-tactical)] rounded-lg shadow-2xl overflow-hidden text-[var(--text-main)]">
            <div className="p-3 bg-[var(--bg-void)] border-b border-[var(--border-tactical)] flex items-center justify-between">
              <div className="flex items-center gap-2">
                <Send className="w-4 h-4 text-[var(--accent-blue)]" aria-hidden="true" />
                <h3 id="dispatch-modal-title" className="text-xs font-bold uppercase tracking-wider">
                  {t('dispatch.modal_title')}
                </h3>
              </div>
              <button
                ref={closeBtnRef}
                type="button"
                onClick={onCloseModal}
                aria-label={t('dispatch.close_modal_aria')}
                className="min-h-[44px] min-w-[44px] flex items-center justify-center rounded hover:bg-[var(--bg-panel)]"
              >
                <X className="w-5 h-5" aria-hidden="true" />
              </button>
            </div>

            <form onSubmit={handleDispatch} className="p-4 space-y-4">
              <div className="p-3 rounded bg-[var(--bg-void)] border border-[var(--border-tactical)] space-y-1 text-xs">
                <div className="flex items-center justify-between gap-2">
                  <span className="font-bold text-[var(--accent-sos)]">
                    INCIDENT #{selectedIncident.uuid?.substring(0, 8)}
                  </span>
                  <span className="px-2 py-0.5 rounded bg-[var(--bg-panel)] text-[11px] font-mono">
                    SEV {selectedIncident.severity} // {selectedIncident.emergencyType}
                  </span>
                </div>
                <p className="text-[var(--text-main)]">{formatIncidentMessage(selectedIncident.message)}</p>
              </div>

              {/* Action Mode Tabs */}
              <div className="grid grid-cols-3 gap-1.5">
                <button
                  type="button"
                  onClick={() => setActionMode('assign')}
                  className={`min-h-[44px] rounded border text-xs font-bold ${
                    actionMode === 'assign'
                      ? 'bg-[var(--accent-blue)] text-white border-blue-400'
                      : 'bg-[var(--bg-void)] text-[var(--text-muted)] border-[var(--border-tactical)]'
                  }`}
                >
                  {t('dispatch.tab_assign')}
                </button>
                <button
                  type="button"
                  onClick={() => setActionMode('reassign')}
                  className={`min-h-[44px] rounded border text-xs font-bold flex items-center justify-center gap-1 ${
                    actionMode === 'reassign'
                      ? 'bg-amber-600 text-white border-amber-400'
                      : 'bg-[var(--bg-void)] text-[var(--text-muted)] border-[var(--border-tactical)]'
                  }`}
                >
                  <RefreshCw className="w-3.5 h-3.5" aria-hidden="true" />
                  <span>{t('dispatch.tab_reassign')}</span>
                </button>
                {canClose && (
                  <button
                    type="button"
                    onClick={() => setActionMode('close')}
                    className={`min-h-[44px] rounded border text-xs font-bold ${
                      actionMode === 'close'
                        ? 'bg-emerald-700 text-white border-emerald-400'
                        : 'bg-[var(--bg-void)] text-[var(--text-muted)] border-[var(--border-tactical)]'
                    }`}
                  >
                    {t('dispatch.tab_close')}
                  </button>
                )}
              </div>

              {actionMode !== 'close' && (
                <>
                  <div>
                    <label htmlFor="dispatch-responder-select" className="block text-xs font-semibold text-[var(--text-muted)] uppercase mb-1.5">
                      {t('dispatch.select_responder')}
                    </label>
                    <select
                      id="dispatch-responder-select"
                      data-testid="responder-select"
                      value={selectedResponderId}
                      onChange={(e) => setSelectedResponderId(e.target.value)}
                      required
                      className="w-full min-h-[44px] bg-[var(--bg-void)] border border-[var(--border-tactical)] rounded text-xs px-3 py-2 text-[var(--text-main)]"
                    >
                      <option value="">{t('dispatch.choose_responder_opt')}</option>
                      {responders.map((r) => (
                        <option key={r.id} value={r.id}>
                          {r.callsign || r.name} [{r.availability || r.status || 'UNKNOWN'}]
                        </option>
                      ))}
                    </select>
                  </div>

                  {teams.length > 0 && (
                    <div>
                      <label htmlFor="dispatch-team-select" className="block text-xs font-semibold text-[var(--text-muted)] uppercase mb-1.5">
                        {t('dispatch.assign_team')}
                      </label>
                      <select
                        id="dispatch-team-select"
                        data-testid="team-select"
                        value={selectedTeamId}
                        onChange={(e) => setSelectedTeamId(e.target.value)}
                        className="w-full min-h-[44px] bg-[var(--bg-void)] border border-[var(--border-tactical)] rounded text-xs px-3 py-2 text-[var(--text-main)]"
                      >
                        <option value="">{t('dispatch.individual_unit_opt')}</option>
                        {teams.map((tm) => (
                          <option key={tm.id} value={tm.id}>
                            {tm.callsign} - {tm.name}
                          </option>
                        ))}
                      </select>
                    </div>
                  )}
                </>
              )}

              {(actionMode === 'close' || actionMode === 'reassign') && (
                <div>
                  <label htmlFor="dispatch-notes-input" className="block text-xs font-semibold text-[var(--text-muted)] uppercase mb-1.5">
                    {actionMode === 'close' ? t('dispatch.resolution_notes') : t('dispatch.reassign_reason')}
                  </label>
                  <textarea
                    id="dispatch-notes-input"
                    data-testid="dispatch-notes-input"
                    rows={2}
                    required={actionMode === 'close'}
                    value={notes}
                    onChange={(e) => setNotes(e.target.value)}
                    placeholder={actionMode === 'close' ? t('dispatch.close_placeholder') : t('dispatch.reassign_placeholder')}
                    className="w-full bg-[var(--bg-void)] border border-[var(--border-tactical)] rounded text-xs p-2.5 text-[var(--text-main)]"
                  />
                </div>
              )}

              {dispatchError && (
                <div role="alert" className="p-2.5 bg-red-950/90 border border-red-500 text-red-100 rounded text-xs flex items-center gap-2">
                  <AlertTriangle className="w-4 h-4 shrink-0" aria-hidden="true" />
                  <span>{dispatchError}</span>
                </div>
              )}

              {dispatchSuccess && (
                <div role="status" className="p-2.5 bg-emerald-950/90 border border-emerald-500 text-emerald-100 rounded text-xs flex items-center gap-2">
                  <CheckCircle2 className="w-4 h-4 shrink-0" aria-hidden="true" />
                  <span>{dispatchSuccess}</span>
                </div>
              )}

              <div className="flex items-center justify-end gap-2 pt-2">
                <button
                  type="button"
                  onClick={onCloseModal}
                  className="min-h-[44px] px-4 rounded border border-[var(--border-tactical)] bg-[var(--bg-void)] text-xs font-bold"
                >
                  {t('dispatch.cancel')}
                </button>
                <button
                  data-testid="confirm-dispatch-btn"
                  type="submit"
                  disabled={isDispatching || (actionMode !== 'close' && !selectedResponderId)}
                  className={`min-h-[44px] px-4 rounded text-xs font-bold flex items-center gap-1.5 ${
                    isDispatching || (actionMode !== 'close' && !selectedResponderId)
                      ? 'bg-[var(--bg-panel)] text-[var(--text-dim)] cursor-not-allowed'
                      : actionMode === 'close'
                      ? 'bg-emerald-700 hover:bg-emerald-600 text-white'
                      : 'bg-[var(--accent-blue)] hover:opacity-95 text-white'
                  }`}
                >
                  <Send className="w-3.5 h-3.5" aria-hidden="true" />
                  <span>
                    {isDispatching
                      ? t('dispatch.committing')
                      : actionMode === 'close'
                      ? t('dispatch.close_incident_btn')
                      : actionMode === 'reassign'
                      ? t('dispatch.confirm_reassign_btn')
                      : t('dispatch.confirm_dispatch_btn')}
                  </span>
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </aside>
  );
}
