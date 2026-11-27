import React, { useState } from 'react';
import {
  AlertOctagon,
  AlertTriangle,
  CheckCircle2,
  Clock,
  Navigation,
  Radio,
  Send,
  ShieldAlert,
  ShieldCheck,
  X,
  XCircle,
} from 'lucide-react';
import { transitionV1Incident } from '../api';

function formatTimestamp(raw) {
  if (!raw) return 'Time unknown';
  const num = Number(raw);
  if (Number.isFinite(num)) {
    const ms = num < 1e12 ? num * 1000 : num;
    return new Date(ms).toLocaleString();
  }
  const d = new Date(raw);
  return Number.isNaN(d.getTime()) ? String(raw) : d.toLocaleString();
}

export default function IncidentInspector({
  incident,
  token,
  onClose,
  onOpenDispatch,
  onTransitioned,
}) {
  const [busyStatus, setBusyStatus] = useState('');
  const [notes, setNotes] = useState('');
  const [err, setErr] = useState('');

  if (!incident) return null;

  const id = incident.id || incident.uuid || incident.packet_id || incident.packetId;
  const sev = Number(incident.severity ?? incident.priority_score ?? 5);
  const status = (incident.status || 'REPORTED').toUpperCase();
  const hops = incident.hop_count ?? incident.hopCount ?? 0;
  const sender = incident.reporter_name || incident.senderName || incident.sender_id || incident.senderId || 'Unknown sender';
  const senderId = incident.sender_id || incident.senderId || incident.reporter_contact || '';
  const lat = incident.latitude ?? incident.lat;
  const lng = incident.longitude ?? incident.lng;
  const hasGps =
    lat !== null &&
    lat !== undefined &&
    lng !== null &&
    lng !== undefined &&
    Number.isFinite(Number(lat)) &&
    Number.isFinite(Number(lng)) &&
    (Number(lat) !== 0 || Number(lng) !== 0);

  const handleTransition = async (targetStatus) => {
    if (!id || !token) return;
    setBusyStatus(targetStatus);
    setErr('');
    try {
      const updated = await transitionV1Incident(token, id, targetStatus, notes.trim());
      setNotes('');
      onTransitioned?.(updated);
    } catch (e) {
      setErr(e.message || `Failed to transition incident to ${targetStatus}`);
    } finally {
      setBusyStatus('');
    }
  };

  const canTriage = status === 'REPORTED' || status === 'OPEN' || status === 'PENDING' || status === 'ACTIVE';
  const canResolve = status === 'ON_SCENE' || status === 'DISPATCHED';
  const canCancel = status !== 'CANCELLED' && status !== 'RESOLVED' && status !== 'CLOSED';

  return (
    <aside
      aria-label="Incident Detail Inspector"
      data-testid="incident-inspector"
      className="fixed inset-y-0 right-0 z-[1100] w-full max-w-md bg-[#111827] border-l border-[#475569] shadow-2xl flex flex-col"
    >
      <div className="px-4 py-3 bg-[#0f172a] border-b border-[#334155] flex items-center justify-between gap-2">
        <div className="flex items-center gap-2 min-w-0">
          <AlertOctagon className="w-4 h-4 text-[#f87171] shrink-0" aria-hidden="true" />
          <div className="min-w-0">
            <h2 className="text-xs font-bold uppercase tracking-wider text-[#f8fafc] truncate">
              INCIDENT INSPECTOR // #{id}
            </h2>
            <p className="text-[11px] font-mono text-[#cbd5e1]">
              P{sev} · {status} {incident.ack_status ? `(ACK: ${incident.ack_status})` : ''}
            </p>
          </div>
        </div>
        <button
          type="button"
          aria-label="Close incident inspector"
          onClick={onClose}
          className="min-w-[44px] min-h-[44px] flex items-center justify-center bg-[#1e293b] hover:bg-[#334155] text-[#f8fafc] border border-[#475569] rounded"
        >
          <X className="w-4 h-4" aria-hidden="true" />
        </button>
      </div>

      <div className="flex-1 overflow-y-auto p-4 space-y-4 text-xs">
        {incident.suspected_flood && (
          <div className="p-2.5 bg-[#451a03] border border-[#d97706] rounded text-[#fde68a] flex items-center gap-2 font-semibold">
            <AlertTriangle className="w-4 h-4 shrink-0" aria-hidden="true" />
            <span>Suspected flood burst (&gt;10 SOS/60s from sender). Preserved for commander review.</span>
          </div>
        )}

        <div className="p-3 bg-[#0f172a] border border-[#334155] rounded space-y-2">
          <h3 className="text-sm font-bold text-[#f8fafc]">
            {incident.title || incident.incident_type || 'Mesh Emergency SOS'}
          </h3>
          <p className="text-[#e2e8f0] whitespace-pre-wrap break-words">
            {incident.description || incident.message || 'No incident description provided.'}
          </p>
        </div>

        <dl className="grid grid-cols-2 gap-2 bg-[#0f172a] border border-[#334155] rounded p-3 font-mono text-[11px]">
          <div>
            <dt className="text-[#94a3b8] uppercase">Sender</dt>
            <dd className="text-[#f8fafc] font-semibold truncate" title={senderId || sender}>
              {sender}
            </dd>
          </div>
          <div>
            <dt className="text-[#94a3b8] uppercase">Mesh Hops</dt>
            <dd className="text-[#f8fafc] font-semibold flex items-center gap-1">
              <Radio className="w-3 h-3 text-[#38bdf8]" aria-hidden="true" />
              <span>{Number(hops) === 0 ? 'DIRECT RF (0 hops)' : `${hops} hop(s)`}</span>
            </dd>
          </div>
          <div>
            <dt className="text-[#94a3b8] uppercase">GPS Fix</dt>
            <dd className="text-[#f8fafc] font-semibold flex items-center gap-1">
              <Navigation className="w-3 h-3 text-[#38bdf8]" aria-hidden="true" />
              <span>
                {hasGps ? `${Number(lat).toFixed(5)}, ${Number(lng).toFixed(5)}` : 'AWAITING GPS FIX'}
              </span>
            </dd>
          </div>
          <div>
            <dt className="text-[#94a3b8] uppercase">Signature</dt>
            <dd className="text-[#f8fafc] font-semibold flex items-center gap-1">
              {incident.signature_status === 'VERIFIED' ? (
                <ShieldCheck className="w-3 h-3 text-[#34d399]" aria-hidden="true" />
              ) : (
                <ShieldAlert className="w-3 h-3 text-[#fbbf24]" aria-hidden="true" />
              )}
              <span>{incident.signature_status || 'UNVERIFIED'}</span>
            </dd>
          </div>
          <div className="col-span-2">
            <dt className="text-[#94a3b8] uppercase">Reported At</dt>
            <dd className="text-[#e2e8f0] flex items-center gap-1">
              <Clock className="w-3 h-3 text-[#94a3b8]" aria-hidden="true" />
              <span>{formatTimestamp(incident.created_at || incident.timestamp)}</span>
            </dd>
          </div>
        </dl>

        <div>
          <label
            htmlFor="inspector-transition-note"
            className="block text-[11px] font-bold uppercase text-[#cbd5e1] mb-1"
          >
            Command Transition Note
          </label>
          <input
            id="inspector-transition-note"
            type="text"
            value={notes}
            onChange={(e) => setNotes(e.target.value)}
            placeholder="Dispatch / triage verification note..."
            className="w-full min-h-[44px] bg-[#0f172a] border border-[#475569] rounded px-3 text-xs text-[#f8fafc]"
          />
        </div>

        {err && (
          <div role="alert" className="p-2.5 bg-[#450a0a] border border-[#dc2626] rounded text-[#fecaca]">
            {err}
          </div>
        )}

        <div className="grid grid-cols-1 gap-2">
          {onOpenDispatch && (
            <button
              type="button"
              onClick={() => onOpenDispatch(incident)}
              className="w-full min-h-[44px] px-3 py-2 bg-[#0284c7] hover:bg-[#0369a1] text-[#ffffff] border border-[#38bdf8] rounded font-bold flex items-center justify-center gap-2"
            >
              <Send className="w-4 h-4" aria-hidden="true" />
              <span>ASSIGN RESPONDER / DISPATCH</span>
            </button>
          )}
          {canTriage && (
            <button
              type="button"
              disabled={Boolean(busyStatus)}
              onClick={() => handleTransition('TRIAGED')}
              className="w-full min-h-[44px] px-3 py-2 bg-[#047857] hover:bg-[#059669] disabled:opacity-50 text-[#ffffff] border border-[#34d399] rounded font-bold flex items-center justify-center gap-2"
            >
              <CheckCircle2 className="w-4 h-4" aria-hidden="true" />
              <span>{busyStatus === 'TRIAGED' ? 'ACKNOWLEDGING...' : 'ACKNOWLEDGE SOS (TRIAGED)'}</span>
            </button>
          )}
          {canResolve && (
            <button
              type="button"
              disabled={Boolean(busyStatus)}
              onClick={() => handleTransition('RESOLVED')}
              className="w-full min-h-[44px] px-3 py-2 bg-[#047857] hover:bg-[#059669] disabled:opacity-50 text-[#ffffff] border border-[#34d399] rounded font-bold flex items-center justify-center gap-2"
            >
              <CheckCircle2 className="w-4 h-4" aria-hidden="true" />
              <span>{busyStatus === 'RESOLVED' ? 'RESOLVING...' : 'MARK RESOLVED'}</span>
            </button>
          )}
          {canCancel && (
            <button
              type="button"
              disabled={Boolean(busyStatus)}
              onClick={() => handleTransition('CANCELLED')}
              className="w-full min-h-[44px] px-3 py-2 bg-[#7f1d1d] hover:bg-[#991b1b] disabled:opacity-50 text-[#ffffff] border border-[#dc2626] rounded font-bold flex items-center justify-center gap-2"
            >
              <XCircle className="w-4 h-4" aria-hidden="true" />
              <span>{busyStatus === 'CANCELLED' ? 'CANCELLING...' : 'CANCEL INCIDENT'}</span>
            </button>
          )}
        </div>
      </div>
    </aside>
  );
}
