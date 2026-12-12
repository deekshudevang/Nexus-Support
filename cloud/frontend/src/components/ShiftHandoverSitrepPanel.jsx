import React, { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ClipboardList, Download, Printer, RefreshCw, ShieldAlert } from 'lucide-react';
import * as api from '../api';
import { formatIncidentMessage } from '../utils/payloadFormatter';
import '../i18n';

function formatUtc(ts) {
  if (!ts) return 'N/A';
  const ms = ts < 1e12 ? ts * 1000 : ts;
  return new Date(ms).toISOString().replace('T', ' ').slice(0, 19) + ' UTC';
}

export function buildSitrepMarkdown({ incidents = [], responders = [], adminHealth = null, handovers = [], actor = null }) {
  const nowUtc = new Date().toISOString().replace('T', ' ').slice(0, 19) + ' UTC';
  const active = incidents.filter((i) => !['RESOLVED', 'CLOSED', 'CANCELLED'].includes((i.status || '').toUpperCase()));
  const critical = active.filter((i) => (Number(i.severity) || 0) >= 8);
  const availResp = responders.filter((r) => (r.availability || '').toUpperCase() === 'AVAILABLE');
  const latest = handovers[0];

  const lines = [
    '# NEXUS SUPPORT — TACTICAL SITREP',
    `Generated: ${nowUtc}`,
    `Operator: ${actor?.username || 'commander'} (${(actor?.role || 'commander').toUpperCase()})`,
    '',
    '## Operational Summary',
    `- Open / Active Incidents: ${active.length} (Critical Sev >= 8: ${critical.length}, Total Logged: ${incidents.length})`,
    `- Field Responders Available: ${availResp.length} / ${responders.length}`,
    `- Backend Health: ${adminHealth?.backend_status || 'unknown'} | DB: ${adminHealth?.database_status || 'unknown'}`,
    '',
    '## Priority Active Incidents',
    ...(active.slice(0, 10).length
      ? active.slice(0, 10).map(
          (i) =>
            `- [${i.emergencyType || 'SOS'} SEV ${i.severity ?? '?'}] ${i.senderName || i.senderId || i.uuid} — ${formatIncidentMessage(i.message)} (${i.status || 'REPORTED'})`
        )
      : ['- No active incidents']),
    '',
    '## Latest Shift Handover Note',
    ...(latest
      ? [
          `- Shift: ${latest.shift_label} by ${latest.author_username} (${formatUtc(latest.created_at)})`,
          `- Summary: ${latest.summary}`,
          ...(latest.critical_notes ? [`- Critical Watch Items: ${latest.critical_notes}`] : []),
        ]
      : ['- No handover briefings logged yet']),
  ];
  return lines.join('\n');
}

