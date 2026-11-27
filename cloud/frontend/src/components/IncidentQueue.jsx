import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  AlertOctagon,
  AlertTriangle,
  CheckSquare,
  Clock,
  Info,
  Navigation,
  Radio,
  Search,
  Send,
  ShieldCheck,
  Square,
  X,
} from 'lucide-react';
import PaneSkeleton from './PaneSkeleton';

const ROW_STRIDE = 148;
const DEFAULT_VIEWPORT_HEIGHT = 660;
const OVERSCAN_ROWS = 3;

function getSeverityMeta(severity) {
  const sev = Number(severity ?? 0);
  if (sev >= 9) {
    return {
      tier: 'CRITICAL',
      label: sev >= 10 ? 'P10 CRIT' : 'P9 CRIT',
      badgeClass: 'bg-[#7f1d1d] text-[#fecaca] border-[#dc2626]',
      borderClass: 'border-l-4 border-l-[#ef4444]',
      Icon: AlertOctagon,
    };
  }
  if (sev >= 6) {
    return {
      tier: 'HIGH',
      label: `P${sev} HIGH`,
      badgeClass: 'bg-[#451a03] text-[#fde68a] border-[#d97706]',
      borderClass: 'border-l-4 border-l-[#f59e0b]',
      Icon: AlertTriangle,
    };
  }
  return {
    tier: 'LOW',
    label: `P${sev} LOW`,
    badgeClass: 'bg-[#082f49] text-[#bae6fd] border-[#0284c7]',
    borderClass: 'border-l-4 border-l-[#38bdf8]',
    Icon: Info,
  };
}

function getStatusMeta(status) {
  const s = (status || 'OPEN').toUpperCase();
  switch (s) {
    case 'ACKNOWLEDGED':
    case 'ACK':
      return {
        label: 'ACKED',
        badgeClass: 'bg-[#082f49] text-[#bae6fd] border-[#0284c7]',
      };
    case 'DISPATCHED':
      return {
        label: 'DISPATCHED',
        badgeClass: 'bg-[#451a03] text-[#fde68a] border-[#d97706]',
      };
    case 'RESOLVED':
      return {
        label: 'RESOLVED',
        badgeClass: 'bg-[#064e3b] text-[#a7f3d0] border-[#059669]',
      };
    default:
      return {
        label: s,
        badgeClass: 'bg-[#450a0a] text-[#fecaca] border-[#dc2626]',
      };
  }
}

