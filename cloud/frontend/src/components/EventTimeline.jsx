import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Activity,
  AlertTriangle,
  ChevronDown,
  ChevronUp,
  Download,
  Maximize2,
  Pin,
  PinOff,
  Radio,
  RotateCcw,
  Send,
} from 'lucide-react';
import { fetchV1Replay } from '../api';

const ROW_STRIDE = 44;
const DEFAULT_VIEWPORT_HEIGHT = 240;
const OVERSCAN = 4;
const STORAGE_KEY = 'meshlink_timeline_height';

export function formatEventTime(raw) {
  if (!raw) return '--:--:--';
  const num = Number(raw);
  const ms = Number.isFinite(num) ? (num < 1e12 ? num * 1000 : num) : raw;
  const d = new Date(ms);
  return Number.isNaN(d.getTime()) ? '--:--:--' : d.toLocaleTimeString();
}

export function formatEventSummary(ev) {
  if (!ev) return 'Mesh event';
  if (ev.summary) return ev.summary;
  const p = ev.payload || ev.packet || ev.data || ev;
  const evType = (ev.event_type || ev.type || '').toUpperCase();
  if (evType.includes('CANCEL')) {
    return `SOS Cancelled by sender (${p.senderName || p.senderId || ev.actor_id || 'sender'}) — #${p.uuid || ev.aggregate_id || ''}`;
  }
  if (evType.includes('SOS')) {
    const sev = p.severity ? `P${p.severity} ` : '';
    const kind = p.emergencyType || p.category || 'SOS';
    const sender = p.senderName || p.senderId || 'Unknown';
    const hops = p.hopCount ?? p.hop_count;
    const hopTxt = hops !== undefined && hops !== null ? ` · ${hops} hop(s)` : '';
    return `${sev}${kind} from ${sender}${hopTxt}: ${p.message || 'Distress signal'}`;
  }
  if (evType.includes('STATUS') || p.to_status) {
    return `Incident #${p.id || ev.aggregate_id || ''} transitioned ${p.from_status ? `${p.from_status} -> ` : ''}${p.to_status || ''}`;
  }
  if (evType.includes('ASSIGN')) {
    return `Unit ${p.responder_id || ''} -> Incident #${p.incident_id || ev.aggregate_id || ''} (${p.status || 'ASSIGNED'})`;
  }
  return ev.message || p.message || ev.reason || evType || 'Mesh system event';
}

function getInitialMode() {
  try {
    const saved = localStorage.getItem(STORAGE_KEY);
    if (saved === 'COLLAPSED' || saved === 'HALF' || saved === 'FULL') {
      return saved;
    }
  } catch {
    // Ignore storage unavailability
  }
  return 'COLLAPSED';
}

