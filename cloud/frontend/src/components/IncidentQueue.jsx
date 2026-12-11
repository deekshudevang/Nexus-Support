import React, { useState, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import '../i18n';
import {
  Search,
  AlertOctagon,
  AlertTriangle,
  Info,
  Clock,
  Navigation,
  UserCheck,
  CheckCircle2,
  Radio,
  ArrowUpRight,
  GitBranch,
  RefreshCw,
} from 'lucide-react';
import { formatIncidentMessage } from '../utils/payloadFormatter';

function normalizeTimestampMs(ts) {
  if (!ts) return 0;
  return ts < 1e12 ? ts * 1000 : ts;
}

function getSeverityMeta(severity, t) {
  const s = Number(severity) || 0;
  if (s >= 8) {
    return {
      label: t('queue.sev_critical', { severity: s }),
      Icon: AlertOctagon,
      badgeClass: 'bg-red-950/90 text-red-100 border-red-500',
      borderClass: 'border-l-4 border-l-red-600',
    };
  }
  if (s >= 5) {
    return {
      label: t('queue.sev_urgent', { severity: s }),
      Icon: AlertTriangle,
      badgeClass: 'bg-amber-950/90 text-amber-100 border-amber-500',
      borderClass: 'border-l-4 border-l-amber-500',
    };
  }
  return {
    label: t('queue.sev_monitoring', { severity: s || 1 }),
    Icon: Info,
    badgeClass: 'bg-sky-950/90 text-sky-100 border-sky-500',
    borderClass: 'border-l-4 border-l-sky-600',
  };
}

/** @param {Record<string, any>} props */
export default function IncidentQueue({
  incidents = [],
  selectedId,
  onSelect,
  onDispatchClick,
  onEscalateClick,
  onCloseClick,
  onAcknowledgeClick,
  onLoadStatusChain,
  statusChains = {},
  acknowledgedMap = {},
  unreadIds = new Set(),
  isLoading = false,
  loadError = null,
  onRetry,
  actor = null,
}) {
  const { t } = useTranslation();
  const [searchQuery, setSearchQuery] = useState('');
  const [filterSeverity, setFilterSeverity] = useState('ALL');
  const [sortBy, setSortBy] = useState('TIME_DESC');
  const [expandedChainId, setExpandedChainId] = useState(null);

  const perms = new Set(actor?.permissions || []);
  const role = (actor?.role || 'commander').toLowerCase();
  const canDispatch = !actor || perms.has('assignment:dispatch') || role === 'admin' || role === 'commander' || role === 'dispatcher';
  const canTriage = !actor || perms.has('incident:triage') || role === 'admin' || role === 'commander' || role === 'dispatcher';
  const canClose = !actor || perms.has('incident:close') || role === 'admin' || role === 'commander';

  const filteredAndSorted = useMemo(() => {
    const filtered = incidents.filter((inc) => {
      if (filterSeverity === 'CRITICAL' && (inc.severity || 0) < 8) return false;
      if (filterSeverity === 'URGENT' && ((inc.severity || 0) < 5 || (inc.severity || 0) >= 8)) return false;
      if (filterSeverity === 'LOW' && (inc.severity || 0) >= 5) return false;
      if (filterSeverity === 'RESOLVED' && !['RESOLVED', 'CLOSED'].includes((inc.status || '').toUpperCase())) return false;

      if (searchQuery.trim()) {
        const q = searchQuery.toLowerCase();
        const rawMsg = typeof inc.message === 'string' ? inc.message : formatIncidentMessage(inc.message || inc);
        const msg = rawMsg.toLowerCase();
        const type = (inc.emergencyType || '').toLowerCase();
        const sender = (inc.senderName || inc.senderId || '').toLowerCase();
        const gw = (inc.gatewayDeviceId || inc.relayDeviceId || '').toLowerCase();
        if (!msg.includes(q) && !type.includes(q) && !sender.includes(q) && !gw.includes(q)) return false;
      }
      return true;
    });

    return [...filtered].sort((a, b) => {
      if (sortBy === 'SEVERITY_DESC') {
        return (b.severity || 0) - (a.severity || 0) || normalizeTimestampMs(b.timestamp) - normalizeTimestampMs(a.timestamp);
      }
      if (sortBy === 'STATUS') {
        return String(a.status || '').localeCompare(String(b.status || ''));
      }
      return normalizeTimestampMs(b.timestamp) - normalizeTimestampMs(a.timestamp);
    });
  }, [incidents, filterSeverity, searchQuery, sortBy]);

  const formatTime = (ts) => {
    if (!ts) return t('queue.unknown_time');
    return new Date(normalizeTimestampMs(ts)).toLocaleTimeString([], {
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
    });
  };

  const toggleChain = (uuid) => {
    const next = expandedChainId === uuid ? null : uuid;
    setExpandedChainId(next);
    if (next && onLoadStatusChain) {
      onLoadStatusChain(uuid);
    }
  };

  return (
    <aside className="flex flex-col h-full bg-[var(--bg-surface)] border-r border-[var(--border-tactical)] overflow-hidden">
      {/* Header & Search */}
      <div className="p-3 bg-[var(--bg-void)] border-b border-[var(--border-tactical)] space-y-2.5 shrink-0">
        <div className="flex items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <h2 className="text-xs font-bold uppercase tracking-wider text-[var(--text-main)]">
              {t('queue.title')}
            </h2>
            <span className="px-2 py-0.5 rounded bg-[var(--bg-panel)] text-[var(--text-main)] text-[11px] font-mono font-bold border border-[var(--border-tactical)]">
              {filteredAndSorted.length}
            </span>
          </div>

          <div className="flex items-center gap-1.5">
            <label htmlFor="queue-sort" className="sr-only">{t('queue.sort_aria')}</label>
            <select
              id="queue-sort"
              data-testid="queue-sort-select"
              value={sortBy}
              onChange={(e) => setSortBy(e.target.value)}
              className="min-h-[44px] px-2 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] text-[var(--text-main)] text-xs font-semibold"
            >
              <option value="TIME_DESC">{t('queue.sort_newest')}</option>
              <option value="SEVERITY_DESC">{t('queue.sort_severity')}</option>
              <option value="STATUS">{t('queue.sort_status')}</option>
            </select>
          </div>
        </div>

        <div className="relative">
          <Search className="w-4 h-4 text-[var(--text-dim)] absolute left-3 top-1/2 -translate-y-1/2 pointer-events-none" aria-hidden="true" />
          <input
            data-testid="search-input"
            aria-label={t('queue.search_aria')}
            type="text"
            placeholder={t('queue.search_placeholder')}
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            className="w-full min-h-[44px] bg-[var(--bg-surface)] border border-[var(--border-tactical)] rounded text-xs pl-9 pr-3 py-2 text-[var(--text-main)] placeholder-[var(--text-dim)] focus:border-[var(--accent-blue)] outline-none"
          />
        </div>

        {/* Accessible Filter Tabs (>= 44px height, icon + text) */}
        <div className="grid grid-cols-5 gap-1">
          {[
            { id: 'ALL', label: t('queue.filter_all'), Icon: null, testId: 'filter-all' },
            { id: 'CRITICAL', label: t('queue.filter_crit'), Icon: AlertOctagon, testId: 'filter-critical' },
            { id: 'URGENT', label: t('queue.filter_urg'), Icon: AlertTriangle, testId: 'filter-urgent' },
            { id: 'LOW', label: t('queue.filter_low'), Icon: Info, testId: 'filter-low' },
            { id: 'RESOLVED', label: t('queue.filter_done'), Icon: CheckCircle2, testId: 'filter-resolved' },
          ].map(({ id, label, Icon, testId }) => {
            const active = filterSeverity === id;
            return (
              <button
                key={id}
                type="button"
                data-testid={testId}
                aria-pressed={active}
                onClick={() => setFilterSeverity(id)}
                className={`min-h-[44px] px-1 rounded border text-[11px] font-bold flex items-center justify-center gap-1 transition-colors ${
                  active
                    ? 'bg-[var(--accent-blue)] text-white border-blue-400'
                    : 'bg-[var(--bg-surface)] text-[var(--text-muted)] border-[var(--border-tactical)] hover:bg-[var(--bg-panel)]'
                }`}
              >
                {Icon && <Icon className="w-3.5 h-3.5 shrink-0" aria-hidden="true" />}
                <span>{label}</span>
              </button>
            );
          })}
        </div>
      </div>

      {/* States: Loading / Error / Empty / List */}
      <div className="flex-1 overflow-y-auto p-2.5 space-y-2.5">
        {isLoading && incidents.length === 0 ? (
          <div data-testid="queue-loading" className="p-6 text-center text-xs text-[var(--text-muted)] space-y-2">
            <RefreshCw className="w-5 h-5 animate-spin mx-auto text-[var(--accent-cyan)]" aria-hidden="true" />
            <p>{t('queue.loading')}</p>
          </div>
        ) : loadError ? (
          <div role="alert" className="p-4 rounded border border-red-500 bg-red-950/60 text-red-100 text-xs space-y-2">
            <p className="font-bold">{t('queue.load_failed', { error: loadError })}</p>
            {onRetry && (
              <button
                type="button"
                onClick={onRetry}
                className="min-h-[44px] px-3 rounded bg-white text-red-900 font-bold text-xs"
              >
                {t('queue.retry_load')}
              </button>
            )}
          </div>
        ) : filteredAndSorted.length === 0 ? (
          <div className="h-44 flex flex-col items-center justify-center text-center p-4 text-[var(--text-muted)]">
            <CheckCircle2 className="w-8 h-8 text-[var(--accent-healthy)] mb-2" aria-hidden="true" />
            <p className="text-xs font-bold uppercase text-[var(--text-main)]">{t('queue.empty_title')}</p>
            <p className="text-xs text-[var(--text-muted)] mt-1">
              {t('queue.empty_desc')}
            </p>
          </div>
        ) : (
          filteredAndSorted.map((inc, index) => {
            const keyId = inc.uuid || `${inc.senderId || 'sos'}-${inc.timestamp || index}`;
            const isSelected = selectedId === inc.uuid;
            const isUnread = inc.uuid && unreadIds.has(inc.uuid);
            const isResolved = ['RESOLVED', 'CLOSED'].includes((inc.status || '').toUpperCase());
            const sevMeta = getSeverityMeta(inc.severity, t);
            const SevIcon = sevMeta.Icon;
            const latNum = Number(inc.latitude);
            const lonNum = Number(inc.longitude);
            const hasCoords =
              inc.latitude !== null &&
              inc.latitude !== undefined &&
              inc.latitude !== '' &&
              inc.longitude !== null &&
              inc.longitude !== undefined &&
              inc.longitude !== '' &&
              Number.isFinite(latNum) &&
              Number.isFinite(lonNum) &&
              (latNum !== 0 || lonNum !== 0);
            const hopCount = inc.hopCount || 0;
            const originChannel = inc.originChannel || (hopCount > 0 ? 'MESH_RELAY' : 'DIRECT_CLOUD');
            const relayLabel = inc.relayDeviceId || inc.gatewayDeviceId;
            const chain = statusChains[inc.uuid];
            const showChain = expandedChainId === inc.uuid;
            const ackInfo = acknowledgedMap[inc.uuid];

            return (
              <article
                key={keyId}
                data-testid={`incident-card-${inc.uuid || index}`}
                className={`incident-card-enter rounded border transition-all ${sevMeta.borderClass} ${
                  isSelected
                    ? 'bg-[var(--bg-panel)] border-[var(--accent-blue)] ring-1 ring-[var(--accent-blue)]'
                    : isUnread
                    ? 'bg-[var(--bg-panel)]/70 border-red-500'
                    : 'bg-[var(--bg-void)] border-[var(--border-tactical)]'
                }`}
              >
                <button
                  type="button"
                  onClick={() => onSelect && onSelect(inc)}
                  className="w-full text-left p-3 space-y-2 focus:outline-none"
                >
                  {/* Top Row */}
                  <div className="flex items-start justify-between gap-2">
                    <div className="flex items-center gap-1.5 flex-wrap">
                      <span className={`px-2 py-0.5 text-[11px] font-bold rounded border inline-flex items-center gap-1 ${sevMeta.badgeClass}`}>
                        <SevIcon className="w-3.5 h-3.5 shrink-0" aria-hidden="true" />
                        <span>{sevMeta.label}</span>
                      </span>
                      {isUnread && (
                        <span className="px-1.5 py-0.5 text-[11px] font-extrabold rounded bg-red-600 text-white">
                          {t('queue.badge_new')}
                        </span>
                      )}
                      <span className="text-[11px] font-mono font-bold text-[var(--text-main)] uppercase">
                        {inc.emergencyType || 'SOS'}
                      </span>
                    </div>

                    <div className="flex items-center gap-1 text-[11px] text-[var(--text-muted)] font-mono shrink-0">
                      <Clock className="w-3.5 h-3.5" aria-hidden="true" />
                      <span>{formatTime(inc.timestamp)}</span>
                    </div>
                  </div>

                  {/* Message */}
                  <p className="text-xs text-[var(--text-main)] font-medium leading-snug">
                    {formatIncidentMessage(inc.message)}
                  </p>

                  {/* Sender & Provenance Row */}
                  <div className="flex items-center justify-between gap-2 flex-wrap text-[11px]">
                    <div className="flex items-center gap-1 text-[var(--text-muted)] font-mono truncate">
                      <UserCheck className="w-3.5 h-3.5 text-[var(--accent-cyan)] shrink-0" aria-hidden="true" />
                      <span className="truncate font-semibold">
                        {inc.senderName || inc.senderId || t('queue.unknown_node')}
                      </span>
                    </div>

                    <div className="flex items-center gap-1.5 flex-wrap">
                      <span
                        data-testid="hop-badge"
                        className={`px-2 py-0.5 rounded text-[11px] font-mono font-semibold border ${
                          hopCount > 0
                            ? 'bg-sky-950/80 text-sky-100 border-sky-500'
                            : 'bg-[var(--bg-surface)] text-[var(--text-main)] border-[var(--border-tactical)]'
                        }`}
                      >
                        {hopCount > 0 ? t('queue.hop_count', { count: hopCount }) : t('queue.direct_rf')}
                      </span>
                      <span
                        data-testid="provenance-badge"
                        className="px-2 py-0.5 rounded text-[11px] font-mono border border-[var(--border-tactical)] bg-[var(--bg-surface)] text-[var(--text-muted)] inline-flex items-center gap-1"
                      >
                        <Radio className="w-3 h-3 text-[var(--accent-cyan)]" aria-hidden="true" />
                        <span>
                          {originChannel === 'MESH_RELAY'
                            ? `${t('queue.mesh_relay')}${relayLabel ? ` (${relayLabel.slice(0, 10)})` : ''}`
                            : t('queue.direct_cloud')}
                        </span>
                      </span>
                    </div>
                  </div>

                  {/* Location & Status Row */}
                  <div className="flex items-center justify-between gap-2 pt-1.5 border-t border-[var(--border-tactical)] text-[11px] font-mono">
                    {hasCoords ? (
                      <span className="text-[var(--accent-healthy)] inline-flex items-center gap-1 font-semibold">
                        <Navigation className="w-3.5 h-3.5" aria-hidden="true" />
                        <span>{latNum.toFixed(4)}, {lonNum.toFixed(4)}</span>
                      </span>
                    ) : (
                      <span className="text-amber-400 inline-flex items-center gap-1 font-semibold">
                        <AlertTriangle className="w-3.5 h-3.5" aria-hidden="true" />
                        <span>{t('queue.location_unavailable')}</span>
                      </span>
                    )}
                    <div className="flex items-center gap-1.5 flex-wrap">
                      {ackInfo && (
                        <span
                          data-testid={`ack-badge-${inc.uuid || index}`}
                          className="px-1.5 py-0.5 rounded bg-emerald-950/70 border border-emerald-500/60 text-emerald-200 text-[10px] font-bold"
                        >
                          ACK: {ackInfo.acknowledged_by} @ {formatTime(ackInfo.acknowledged_at)}
                        </span>
                      )}
                      <span className="px-2 py-0.5 rounded bg-[var(--bg-surface)] border border-[var(--border-tactical)] text-[var(--text-main)] font-bold uppercase">
                        {inc.status || 'REPORTED'}
                      </span>
                    </div>
                  </div>
                </button>

                {/* Action Bar (>= 44px touch targets) */}
                <div className="px-3 pb-2.5 flex items-center gap-1.5 flex-wrap">
                  {canTriage && !isResolved && onAcknowledgeClick && (
                    <button
                      type="button"
                      data-testid={`ack-btn-${inc.uuid || index}`}
                      onClick={() => onAcknowledgeClick(inc)}
                      className="min-h-[44px] px-2.5 py-1 bg-sky-800 hover:bg-sky-700 text-white rounded text-xs font-bold"
                    >
                      {t('queue.ack_btn')}
                    </button>
                  )}
                  {canDispatch && !isResolved && (
                    <button
                      type="button"
                      onClick={() => onDispatchClick && onDispatchClick(inc, 'assign')}
                      className="min-h-[44px] px-3 py-1 bg-[var(--accent-blue)] hover:opacity-95 text-white rounded text-xs font-bold"
                    >
                      {t('queue.dispatch_btn')}
                    </button>
                  )}
                  <button
                    type="button"
                    data-testid={`chain-btn-${inc.uuid || index}`}
                    onClick={() => toggleChain(inc.uuid)}
                    className="min-h-[44px] px-2.5 py-1 bg-[var(--bg-surface)] hover:bg-[var(--bg-panel-hover)] text-[var(--text-main)] border border-[var(--border-tactical)] rounded text-xs font-semibold inline-flex items-center gap-1"
                  >
                    <GitBranch className="w-3.5 h-3.5" aria-hidden="true" />
                    <span>{t('queue.chain_btn')}</span>
                  </button>
                  {canTriage && !isResolved && onEscalateClick && (
                    <button
                      type="button"
                      onClick={() => onEscalateClick(inc)}
                      className="min-h-[44px] px-2.5 py-1 bg-amber-700 hover:bg-amber-600 text-white rounded text-xs font-bold inline-flex items-center gap-1"
                    >
                      <ArrowUpRight className="w-3.5 h-3.5" aria-hidden="true" />
                      <span>{t('queue.escalate_btn')}</span>
                    </button>
                  )}
                  {canClose && !isResolved && onCloseClick && (
                    <button
                      type="button"
                      onClick={() => onCloseClick(inc)}
                      className="min-h-[44px] px-2.5 py-1 bg-emerald-700 hover:bg-emerald-600 text-white rounded text-xs font-bold"
                    >
                      {t('queue.close_btn')}
                    </button>
                  )}
                </div>

                {/* Expandable 6-Step Incident Status Chain */}
                {showChain && (
                  <div
                    data-testid={`status-chain-${inc.uuid}`}
                    className="mx-3 mb-3 p-2.5 rounded border border-[var(--border-tactical)] bg-[var(--bg-surface)] text-xs space-y-2"
                  >
                    <div className="font-bold text-[11px] uppercase tracking-wider text-[var(--accent-cyan)]">
                      {t('queue.chain_title')}
                    </div>
                    {!chain ? (
                      <div className="text-[11px] text-[var(--text-muted)]">{t('queue.chain_loading')}</div>
                    ) : (
                      <ol className="grid grid-cols-2 sm:grid-cols-3 gap-2">
                        {(chain.steps || []).map((step) => (
                          <li
                            key={step.key}
                            className={`p-2 rounded border text-[11px] ${
                              step.completed
                                ? 'border-emerald-500/60 bg-emerald-950/40 text-emerald-100'
                                : 'border-[var(--border-tactical)] bg-[var(--bg-void)] text-[var(--text-muted)]'
                            }`}
                          >
                            <div className="font-bold">{step.label}</div>
                            <div className="font-mono text-[10px]">
                              {step.timestamp ? formatTime(step.timestamp) : t('queue.pending')}
                            </div>
                          </li>
                        ))}
                      </ol>
                    )}
                  </div>
                )}
              </article>
            );
          })
        )}
      </div>
    </aside>
  );
}
