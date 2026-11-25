import React, { useState } from 'react';
import {
  Activity,
  History,
  RotateCcw,
  Shield,
  Send,
  AlertCircle,
  ChevronDown,
  ChevronUp,
  Filter,
  Bookmark,
  BookmarkCheck,
  Download
} from 'lucide-react';
import { fetchV1Replay } from '../api';

const FILTER_TABS = ['ALL', 'SOS', 'ASSIGNMENT', 'NODE', 'SYSTEM'];

export default function EventTimeline({
  events = [],
  token,
  onReplayLoaded,
}) {
  const [isExpanded, setIsExpanded] = useState(false);
  const [replaySinceSeq, setReplaySinceSeq] = useState('0');
  const [isReplaying, setIsReplaying] = useState(false);
  const [replayError, setReplayError] = useState(null);

  // Filter & Pinning State
  const [selectedFilter, setSelectedFilter] = useState('ALL');
  const [pinnedIds, setPinnedIds] = useState(new Set());

  const handleTriggerReplay = async () => {
    if (!token) return;
    setIsReplaying(true);
    setReplayError(null);
    try {
      const data = await fetchV1Replay(token, parseInt(replaySinceSeq || '0', 10), 50);
      if (onReplayLoaded && data.events) {
        onReplayLoaded(data.events);
      }
    } catch (err) {
      setReplayError(err.message || 'Replay failed.');
    } finally {
      setIsReplaying(false);
    }
  };

  const togglePin = (eventId) => {
    setPinnedIds((prev) => {
      const next = new Set(prev);
      if (next.has(eventId)) {
        next.delete(eventId);
      } else {
        next.add(eventId);
      }
      return next;
    });
  };

  // Filter events by selected category
  const filteredEvents = events.filter((ev) => {
    if (selectedFilter === 'ALL') return true;
    const type = (ev.event_type || ev.type || '').toUpperCase();
    if (selectedFilter === 'SOS') return type.includes('SOS') || type.includes('EMERGENCY');
    if (selectedFilter === 'ASSIGNMENT') return type.includes('ASSIGN') || type.includes('DISPATCH');
    if (selectedFilter === 'NODE') return type.includes('NODE') || type.includes('ROUTER') || type.includes('RADIO');
    if (selectedFilter === 'SYSTEM') return type.includes('SYSTEM') || type.includes('CONFIG') || type.includes('AUTH');
    return true;
  });

  // Sort pinned to top if any, then chronological order
  const displayEvents = [...filteredEvents].sort((a, b) => {
    const aId = a.id || a.stream_seq || a.seq;
    const bId = b.id || b.stream_seq || b.seq;
    const aPinned = pinnedIds.has(aId);
    const bPinned = pinnedIds.has(bId);
    if (aPinned && !bPinned) return -1;
    if (!aPinned && bPinned) return 1;
    return 0;
  });

  // Export JSON debrief
  const handleExportJson = () => {
    if (events.length === 0) return;
    const jsonStr = JSON.stringify(events, null, 2);
    const blob = new Blob([jsonStr], { type: 'application/json' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `incident-stream-events-${new Date().toISOString().replace(/[:.]/g, '-')}.json`;
    a.click();
    URL.revokeObjectURL(url);
  };

  // Export CSV debrief
  const handleExportCsv = () => {
    if (events.length === 0) return;
    const headers = ['stream_seq', 'event_type', 'timestamp', 'payload'];
    const rows = events.map((e) => [
      e.stream_seq || e.seq || '',
      `"${(e.event_type || e.type || 'STREAM_EVENT').replace(/"/g, '""')}"`,
      `"${(e.created_at || e.timestamp || '').replace(/"/g, '""')}"`,
      `"${(typeof e.payload === 'string' ? e.payload : JSON.stringify(e.payload || '')).replace(/"/g, '""')}"`,
    ]);
    const csvContent = [headers.join(','), ...rows.map((r) => r.join(','))].join('\n');
    const blob = new Blob([csvContent], { type: 'text/csv;charset=utf-8;' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `incident-stream-events-${new Date().toISOString().replace(/[:.]/g, '-')}.csv`;
    a.click();
    URL.revokeObjectURL(url);
  };

  return (
    <div className="bg-[#0b0f19] border-t border-[#334155] font-mono text-xs select-none">
      {/* Timeline Toggle Bar */}
      <div
        onClick={() => setIsExpanded(!isExpanded)}
        className="px-3 py-1.5 bg-[#111827] hover:bg-slate-800 cursor-pointer flex items-center justify-between border-b border-[#334155] transition-colors"
      >
        <div className="flex items-center gap-2">
          <Activity className="w-3.5 h-3.5 text-sky-400" />
          <span className="font-bold text-[11px] text-slate-200 tracking-wider uppercase">
            REAL-TIME STREAM AUDIT TIMELINE ({events.length} EVENTS BUFFERED)
          </span>
          {events.length > 0 && (
            <span className="bg-[#1e293b] text-emerald-400 text-[10px] px-1.5 py-0.5 border border-[#334155] rounded">
              LATEST: #{events[events.length - 1].stream_seq || events[events.length - 1].seq || events.length}
            </span>
          )}
          {pinnedIds.size > 0 && (
            <span className="bg-amber-950/60 text-amber-400 text-[10px] px-1.5 py-0.5 border border-amber-700/60 rounded">
              {pinnedIds.size} PINNED
            </span>
          )}
        </div>
        <div className="flex items-center gap-2">
          <span className="text-[10px] text-slate-400">
            {isExpanded ? '[COLLAPSE LOGS]' : '[EXPAND LOGS]'}
          </span>
          {isExpanded ? (
            <ChevronDown className="w-3.5 h-3.5 text-slate-400" />
          ) : (
            <ChevronUp className="w-3.5 h-3.5 text-slate-400" />
          )}
        </div>
      </div>

      {/* Expanded Timeline Drawer */}
      {isExpanded && (
        <div className="p-3 bg-[#0b0f19] max-h-56 overflow-y-auto space-y-2">
          {/* Controls: Replay, Filters, and Export Actions */}
          <div className="flex flex-wrap items-center justify-between gap-2 bg-[#111827] p-2 border border-[#334155] rounded text-[10px]">
            {/* Replay Controls */}
            <div className="flex items-center gap-2">
              <span className="text-slate-400">REPLAY FROM STREAM_SEQ:</span>
              <input
                type="number"
                value={replaySinceSeq}
                onChange={(e) => setReplaySinceSeq(e.target.value)}
                className="w-16 bg-[#0b0f19] border border-[#334155] rounded text-slate-200 px-2 py-0.5 outline-none focus:border-sky-500"
              />
              <button
                onClick={handleTriggerReplay}
                disabled={isReplaying}
                className="bg-[#1e293b] hover:bg-slate-700 text-sky-400 px-2.5 py-1 border border-[#334155] rounded font-bold"
              >
                {isReplaying ? 'PULLING...' : 'TRIGGER REPLAY'}
              </button>
            </div>

            {/* Filter Tabs */}
            <div className="flex items-center gap-1">
              <Filter className="w-3 h-3 text-slate-500 mr-1" />
              {FILTER_TABS.map((tab) => (
                <button
                  key={tab}
                  onClick={() => setSelectedFilter(tab)}
                  className={`px-2 py-0.5 rounded text-[10px] font-bold border transition-colors ${
                    selectedFilter === tab
                      ? 'bg-sky-600 text-white border-sky-500'
                      : 'bg-[#1e293b] text-slate-400 border-[#334155] hover:text-slate-200'
                  }`}
                >
                  {tab}
                </button>
              ))}
            </div>

            {/* Debrief Export Actions */}
            <div className="flex items-center gap-1.5">
              <button
                onClick={handleExportCsv}
                disabled={events.length === 0}
                className="flex items-center gap-1 px-2 py-0.5 bg-[#1e293b] hover:bg-slate-700 text-slate-300 hover:text-white rounded border border-[#334155] font-semibold text-[10px]"
                title="Export Stream Events as CSV"
              >
                <Download className="w-3 h-3 text-emerald-400" />
                <span>CSV</span>
              </button>
              <button
                onClick={handleExportJson}
                disabled={events.length === 0}
                className="flex items-center gap-1 px-2 py-0.5 bg-[#1e293b] hover:bg-slate-700 text-slate-300 hover:text-white rounded border border-[#334155] font-semibold text-[10px]"
                title="Export Stream Events as JSON"
              >
                <Download className="w-3 h-3 text-sky-400" />
                <span>JSON</span>
              </button>
            </div>

            {replayError && (
              <span className="text-red-400 font-semibold w-full">{replayError}</span>
            )}
          </div>

          {/* Events List */}
          {displayEvents.length === 0 ? (
            <div className="p-3 text-center text-slate-500 border border-dashed border-[#334155] rounded">
              {events.length === 0
                ? 'NO STREAM EVENTS RECEIVED YET. WAITING FOR WEBSOCKET OUTBOX BURSTS...'
                : `NO EVENTS MATCHING FILTER "${selectedFilter}".`}
            </div>
          ) : (
            <div className="space-y-1">
              {displayEvents.slice(-25).reverse().map((ev, idx) => {
                const seq = ev.stream_seq || ev.seq || idx + 1;
                const type = ev.event_type || ev.type || 'STREAM_EVENT';
                const ts = ev.created_at || ev.timestamp;
                const eventKey = ev.id || `${seq}-${idx}`;
                const isPinned = pinnedIds.has(eventKey);

                return (
                  <div
                    key={eventKey}
                    className={`flex items-center justify-between p-1.5 rounded text-[10px] border transition-colors ${
                      isPinned
                        ? 'bg-amber-950/40 border-amber-500/70'
                        : 'bg-[#111827] border-[#334155] hover:border-slate-500'
                    }`}
                  >
                    <div className="flex items-center gap-2 overflow-hidden">
                      <button
                        onClick={() => togglePin(eventKey)}
                        className="text-slate-500 hover:text-amber-400 shrink-0"
                        title={isPinned ? 'Unpin Event' : 'Pin Event to Top'}
                      >
                        {isPinned ? (
                          <BookmarkCheck className="w-3 h-3 text-amber-400" />
                        ) : (
                          <Bookmark className="w-3 h-3 text-slate-500 hover:text-slate-300" />
                        )}
                      </button>
                      <span className="text-emerald-400 font-bold shrink-0">#{seq}</span>
                      <span className="bg-[#1e293b] text-sky-300 px-1.5 py-0.5 border border-[#334155] rounded shrink-0">
                        {type}
                      </span>
                      <span className="text-slate-300 truncate">
                        {typeof ev.payload === 'string'
                          ? ev.payload
                          : JSON.stringify(ev.payload || {}).substring(0, 60)}
                      </span>
                    </div>
                    <span className="text-slate-400 shrink-0 ml-2">
                      {ts ? new Date(ts).toLocaleTimeString() : 'JUST NOW'}
                    </span>
                  </div>
                );
              })}
            </div>
          )}
        </div>
      )}
    </div>
  );
}