export default function EventTimeline({
  events = [],
  token = '',
  onReplayLoaded,
}) {
  const [heightMode, setHeightMode] = useState(getInitialMode);
  const [filterType, setFilterType] = useState('ALL');
  const [pinnedOnly, setPinnedOnly] = useState(false);
  const [pinnedIds, setPinnedIds] = useState(() => new Set());
  const [expandedJsonId, setExpandedJsonId] = useState(null);
  const [sinceSeq, setSinceSeq] = useState(0);
  const [isReplaying, setIsReplaying] = useState(false);
  const [scrollTop, setScrollTop] = useState(0);
  const [viewportHeight, setViewportHeight] = useState(DEFAULT_VIEWPORT_HEIGHT);

  const viewportRef = useRef(null);

  const setAndPersistMode = (mode) => {
    setHeightMode(mode);
    try {
      localStorage.setItem(STORAGE_KEY, mode);
    } catch {
      // Ignore storage errors
    }
  };

  useEffect(() => {
    const el = viewportRef.current;
    if (!el || heightMode === 'COLLAPSED') return undefined;
    const measure = () => {
      if (el.clientHeight > 0) setViewportHeight(el.clientHeight);
    };
    measure();
    if (typeof ResizeObserver !== 'undefined') {
      const obs = new ResizeObserver(measure);
      obs.observe(el);
      return () => obs.disconnect();
    }
    return undefined;
  }, [heightMode]);

  const displayEvents = useMemo(() => {
    return events.filter((ev, idx) => {
      const id = String(ev.id || ev.seq || ev.stream_seq || ev.timestamp || idx);
      if (pinnedOnly && !pinnedIds.has(id)) return false;
      if (filterType === 'ALL') return true;
      const evType = (ev.event_type || ev.type || '').toUpperCase();
      if (filterType === 'SOS') return evType.includes('INCIDENT') || evType.includes('SOS');
      if (filterType === 'ASSIGNMENT') return evType.includes('ASSIGN') || evType.includes('DISPATCH');
      if (filterType === 'MESH') return evType.includes('NODE') || evType.includes('MESH') || evType.includes('TELEMETRY');
      return true;
    });
  }, [events, filterType, pinnedOnly, pinnedIds]);

  const togglePin = (id) => {
    const strId = String(id);
    setPinnedIds((prev) => {
      const next = new Set(prev);
      if (next.has(strId)) next.delete(strId);
      else next.add(strId);
      return next;
    });
  };

  const handleReplay = async () => {
    if (!token) return;
    setIsReplaying(true);
    try {
      const data = await fetchV1Replay(token, Number(sinceSeq) || 0, 100);
      const list = Array.isArray(data) ? data : data?.events || [];
      onReplayLoaded?.(list);
    } catch {
      // Ignored if offline
    } finally {
      setIsReplaying(false);
    }
  };

  const handleExport = (format) => {
    try {
      const content =
        format === 'json'
          ? JSON.stringify(displayEvents, null, 2)
          : [
              'timestamp,event_type,summary',
              ...displayEvents.map((e) =>
                `"${e.timestamp || e.created_at || ''}","${e.event_type || e.type || ''}","${String(
                  e.summary || e.message || ''
                ).replace(/"/g, '""')}"`
              ),
            ].join('\n');
      const blob = new Blob([content], {
        type: format === 'json' ? 'application/json' : 'text/csv',
      });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `meshlink-events.${format}`;
      a.click();
      URL.revokeObjectURL(url);
    } catch {
      // Safe fallback in environments without URL.createObjectURL
    }
  };

  const totalHeight = displayEvents.length * ROW_STRIDE;
  const effHeight = viewportHeight > 0 ? viewportHeight : DEFAULT_VIEWPORT_HEIGHT;
  const startIdx = Math.max(0, Math.floor(scrollTop / ROW_STRIDE) - OVERSCAN);
  const endIdx = Math.min(
    displayEvents.length,
    Math.ceil((scrollTop + effHeight) / ROW_STRIDE) + OVERSCAN
  );
  const visibleEvents = displayEvents.slice(startIdx, endIdx);

  const containerHeightClass =
    heightMode === 'FULL'
      ? 'h-[75vh]'
      : heightMode === 'HALF'
      ? 'h-[40vh]'
      : 'h-auto';

  return (
    <section
      aria-label="Real-Time Stream Audit Timeline"
      data-testid="event-timeline"
      className={`bg-[#111827] border-t border-[#334155] flex flex-col shrink-0 transition-all ${containerHeightClass}`}
    >
      {/* Header Bar */}
      <div className="px-3 py-1 bg-[#0f172a] border-b border-[#334155] flex flex-wrap items-center justify-between gap-2 shrink-0 min-h-[48px]">
        <button
          type="button"
          onClick={() =>
            setAndPersistMode(heightMode === 'COLLAPSED' ? 'HALF' : 'COLLAPSED')
          }
          className="min-h-[44px] flex items-center gap-2 text-left bg-transparent border-0 px-1"
        >
          <Activity className="w-4 h-4 text-[#38bdf8]" aria-hidden="true" />
          <span className="text-xs font-bold uppercase tracking-wider text-[#f8fafc]">
            REAL-TIME STREAM AUDIT TIMELINE
          </span>
          <span className="px-1.5 py-0.5 text-[11px] font-mono font-bold bg-[#1e293b] border border-[#475569] rounded text-[#e2e8f0]">
            {displayEvents.length}
          </span>
        </button>

        <div className="flex flex-wrap items-center gap-1.5">
          {heightMode !== 'COLLAPSED' && (
            <>
              {['ALL', 'SOS', 'ASSIGNMENT', 'MESH'].map((f) => (
                <button
                  key={f}
                  type="button"
                  onClick={() => setFilterType(f)}
                  className={`min-h-[44px] px-2.5 text-[11px] font-bold rounded border ${
                    filterType === f
                      ? 'bg-[#0369a1] text-[#f8fafc] border-[#38bdf8]'
                      : 'bg-[#1e293b] text-[#cbd5e1] border-[#475569] hover:bg-[#334155]'
                  }`}
                >
                  {f}
                </button>
              ))}
              <button
                type="button"
                aria-pressed={pinnedOnly}
                onClick={() => setPinnedOnly((p) => !p)}
                className={`min-h-[44px] px-2.5 text-[11px] font-bold rounded border flex items-center gap-1 ${
                  pinnedOnly
                    ? 'bg-[#451a03] text-[#fde68a] border-[#d97706]'
                    : 'bg-[#1e293b] text-[#cbd5e1] border-[#475569]'
                }`}
              >
                <Pin className="w-3.5 h-3.5" aria-hidden="true" />
                <span>PINNED ({pinnedIds.size})</span>
              </button>

              <div className="flex items-center gap-1 bg-[#1e293b] border border-[#475569] rounded px-2 min-h-[44px]">
                <label htmlFor="replay-seq-input" className="text-[10px] font-mono text-[#cbd5e1]">
                  REPLAY FROM STREAM_SEQ:
                </label>
                <input
                  id="replay-seq-input"
                  type="number"
                  min="0"
                  value={sinceSeq}
                  onChange={(e) => setSinceSeq(e.target.value)}
                  className="w-16 min-h-[44px] bg-[#0f172a] border border-[#475569] rounded px-1.5 py-1 text-xs font-mono text-[#f8fafc]"
                />
                <button
                  type="button"
                  disabled={isReplaying}
                  onClick={handleReplay}
                  className="min-h-[44px] px-2.5 bg-[#0369a1] text-[#f8fafc] rounded text-[10px] font-bold flex items-center gap-1"
                >
                  <RotateCcw className="w-3 h-3" aria-hidden="true" />
                  <span>TRIGGER REPLAY</span>
                </button>
              </div>

              <button
                type="button"
                onClick={() => handleExport('csv')}
                className="min-h-[44px] px-2.5 text-[11px] font-bold bg-[#1e293b] text-[#e2e8f0] border border-[#475569] rounded flex items-center gap-1"
              >
                <Download className="w-3 h-3" aria-hidden="true" />
                <span>CSV</span>
              </button>
              <button
                type="button"
                onClick={() => handleExport('json')}
                className="min-h-[44px] px-2.5 text-[11px] font-bold bg-[#1e293b] text-[#e2e8f0] border border-[#475569] rounded flex items-center gap-1"
              >
                <Download className="w-3 h-3" aria-hidden="true" />
                <span>JSON</span>
              </button>
            </>
          )}

          {/* Expand / Height Controls */}
          <div role="group" aria-label="Timeline panel height" className="flex items-center gap-1">
            <button
              type="button"
              data-testid="timeline-mode-collapsed"
              onClick={() => setAndPersistMode('COLLAPSED')}
              className={`min-h-[44px] px-2.5 text-[11px] font-bold rounded border flex items-center gap-1 ${
                heightMode === 'COLLAPSED'
                  ? 'bg-[#0369a1] text-[#f8fafc] border-[#38bdf8]'
                  : 'bg-[#1e293b] text-[#cbd5e1] border-[#475569]'
              }`}
            >
              <ChevronDown className="w-3.5 h-3.5" aria-hidden="true" />
              <span>COLLAPSE</span>
            </button>
            <button
              type="button"
              data-testid="timeline-mode-half"
              onClick={() => setAndPersistMode('HALF')}
              className={`min-h-[44px] px-2.5 text-[11px] font-bold rounded border flex items-center gap-1 ${
                heightMode === 'HALF'
                  ? 'bg-[#0369a1] text-[#f8fafc] border-[#38bdf8]'
                  : 'bg-[#1e293b] text-[#cbd5e1] border-[#475569]'
              }`}
            >
              <ChevronUp className="w-3.5 h-3.5" aria-hidden="true" />
              <span>HALF</span>
            </button>
            <button
              type="button"
              data-testid="timeline-mode-full"
              onClick={() => setAndPersistMode('FULL')}
              className={`min-h-[44px] px-2.5 text-[11px] font-bold rounded border flex items-center gap-1 ${
                heightMode === 'FULL'
                  ? 'bg-[#0369a1] text-[#f8fafc] border-[#38bdf8]'
                  : 'bg-[#1e293b] text-[#cbd5e1] border-[#475569]'
              }`}
            >
              <Maximize2 className="w-3.5 h-3.5" aria-hidden="true" />
              <span>FULL</span>
            </button>
          </div>
        </div>
      </div>

      {/* Virtualized Event Stream */}
      {heightMode !== 'COLLAPSED' && (
        <div
          ref={viewportRef}
          data-testid="timeline-viewport"
          onScroll={(e) => setScrollTop(e.currentTarget.scrollTop)}
          className="flex-1 overflow-y-auto p-2 bg-[#090d16] relative"
        >
          {displayEvents.length === 0 ? (
            <div className="h-full min-h-[100px] flex items-center justify-center text-xs text-[#94a3b8]">
              No mesh events recorded yet for current filter.
            </div>
          ) : (
            <div style={{ height: `${totalHeight}px`, position: 'relative' }}>
              {visibleEvents.map((ev, localIdx) => {
                const idx = startIdx + localIdx;
                const evId = String(ev.id || ev.seq || ev.stream_seq || ev.timestamp || idx);
                const isPinned = pinnedIds.has(evId);
                const evType = (ev.event_type || ev.type || 'EVENT').toUpperCase();
                const isCrit = evType.includes('SOS') || evType.includes('ALERT');
                const isDisp = evType.includes('DISPATCH') || evType.includes('ASSIGN');
                const timeStr = formatEventTime(ev.timestamp || ev.occurred_at || ev.created_at);
                const summaryText = formatEventSummary(ev);
                const isRawOpen = expandedJsonId === evId;

                return (
                  <div
                    key={evId}
                    data-testid="timeline-row"
                    style={{
                      position: 'absolute',
                      top: `${idx * ROW_STRIDE}px`,
                      left: 0,
                      right: 0,
                      minHeight: `${ROW_STRIDE - 4}px`,
                      zIndex: isRawOpen ? 20 : 1,
                    }}
                    className="px-2.5 py-1 bg-[#111827] border border-[#334155] rounded flex flex-col justify-center gap-1 text-xs"
                  >
                    <div className="flex items-center justify-between gap-2">
                      <div className="flex items-center gap-2 min-w-0">
                        {isCrit ? (
                          <AlertTriangle className="w-3.5 h-3.5 text-[#f87171] shrink-0" aria-hidden="true" />
                        ) : isDisp ? (
                          <Send className="w-3.5 h-3.5 text-[#34d399] shrink-0" aria-hidden="true" />
                        ) : (
                          <Radio className="w-3.5 h-3.5 text-[#38bdf8] shrink-0" aria-hidden="true" />
                        )}
                        <span className="font-mono text-[11px] text-[#94a3b8] shrink-0">
                          {timeStr}
                        </span>
                        <span className="px-1.5 py-0.5 bg-[#1e293b] border border-[#475569] rounded font-mono text-[10px] font-bold text-[#e2e8f0] shrink-0">
                          {evType}
                        </span>
                        <span className="text-[#f8fafc] truncate" title={summaryText}>
                          {summaryText}
                        </span>
                      </div>
                      <div className="flex items-center gap-1 shrink-0">
                        <button
                          type="button"
                          onClick={() => setExpandedJsonId(isRawOpen ? null : evId)}
                          className="min-h-[44px] px-2 text-[10px] font-mono text-[#cbd5e1] hover:text-[#38bdf8] rounded"
                          aria-expanded={isRawOpen}
                          aria-label={isRawOpen ? 'Hide raw JSON' : 'Show raw JSON'}
                        >
                          {isRawOpen ? 'HIDE' : 'JSON'}
                        </button>
                        <button
                          type="button"
                          aria-label={isPinned ? 'Unpin event' : 'Pin event'}
                          onClick={() => togglePin(evId)}
                          className="min-w-[44px] min-h-[44px] flex items-center justify-center text-[#cbd5e1] hover:text-[#fbbf24] shrink-0"
                        >
                          {isPinned ? (
                            <PinOff className="w-3.5 h-3.5 text-[#fbbf24]" aria-hidden="true" />
                          ) : (
                            <Pin className="w-3.5 h-3.5" aria-hidden="true" />
                          )}
                        </button>
                      </div>
                    </div>
                    {isRawOpen && (
                      <pre className="p-2 bg-[#090d16] border border-[#334155] rounded text-[10px] font-mono text-[#cbd5e1] overflow-x-auto max-h-32">
                        {JSON.stringify(ev, null, 2)}
                      </pre>
                    )}
                  </div>
                );
              })}
            </div>
          )}
        </div>
      )}
    </section>
  );
}
