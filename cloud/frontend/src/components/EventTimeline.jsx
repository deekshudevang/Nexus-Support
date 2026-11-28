import React, { useState } from 'react';
import { Activity, RefreshCw, ChevronUp, ChevronDown, Clock, ShieldCheck } from 'lucide-react';

function summarizePayload(payload) {
  if (!payload || typeof payload !== 'object') return 'Event recorded';
  const parts = [];
  if (payload.emergencyType) parts.push(payload.emergencyType);
  if (payload.originChannel) parts.push(payload.originChannel);
  if (payload.from_status && payload.to_status) parts.push(`${payload.from_status} -> ${payload.to_status}`);
  else if (payload.status) parts.push(payload.status);
  if (payload.callsign) parts.push(`Unit ${payload.callsign}`);
  if (payload.notes) parts.push(payload.notes);
  if (payload.reason) parts.push(payload.reason);
  return parts.length > 0 ? parts.join(' | ') : `${Object.keys(payload).join(', ')}`;
}

export default function EventTimeline({ streamEvents = [], lastSeq = 0, onTriggerReplay }) {
  const [isExpanded, setIsExpanded] = useState(false);

  const formatTime = (ts) => {
    if (!ts) return '00:00:00';
    const d = new Date(ts * 1000);
    return d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' });
  };

  return (
    <div className="bg-[var(--bg-void)] border-t border-[var(--border-tactical)] flex flex-col shrink-0 z-20">
      <div className="px-3 py-1 bg-[var(--bg-surface)] flex items-center justify-between gap-2">
        <button
          type="button"
          data-testid="timeline-toggle-btn"
          aria-expanded={isExpanded}
          onClick={() => setIsExpanded(!isExpanded)}
          className="min-h-[44px] flex-1 flex items-center gap-2 text-left text-xs font-bold text-[var(--text-main)]"
        >
          <Activity className="w-4 h-4 text-[var(--accent-cyan)] shrink-0" aria-hidden="true" />
          <span className="font-mono uppercase tracking-wider truncate">
            REAL-TIME STREAM AUDIT TIMELINE
          </span>
          <span className="px-2 py-0.5 bg-[var(--bg-panel)] text-[var(--accent-cyan)] border border-[var(--border-tactical)] rounded text-[11px] font-mono shrink-0">
            SEQ #{lastSeq}
          </span>
          {isExpanded ? <ChevronDown className="w-4 h-4 ml-auto" /> : <ChevronUp className="w-4 h-4 ml-auto" />}
        </button>

        {streamEvents.length > 0 && (
          <span className="hidden sm:inline-flex items-center gap-1 text-[11px] text-[var(--accent-healthy)] font-mono">
            <ShieldCheck className="w-3.5 h-3.5" aria-hidden="true" />
            <span>{streamEvents.length} BUFFERED</span>
          </span>
        )}
      </div>

      {isExpanded && (
        <div className="h-52 overflow-y-auto bg-[var(--bg-void)] border-t border-[var(--border-tactical)] p-2.5 space-y-1.5">
          <div className="flex items-center justify-between gap-2 pb-1.5 mb-1 border-b border-[var(--border-tactical)]">
            <span className="text-[11px] text-[var(--text-muted)] font-mono">
              REPLAY FROM STREAM_SEQ: {lastSeq}
            </span>
            <button
              type="button"
              onClick={onTriggerReplay}
              className="min-h-[44px] px-3 py-1 bg-[var(--bg-panel)] hover:bg-[var(--bg-panel-hover)] text-[var(--accent-cyan)] border border-[var(--border-tactical)] rounded text-xs font-bold flex items-center gap-1.5"
            >
              <RefreshCw className="w-3.5 h-3.5" aria-hidden="true" />
              <span>TRIGGER REPLAY</span>
            </button>
          </div>

          {streamEvents.length === 0 ? (
            <div className="text-center py-6 text-xs text-[var(--text-dim)] font-mono">
              No stream domain events captured in current session.
            </div>
          ) : (
            streamEvents.slice(0, 50).map((ev, idx) => (
              <div
                key={`${ev.stream_seq}-${ev.event_id || idx}`}
                className="flex items-start justify-between gap-3 p-2 bg-[var(--bg-surface)] border border-[var(--border-tactical)] rounded text-xs"
              >
                <div className="flex items-start gap-2.5 min-w-0">
                  <span className="font-mono text-[11px] text-[var(--accent-cyan)] font-bold shrink-0">
                    #{ev.stream_seq}
                  </span>
                  <div className="min-w-0">
                    <div className="flex items-center gap-1.5 flex-wrap">
                      <span className="font-bold text-[var(--text-main)] uppercase">
                        {ev.event_type || ev.type}
                      </span>
                      <span className="text-[var(--text-dim)] font-mono">
                        [{ev.aggregate_type}:{(ev.aggregate_id || '').substring(0, 12)}]
                      </span>
                    </div>
                    <p className="text-[11px] text-[var(--text-muted)] truncate mt-0.5">
                      {summarizePayload(ev.payload)}
                    </p>
                  </div>
                </div>
                <div className="flex items-center gap-1 text-[11px] text-[var(--text-dim)] font-mono shrink-0">
                  <Clock className="w-3 h-3" aria-hidden="true" />
                  <span>{formatTime(ev.occurred_at)}</span>
                </div>
              </div>
            ))
          )}
        </div>
      )}
    </div>
  );
}