export default function IncidentQueue({
  incidents = [],
  selectedIncident,
  onSelectIncident,
  onOpenDispatch,
  onBulkAcknowledge,
  isLoading = false,
}) {
  const [filterTab, setFilterTab] = useState('ALL');
  const [searchQuery, setSearchQuery] = useState('');
  const [sortBy, setSortBy] = useState('SEVERITY');
  const [selectedIds, setSelectedIds] = useState(() => new Set());
  const [showBulkModal, setShowBulkModal] = useState(false);
  const [bulkNotes, setBulkNotes] = useState('');
  const [isBulkSubmitting, setIsBulkSubmitting] = useState(false);
  const [bulkError, setBulkError] = useState('');
  const [criticalAlertAnnouncement, setCriticalAlertAnnouncement] = useState('');
  const [scrollTop, setScrollTop] = useState(0);
  const [viewportHeight, setViewportHeight] = useState(DEFAULT_VIEWPORT_HEIGHT);

  const scrollContainerRef = useRef(null);
  const lastClickedIdxRef = useRef(null);
  const knownCriticalIdsRef = useRef(new Set());

  const getStableId = (inc, idx) =>
    inc?.id ?? inc?.uuid ?? inc?.packet_id ?? inc?.packetId ?? `incident-${idx}`;

  const getSeverity = (inc) => Number(inc?.severity ?? inc?.priority_score ?? 5);

  const filteredIncidents = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    const list = incidents.filter((inc) => {
      const sev = getSeverity(inc);
      const status = (inc.status || 'OPEN').toUpperCase();
      if (filterTab === 'CRITICAL' && sev < 8) return false;
      if (filterTab === 'UNACKED' && status !== 'OPEN' && status !== 'REPORTED') return false;
      if (filterTab === 'LOW' && sev >= 8) return false;
      if (q) {
        const haystack = [
          inc.title,
          inc.incident_type,
          inc.message,
          inc.notes,
          inc.id,
          inc.uuid,
          inc.sender_id,
          inc.senderId,
        ]
          .filter(Boolean)
          .join(' ')
          .toLowerCase();
        if (!haystack.includes(q)) return false;
      }
      return true;
    });

    return [...list].sort((a, b) => {
      if (sortBy === 'NEWEST') {
        const ta = new Date(a.created_at || a.timestamp || 0).getTime();
        const tb = new Date(b.created_at || b.timestamp || 0).getTime();
        return tb - ta;
      }
      const sevDiff = getSeverity(b) - getSeverity(a);
      if (sevDiff !== 0) return sevDiff;
      const ta = new Date(a.created_at || a.timestamp || 0).getTime();
      const tb = new Date(b.created_at || b.timestamp || 0).getTime();
      return tb - ta;
    });
  }, [incidents, filterTab, searchQuery, sortBy]);

  const validIdSet = useMemo(
    () => new Set(incidents.map((inc, idx) => String(getStableId(inc, idx)))),
    [incidents]
  );
  const prunedSelectedIds = useMemo(() => {
    const next = new Set();
    selectedIds.forEach((id) => {
      if (validIdSet.has(id)) next.add(id);
    });
    return next;
  }, [selectedIds, validIdSet]);

  // Assertive ARIA live announcement ONLY for new unacknowledged P10 critical SOS arrivals
  useEffect(() => {
    const newlyArrivedP10 = incidents.filter((inc, idx) => {
      const id = String(getStableId(inc, idx));
      const sev = getSeverity(inc);
      const status = (inc.status || 'OPEN').toUpperCase();
      return sev >= 10 && (status === 'OPEN' || status === 'REPORTED') && !knownCriticalIdsRef.current.has(id);
    });
    incidents.forEach((inc, idx) => {
      const id = String(getStableId(inc, idx));
      if (getSeverity(inc) >= 10) knownCriticalIdsRef.current.add(id);
    });
    if (newlyArrivedP10.length > 0) {
      const first = newlyArrivedP10[0];
      setCriticalAlertAnnouncement(
        `Critical P10 SOS alert: ${first.title || first.incident_type || 'Emergency'} (${first.sender_id || first.senderId || 'Unknown sender'})`
      );
    }
  }, [incidents]);

  // Measure viewport height via ResizeObserver when mounted in a browser
  useEffect(() => {
    const el = scrollContainerRef.current;
    if (!el) return;
    const measure = () => {
      if (el.clientHeight > 0) {
        setViewportHeight(el.clientHeight);
      }
    };
    measure();
    if (typeof ResizeObserver !== 'undefined') {
      const observer = new ResizeObserver(measure);
      observer.observe(el);
      return () => observer.disconnect();
    }
    return undefined;
  }, []);

  const totalCount = filteredIncidents.length;
  const totalVirtualHeight = totalCount * ROW_STRIDE;
  const effectiveHeight = viewportHeight > 0 ? viewportHeight : DEFAULT_VIEWPORT_HEIGHT;
  const startIdx = Math.max(0, Math.floor(scrollTop / ROW_STRIDE) - OVERSCAN_ROWS);
  const endIdx = Math.min(
    totalCount,
    Math.ceil((scrollTop + effectiveHeight) / ROW_STRIDE) + OVERSCAN_ROWS
  );
  const visibleIncidents = filteredIncidents.slice(startIdx, endIdx);

  const criticalCount = useMemo(
    () => incidents.filter((inc) => getSeverity(inc) >= 8).length,
    [incidents]
  );

  const toggleSelection = (id, index, shiftKey) => {
    const strId = String(id);
    const anchorIndex = lastClickedIdxRef.current;
    lastClickedIdxRef.current = index;
    setSelectedIds((prev) => {
      const next = new Set(prev);
      if (shiftKey && anchorIndex !== null && anchorIndex < filteredIncidents.length) {
        const low = Math.min(anchorIndex, index);
        const high = Math.max(anchorIndex, index);
        for (let i = low; i <= high; i++) {
          next.add(String(getStableId(filteredIncidents[i], i)));
        }
      } else if (next.has(strId)) {
        next.delete(strId);
      } else {
        next.add(strId);
      }
      return next;
    });
  };

  const handleSelectAll = () => {
    const next = new Set();
    filteredIncidents.forEach((inc, idx) => {
      next.add(String(getStableId(inc, idx)));
    });
    setSelectedIds(next);
  };

  const handleClearSelection = () => {
    setSelectedIds(new Set());
    lastClickedIdxRef.current = null;
  };

  const sectionRef = useRef(null);

  useEffect(() => {
    const el = sectionRef.current;
    if (!el) return undefined;
    const onKeyDown = (e) => {
      const tag = e.target?.tagName?.toLowerCase();
      if (tag === 'input' || tag === 'textarea' || tag === 'select') return;
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'a') {
        if (filteredIncidents.length > 0) {
          e.preventDefault();
          handleSelectAll();
        }
      }
    };
    el.addEventListener('keydown', onKeyDown);
    return () => el.removeEventListener('keydown', onKeyDown);
  });

  const selectedIncidentObjects = useMemo(
    () =>
      incidents.filter((inc, idx) =>
        prunedSelectedIds.has(String(getStableId(inc, idx)))
      ),
    [incidents, prunedSelectedIds]
  );

  const handleConfirmBulkAck = async () => {
    if (!onBulkAcknowledge || selectedIncidentObjects.length === 0) return;
    setIsBulkSubmitting(true);
    setBulkError('');
    try {
      const ids = selectedIncidentObjects.map((inc) => inc.id || inc.uuid);
      await onBulkAcknowledge(ids, bulkNotes.trim());
      setShowBulkModal(false);
      setBulkNotes('');
      handleClearSelection();
    } catch (err) {
      setBulkError(err.message || 'Bulk acknowledge failed');
    } finally {
      setIsBulkSubmitting(false);
    }
  };

  return (
    <section
      ref={sectionRef}
      aria-label="Incident Queue"
      className="h-full flex flex-col bg-[#0f172a] border-r border-[#334155] select-none"
    >
      {/* ARIA Live Regions */}
      <div role="status" aria-live="polite" className="sr-only">
        {`${filteredIncidents.length} incidents shown out of ${incidents.length}. ${criticalCount} critical.`}
      </div>
      <div role="alert" aria-live="assertive" className="sr-only">
        {criticalAlertAnnouncement}
      </div>

      {/* Header */}
      <div className="px-3 py-2 bg-[#111827] border-b border-[#334155] flex items-center justify-between gap-2 shrink-0">
        <div className="flex items-center gap-2 min-w-0">
          <Radio className="w-4 h-4 text-[#f87171] shrink-0" aria-hidden="true" />
          <h2 className="text-xs font-bold tracking-wider uppercase text-[#f8fafc] truncate">
            INCIDENT QUEUE
          </h2>
          <span className="px-1.5 py-0.5 text-[11px] font-mono font-bold bg-[#1e293b] text-[#e2e8f0] border border-[#475569] rounded">
            {filteredIncidents.length}
          </span>
        </div>
        {onOpenDispatch && (
          <button
            type="button"
            onClick={() => onOpenDispatch(selectedIncident || filteredIncidents[0])}
            disabled={!selectedIncident && filteredIncidents.length === 0}
            className="min-h-[44px] px-3 py-2 bg-[#0284c7] hover:bg-[#0369a1] disabled:opacity-40 text-[#f8fafc] font-sans text-xs font-bold rounded border border-[#38bdf8] transition-colors flex items-center gap-1.5 shrink-0"
          >
            <Send className="w-3.5 h-3.5" aria-hidden="true" />
            <span>DISPATCH</span>
          </button>
        )}
      </div>

      {/* Filter Tabs */}
      <div
        role="tablist"
        aria-label="Incident Severity Filter"
        className="grid grid-cols-4 gap-1 p-1.5 bg-[#111827] border-b border-[#334155] shrink-0"
      >
        {[
          { key: 'ALL', label: 'ALL', testId: 'filter-all' },
          { key: 'CRITICAL', label: 'CRITICAL', testId: 'filter-critical' },
          { key: 'UNACKED', label: 'UNACKED', testId: 'filter-unacked' },
          { key: 'LOW', label: 'LOW', testId: 'filter-low' },
        ].map((tab) => {
          const active = filterTab === tab.key;
          return (
            <button
              key={tab.key}
              type="button"
              role="tab"
              aria-selected={active}
              data-testid={tab.testId}
              onClick={() => setFilterTab(tab.key)}
              className={`min-h-[44px] px-1.5 py-2 text-[11px] font-bold tracking-wider rounded border transition-colors ${
                active
                  ? 'bg-[#0369a1] text-[#f8fafc] border-[#38bdf8]'
                  : 'bg-[#1e293b] text-[#cbd5e1] border-[#334155] hover:bg-[#334155]'
              }`}
            >
              {tab.label}
            </button>
          );
        })}
      </div>

      {/* Search & Sort Controls */}
      <div className="p-2 bg-[#111827] border-b border-[#334155] flex items-center gap-2 shrink-0">
        <div className="relative flex-1">
          <Search
            className="w-3.5 h-3.5 text-[#94a3b8] absolute left-2.5 top-1/2 -translate-y-1/2 pointer-events-none"
            aria-hidden="true"
          />
          <input
            type="text"
            data-testid="search-input"
            aria-label="Search incidents by ID, message, or node"
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            placeholder="Search ID, sender, type..."
            className="w-full min-h-[44px] bg-[#0f172a] border border-[#475569] rounded pl-8 pr-8 py-2 text-xs text-[#f8fafc] placeholder-[#94a3b8] focus:outline-none focus:border-[#38bdf8]"
          />
          {searchQuery && (
            <button
              type="button"
              aria-label="Clear search query"
              onClick={() => setSearchQuery('')}
              className="absolute right-1 top-1/2 -translate-y-1/2 min-w-[36px] min-h-[36px] flex items-center justify-center text-[#cbd5e1] hover:text-[#f8fafc]"
            >
              <X className="w-3.5 h-3.5" aria-hidden="true" />
            </button>
          )}
        </div>
        <select
          aria-label="Sort incidents"
          value={sortBy}
          onChange={(e) => setSortBy(e.target.value)}
          className="min-h-[44px] bg-[#1e293b] border border-[#475569] rounded px-2 py-2 text-xs font-semibold text-[#e2e8f0]"
        >
          <option value="SEVERITY">Priority</option>
          <option value="NEWEST">Newest</option>
        </select>
      </div>

      {/* Bulk Selection Bar */}
      {prunedSelectedIds.size > 0 && (
        <div
          data-testid="bulk-action-bar"
          className="px-2.5 py-2 bg-[#082f49] border-b border-[#0284c7] flex items-center justify-between gap-2 shrink-0"
        >
          <div className="flex items-center gap-2 text-xs font-semibold text-[#e0f2fe]">
            <CheckSquare className="w-4 h-4 text-[#38bdf8]" aria-hidden="true" />
            <span>{prunedSelectedIds.size} selected</span>
          </div>
          <div className="flex items-center gap-1.5">
            <button
              type="button"
              onClick={handleSelectAll}
              className="min-h-[44px] px-2.5 py-1.5 text-[11px] font-bold bg-[#1e293b] text-[#f8fafc] border border-[#475569] rounded hover:bg-[#334155]"
            >
              ALL
            </button>
            <button
              type="button"
              onClick={handleClearSelection}
              className="min-h-[44px] px-2.5 py-1.5 text-[11px] font-bold bg-[#1e293b] text-[#cbd5e1] border border-[#475569] rounded hover:bg-[#334155]"
            >
              CLEAR
            </button>
            {onBulkAcknowledge && (
              <button
                type="button"
                data-testid="bulk-ack-btn"
                onClick={() => setShowBulkModal(true)}
                className="min-h-[44px] px-3 py-1.5 text-[11px] font-bold bg-[#047857] hover:bg-[#059669] text-[#f8fafc] border border-[#34d399] rounded flex items-center gap-1"
              >
                <ShieldCheck className="w-3.5 h-3.5" aria-hidden="true" />
                <span>BULK ACK ({prunedSelectedIds.size})</span>
              </button>
            )}
          </div>
        </div>
      )}

      {/* Virtualized Queue Viewport */}
      <div
        ref={scrollContainerRef}
        data-testid="incident-queue-viewport"
        onScroll={(e) => setScrollTop(e.currentTarget.scrollTop)}
        className="flex-1 overflow-y-auto relative p-2"
      >
        {isLoading && incidents.length === 0 ? (
          <PaneSkeleton rows={5} label="Loading emergency incidents..." />
        ) : filteredIncidents.length === 0 ? (
          <div
            data-testid="incident-empty-state"
            className="h-full min-h-[200px] flex flex-col items-center justify-center text-center p-4 bg-[#111827] border border-[#334155] rounded"
          >
            <Radio className="w-8 h-8 text-[#94a3b8] mb-2" aria-hidden="true" />
            <p className="text-xs font-bold uppercase text-[#e2e8f0]">
              No matching incidents
            </p>
            <p className="text-[11px] text-[#94a3b8] mt-1 max-w-[220px]">
              {incidents.length === 0
                ? 'Mesh emergency channel is quiet. Live SOS beacons will appear here immediately upon reception.'
                : 'Clear search or switch severity tabs to view active incidents.'}
            </p>
          </div>
        ) : (
          <div
            data-testid="incident-virtual-track"
            style={{ height: `${totalVirtualHeight}px`, position: 'relative' }}
          >
            {visibleIncidents.map((inc, localIdx) => {
              const actualIndex = startIdx + localIdx;
              const stableId = getStableId(inc, actualIndex);
              const strId = String(stableId);
              const isSelectedForView =
                selectedIncident &&
                (selectedIncident.id === inc.id ||
                  (selectedIncident.uuid && selectedIncident.uuid === inc.uuid));
              const isChecked = prunedSelectedIds.has(strId);
              const sev = getSeverity(inc);
              const sevMeta = getSeverityMeta(sev);
              const statusMeta = getStatusMeta(inc.status);
              const SevIcon = sevMeta.Icon;

              const hasGps =
                Number.isFinite(Number(inc.latitude ?? inc.lat)) &&
                Number.isFinite(Number(inc.longitude ?? inc.lng)) &&
                (Number(inc.latitude ?? inc.lat) !== 0 || Number(inc.longitude ?? inc.lng) !== 0);
              const latVal = hasGps ? Number(inc.latitude ?? inc.lat).toFixed(4) : null;
              const lngVal = hasGps ? Number(inc.longitude ?? inc.lng).toFixed(4) : null;
              const hops = inc.hop_count ?? inc.hopCount;
              const rawTs = inc.created_at || inc.timestamp;
              const numTs = Number(rawTs);
              const normalizedTs = Number.isFinite(numTs) ? (numTs < 1e12 ? numTs * 1000 : numTs) : rawTs;
              const timeStr = normalizedTs
                ? new Date(normalizedTs).toLocaleTimeString([], {
                    hour: '2-digit',
                    minute: '2-digit',
                  })
                : 'Time unknown';

              return (
                <article
                  key={strId}
                  data-testid="incident-card"
                  style={{
                    position: 'absolute',
                    top: `${actualIndex * ROW_STRIDE}px`,
                    left: 0,
                    right: 0,
                    height: `${ROW_STRIDE - 6}px`,
                  }}
                  className={`rounded border p-2.5 flex flex-col justify-between transition-colors ${
                    sevMeta.borderClass
                  } ${
                    isSelectedForView
                      ? 'bg-[#1e293b] border-[#38bdf8]'
                      : 'bg-[#111827] border-[#334155] hover:border-[#64748b]'
                  }`}
                >
                  {/* Row 1: Checkbox + Severity + Status + Time */}
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex items-center gap-1.5 min-w-0">
                      <button
                        type="button"
                        role="checkbox"
                        aria-checked={isChecked}
                        aria-label={`Select incident ${inc.title || stableId}`}
                        onClick={(e) => {
                          e.stopPropagation();
                          toggleSelection(stableId, actualIndex, e.shiftKey);
                        }}
                        className="min-w-[44px] min-h-[44px] -my-2 -ml-1.5 flex items-center justify-center text-[#cbd5e1] hover:text-[#38bdf8] shrink-0"
                      >
                        {isChecked ? (
                          <CheckSquare className="w-4 h-4 text-[#38bdf8]" aria-hidden="true" />
                        ) : (
                          <Square className="w-4 h-4 text-[#94a3b8]" aria-hidden="true" />
                        )}
                      </button>

                      <span
                        className={`inline-flex items-center gap-1 px-1.5 py-0.5 rounded border text-[10px] font-mono font-bold shrink-0 ${sevMeta.badgeClass}`}
                      >
                        <SevIcon className="w-3 h-3" aria-hidden="true" />
                        <span>{sevMeta.label}</span>
                      </span>

                      <span className="text-[11px] font-mono font-semibold text-[#e2e8f0] truncate">
                        {inc.incident_type || inc.category || 'SOS'}
                      </span>
                    </div>

                    <div className="flex items-center gap-1.5 shrink-0">
                      <span
                        className={`px-1.5 py-0.5 rounded border text-[10px] font-mono font-bold ${statusMeta.badgeClass}`}
                      >
                        {statusMeta.label}
                      </span>
                      <span className="text-[10px] font-mono text-[#cbd5e1] flex items-center gap-1">
                        <Clock className="w-3 h-3 text-[#94a3b8]" aria-hidden="true" />
                        <span>{timeStr}</span>
                      </span>
                    </div>
                  </div>

                  {/* Row 2: Clickable Title & Coordinates */}
                  <button
                    type="button"
                    onClick={() => onSelectIncident && onSelectIncident(inc)}
                    className="w-full min-h-[44px] text-left flex items-center justify-between gap-2 min-w-0 py-1 focus:outline-none"
                  >
                    <span className="text-xs font-bold text-[#f8fafc] truncate">
                      {inc.title || inc.message || `SOS Beacon #${stableId}`}
                    </span>
                    <span className="text-[10px] font-mono text-[#cbd5e1] flex items-center gap-1 shrink-0">
                      <Navigation className="w-3 h-3 text-[#38bdf8]" aria-hidden="true" />
                      <span>{hasGps ? `${latVal}, ${lngVal}` : 'Location unavailable'}</span>
                    </span>
                  </button>

                  {/* Row 3: Sender / Hops / Action */}
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex items-center gap-2 min-w-0">
                      <span className="text-[11px] text-[#cbd5e1] truncate">
                        {inc.title
                          ? inc.message || inc.notes || inc.senderName || inc.sender_id || inc.senderId || 'Active emergency alert'
                          : inc.senderName || inc.sender_id || inc.senderId || inc.notes || 'Active emergency alert'}
                      </span>
                      {hops !== undefined && hops !== null && (
                        <span
                          data-testid="hop-badge"
                          className="px-1.5 py-0.5 bg-[#1e293b] border border-[#475569] rounded text-[10px] font-mono text-[#cbd5e1] shrink-0"
                        >
                          {Number(hops) === 0 ? 'DIRECT RF' : `HOP: ${hops}`}
                        </span>
                      )}
                      {inc.suspected_flood && (
                        <span
                          data-testid="flood-badge"
                          className="px-1.5 py-0.5 bg-[#451a03] border border-[#d97706] rounded text-[10px] font-mono font-bold text-[#fde68a] shrink-0"
                        >
                          FLOOD
                        </span>
                      )}
                      {inc.signature_status === 'VERIFIED' && (
                        <span
                          title="Cryptographic ECDSA signature verified"
                          className="px-1.5 py-0.5 bg-[#064e3b] border border-[#059669] rounded text-[10px] font-mono font-bold text-[#a7f3d0] shrink-0"
                        >
                          SIG OK
                        </span>
                      )}
                    </div>

                    {onOpenDispatch && (
                      <button
                        type="button"
                        onClick={(e) => {
                          e.stopPropagation();
                          onOpenDispatch(inc);
                        }}
                        className="min-h-[44px] px-3 py-1 bg-[#1e293b] hover:bg-[#0284c7] text-[#e0f2fe] border border-[#38bdf8] rounded text-[11px] font-bold tracking-wider transition-colors shrink-0"
                      >
                        DISPATCH
                      </button>
                    )}
                  </div>
                </article>
              );
            })}
          </div>
        )}
      </div>

      {/* Bulk Acknowledge Confirmation Modal */}
      {showBulkModal && (
        <div
          role="dialog"
          aria-modal="true"
          aria-labelledby="bulk-ack-dialog-title"
          className="fixed inset-0 z-[1200] bg-black/75 flex items-center justify-center p-4"
        >
          <div className="w-full max-w-md bg-[#111827] border border-[#475569] rounded-md p-4 shadow-xl space-y-3">
            <div className="flex items-center justify-between">
              <h3
                id="bulk-ack-dialog-title"
                className="text-sm font-bold text-[#f8fafc] uppercase flex items-center gap-2"
              >
                <ShieldCheck className="w-4 h-4 text-[#34d399]" aria-hidden="true" />
                <span>Confirm Bulk Acknowledge ({selectedIncidentObjects.length})</span>
              </h3>
              <button
                type="button"
                aria-label="Close confirmation dialog"
                onClick={() => setShowBulkModal(false)}
                className="min-w-[44px] min-h-[44px] flex items-center justify-center text-[#cbd5e1] hover:text-[#f8fafc]"
              >
                <X className="w-4 h-4" aria-hidden="true" />
              </button>
            </div>

            <p className="text-xs text-[#cbd5e1]">
              You are about to acknowledge {selectedIncidentObjects.length} selected{' '}
              {selectedIncidentObjects.length === 1 ? 'incident' : 'incidents'}:
            </p>

            <ul className="max-h-36 overflow-y-auto bg-[#0f172a] border border-[#334155] rounded p-2 space-y-1 text-xs font-mono text-[#e2e8f0]">
              {selectedIncidentObjects.slice(0, 10).map((inc, idx) => (
                <li key={String(getStableId(inc, idx))} className="truncate">
                  #{inc.id || inc.uuid} — {inc.title || inc.incident_type || 'SOS'}
                </li>
              ))}
              {selectedIncidentObjects.length > 10 && (
                <li className="text-[#94a3b8]">
                  ...and {selectedIncidentObjects.length - 10} more incidents
                </li>
              )}
            </ul>

            <div>
              <label
                htmlFor="bulk-ack-notes"
                className="block text-[11px] font-semibold uppercase text-[#cbd5e1] mb-1"
              >
                Audit Note (Optional)
              </label>
              <input
                id="bulk-ack-notes"
                type="text"
                value={bulkNotes}
                onChange={(e) => setBulkNotes(e.target.value)}
                placeholder="Batch triage verification by command..."
                className="w-full min-h-[44px] bg-[#0f172a] border border-[#475569] rounded px-3 py-2 text-xs text-[#f8fafc]"
              />
            </div>

            {bulkError && (
              <div
                role="alert"
                className="p-2 bg-[#450a0a] border border-[#dc2626] rounded text-xs text-[#fecaca]"
              >
                {bulkError}
              </div>
            )}

            <div className="flex justify-end gap-2 pt-1">
              <button
                type="button"
                onClick={() => setShowBulkModal(false)}
                className="min-h-[44px] px-4 py-2 bg-[#1e293b] hover:bg-[#334155] text-[#e2e8f0] border border-[#475569] rounded text-xs font-bold"
              >
                CANCEL
              </button>
              <button
                type="button"
                data-testid="confirm-bulk-ack-btn"
                disabled={isBulkSubmitting}
                onClick={handleConfirmBulkAck}
                className="min-h-[44px] px-4 py-2 bg-[#047857] hover:bg-[#059669] disabled:opacity-50 text-[#f8fafc] border border-[#34d399] rounded text-xs font-bold"
              >
                {isBulkSubmitting ? 'ACKNOWLEDGING...' : 'CONFIRM ACKNOWLEDGE'}
              </button>
            </div>
          </div>
        </div>
      )}
    </section>
  );
}