/** @param {Record<string, any>} props */
export default function ShiftHandoverSitrepPanel({
  token,
  incidents = [],
  responders = [],
  adminHealth = null,
  actor = null,
}) {
  const { t } = useTranslation();
  const [handovers, setHandovers] = useState([]);
  const [shiftLabel, setShiftLabel] = useState('Day->Night Shift');
  const [summary, setSummary] = useState('');
  const [criticalNotes, setCriticalNotes] = useState('');
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [errorMsg, setErrorMsg] = useState(null);
  const [successMsg, setSuccessMsg] = useState(null);

  const perms = new Set(actor?.permissions || []);
  const role = (actor?.role || 'commander').toLowerCase();
  const canSubmit = !actor || perms.has('incident:triage') || role === 'admin' || role === 'commander' || role === 'dispatcher';

  const loadHandovers = useCallback(async () => {
    if (!token || typeof api.fetchShiftHandovers !== 'function') return;
    setLoading(true);
    setErrorMsg(null);
    try {
      const rows = await api.fetchShiftHandovers(token, 50);
      setHandovers(Array.isArray(rows) ? rows : []);
    } catch (err) {
      setErrorMsg(err.message || 'Failed to load shift handover logbook');
    } finally {
      setLoading(false);
    }
  }, [token]);

  useEffect(() => {
    loadHandovers();
  }, [loadHandovers]);

  const handleSubmit = async (e) => {
    e.preventDefault();
    if (!shiftLabel.trim() || !summary.trim() || typeof api.createShiftHandover !== 'function') return;
    setSaving(true);
    setErrorMsg(null);
    setSuccessMsg(null);
    try {
      await api.createShiftHandover(token, {
        shift_label: shiftLabel.trim(),
        summary: summary.trim(),
        critical_notes: criticalNotes.trim() || null,
      });
      setSummary('');
      setCriticalNotes('');
      setSuccessMsg('Shift handover briefing archived cleanly.');
      await loadHandovers();
    } catch (err) {
      setErrorMsg(err.message || 'Failed to save handover entry');
    } finally {
      setSaving(false);
    }
  };

  const handleDownloadSitrep = () => {
    const md = buildSitrepMarkdown({ incidents, responders, adminHealth, handovers, actor });
    const blob = new Blob([md], { type: 'text/markdown;charset=utf-8;' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `nexus-support-sitrep-${new Date().toISOString().slice(0, 10)}.md`;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    URL.revokeObjectURL(url);
  };

  const activeIncidents = incidents.filter((i) => !['RESOLVED', 'CLOSED', 'CANCELLED'].includes((i.status || '').toUpperCase()));
  const criticalIncidents = activeIncidents.filter((i) => (Number(i.severity) || 0) >= 8);

  return (
    <section
      data-testid="shift-handover-panel"
      className="flex-1 h-full overflow-y-auto bg-[var(--bg-void)] p-4 space-y-4"
    >
      <div className="no-print flex items-center justify-between gap-3 flex-wrap border-b border-[var(--border-tactical)] pb-3">
        <div>
          <h2 className="text-sm font-bold uppercase tracking-wider text-[var(--text-main)] flex items-center gap-2">
            <ClipboardList className="w-4 h-4 text-[var(--accent-cyan)]" aria-hidden="true" />
            <span>{t('handover.title')}</span>
          </h2>
          <p className="text-xs text-[var(--text-muted)]">
            {t('handover.subtitle')}
          </p>
        </div>

        <div className="flex items-center gap-2 flex-wrap">
          <button
            type="button"
            data-testid="print-sitrep-btn"
            onClick={() => window.print()}
            className="min-h-[44px] px-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] hover:bg-[var(--bg-panel)] text-xs font-bold flex items-center gap-1.5"
          >
            <Printer className="w-3.5 h-3.5" aria-hidden="true" />
            <span>{t('handover.print_btn')}</span>
          </button>
          <button
            type="button"
            data-testid="download-sitrep-btn"
            onClick={handleDownloadSitrep}
            className="min-h-[44px] px-3 rounded bg-[var(--accent-blue)] text-white text-xs font-bold flex items-center gap-1.5"
          >
            <Download className="w-3.5 h-3.5" aria-hidden="true" />
            <span>{t('handover.export_btn')}</span>
          </button>
          <button
            type="button"
            onClick={loadHandovers}
            aria-label="Refresh shift handover entries"
            className="min-h-[44px] min-w-[44px] rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] flex items-center justify-center"
          >
            <RefreshCw className={`w-4 h-4 ${loading ? 'animate-spin' : ''}`} aria-hidden="true" />
          </button>
        </div>
      </div>

      {errorMsg && (
        <div role="alert" className="no-print p-3 rounded border border-red-500 bg-red-950/60 text-red-100 text-xs font-semibold">
          {errorMsg}
        </div>
      )}
      {successMsg && (
        <div role="status" className="no-print p-3 rounded border border-emerald-500 bg-emerald-950/60 text-emerald-100 text-xs font-semibold">
          {successMsg}
        </div>
      )}

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
        {/* Handover Form & History */}
        <div className="no-print space-y-3">
          {canSubmit && (
            <form
              onSubmit={handleSubmit}
              className="p-4 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] space-y-3"
            >
              <h3 className="text-xs font-bold uppercase text-[var(--accent-cyan)]">{t('handover.form_title')}</h3>
              <div>
                <label htmlFor="handover-shift-label" className="block text-[11px] font-semibold text-[var(--text-muted)] mb-1">
                  {t('handover.shift_label')}
                </label>
                <input
                  id="handover-shift-label"
                  data-testid="handover-shift-input"
                  type="text"
                  required
                  value={shiftLabel}
                  onChange={(e) => setShiftLabel(e.target.value)}
                  className="w-full min-h-[44px] px-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-void)] text-xs text-[var(--text-main)]"
                />
              </div>
              <div>
                <label htmlFor="handover-summary" className="block text-[11px] font-semibold text-[var(--text-muted)] mb-1">
                  {t('handover.summary_label')}
                </label>
                <textarea
                  id="handover-summary"
                  data-testid="handover-summary-input"
                  rows={3}
                  required
                  placeholder="Ongoing incidents, radio status, pending dispatches..."
                  value={summary}
                  onChange={(e) => setSummary(e.target.value)}
                  className="w-full p-2.5 rounded border border-[var(--border-tactical)] bg-[var(--bg-void)] text-xs text-[var(--text-main)]"
                />
              </div>
              <div>
                <label htmlFor="handover-critical-notes" className="block text-[11px] font-semibold text-[var(--text-muted)] mb-1">
                  {t('handover.critical_notes_label')}
                </label>
                <textarea
                  id="handover-critical-notes"
                  rows={2}
                  placeholder="Low-battery relays, hazard sectors, stalled responders..."
                  value={criticalNotes}
                  onChange={(e) => setCriticalNotes(e.target.value)}
                  className="w-full p-2.5 rounded border border-[var(--border-tactical)] bg-[var(--bg-void)] text-xs text-[var(--text-main)]"
                />
              </div>
              <button
                type="submit"
                data-testid="submit-handover-btn"
                disabled={saving}
                className="min-h-[44px] px-4 rounded bg-[var(--accent-blue)] text-white text-xs font-bold disabled:opacity-60"
              >
                {saving ? t('handover.saving') : t('handover.submit_btn')}
              </button>
            </form>
          )}

          <div className="p-4 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] space-y-2.5">
            <h3 className="text-xs font-bold uppercase text-[var(--text-main)]">
              {t('handover.recorded_title', { count: handovers.length })}
            </h3>
            {handovers.length === 0 ? (
              <p className="text-xs text-[var(--text-dim)]">{t('handover.no_entries')}</p>
            ) : (
              <div className="space-y-2">
                {handovers.map((h) => (
                  <article
                    key={h.id}
                    data-testid={`handover-entry-${h.id}`}
                    className="p-3 rounded border border-[var(--border-tactical)] bg-[var(--bg-void)] space-y-1 text-xs"
                  >
                    <div className="flex items-center justify-between gap-2 flex-wrap">
                      <span className="font-bold text-[var(--accent-cyan)]">{h.shift_label}</span>
                      <span className="font-mono text-[11px] text-[var(--text-dim)]">{formatUtc(h.created_at)}</span>
                    </div>
                    <p className="text-[var(--text-main)]">{h.summary}</p>
                    {h.critical_notes && (
                      <p className="text-amber-300 font-medium">Watch: {h.critical_notes}</p>
                    )}
                    <div className="text-[11px] font-mono text-[var(--text-muted)]">
                      By {h.author_username} • Open Incidents: {h.open_incidents_count} • Responders: {h.active_responders_count}
                    </div>
                  </article>
                ))}
              </div>
            )}
          </div>
        </div>

        {/* Printable SITREP Document */}
        <article
          data-testid="sitrep-preview"
          className="sitrep-print-sheet p-4 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] space-y-3 text-xs"
        >
          <div className="flex items-center justify-between border-b border-[var(--border-tactical)] pb-2">
            <div className="flex items-center gap-2">
              <ShieldAlert className="w-4 h-4 text-[var(--accent-sos)]" aria-hidden="true" />
              <h3 className="text-sm font-extrabold uppercase tracking-wide">{t('handover.sitrep_heading')}</h3>
            </div>
            <span className="font-mono text-[11px]">GENERATED: {new Date().toISOString().slice(0, 16)}Z</span>
          </div>

          <div className="grid grid-cols-3 gap-2 font-mono">
            <div className="p-2 rounded border border-[var(--border-tactical)] bg-[var(--bg-void)]">
              <div className="text-[10px] text-[var(--text-dim)]">{t('handover.active_incidents_card')}</div>
              <div className="text-base font-bold">{activeIncidents.length}</div>
            </div>
            <div className="p-2 rounded border border-[var(--border-tactical)] bg-[var(--bg-void)]">
              <div className="text-[10px] text-[var(--text-dim)]">{t('handover.critical_card')}</div>
              <div className="text-base font-bold text-[var(--accent-sos)]">{criticalIncidents.length}</div>
            </div>
            <div className="p-2 rounded border border-[var(--border-tactical)] bg-[var(--bg-void)]">
              <div className="text-[10px] text-[var(--text-dim)]">{t('handover.field_units_card')}</div>
              <div className="text-base font-bold">{responders.length}</div>
            </div>
          </div>

          <div className="space-y-1">
            <h4 className="font-bold uppercase text-[11px] text-[var(--accent-cyan)]">{t('handover.snapshot_title')}</h4>
            {activeIncidents.length === 0 ? (
              <p className="text-[var(--text-dim)]">{t('handover.all_resolved')}</p>
            ) : (
              <ul className="space-y-1 list-disc pl-4">
                {activeIncidents.slice(0, 8).map((inc) => (
                  <li key={inc.uuid}>
                    <span className="font-mono font-bold">[{inc.emergencyType || 'SOS'} / SEV {inc.severity}]</span>{' '}
                    {inc.senderName || inc.senderId}: {formatIncidentMessage(inc.message)} ({inc.status || 'REPORTED'})
                  </li>
                ))}
              </ul>
            )}
          </div>

          {handovers[0] && (
            <div className="p-2.5 rounded border border-[var(--border-tactical)] bg-[var(--bg-void)] space-y-1">
              <div className="font-bold text-[11px] uppercase">Latest Handover ({handovers[0].shift_label})</div>
              <p>{handovers[0].summary}</p>
            </div>
          )}
        </article>
      </div>
    </section>
  );
}
