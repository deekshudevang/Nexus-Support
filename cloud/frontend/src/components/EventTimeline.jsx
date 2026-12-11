import React, { useState, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { Activity, RefreshCw, ChevronUp, ChevronDown, Clock, ShieldCheck, Bug } from 'lucide-react';
import { formatPayload, groupAndSortEvents } from '../utils/payloadFormatter';
import '../i18n';

/** @param {Record<string, any>} props */
export default function EventTimeline({ streamEvents = [], lastSeq = 0, onTriggerReplay, debugMode = import.meta.env.DEV }) {
  const { t } = useTranslation();
  const [isExpanded, setIsExpanded] = useState(false);
  const [showRawDebug, setShowRawDebug] = useState(false);
  const [groupByIncident, setGroupByIncident] = useState(false);

  const { ordered } = useMemo(
    () => groupAndSortEvents(streamEvents, { order: 'DESC' }),
    [streamEvents]
  );

  const displayedEvents = useMemo(() => {
    const sliced = ordered.slice(0, 50);
    if (!groupByIncident) return sliced;
    return [...sliced].sort((a, b) =>
      String(a.aggregate_id || '').localeCompare(String(b.aggregate_id || '')) ||
      Number(b.occurred_at || 0) - Number(a.occurred_at || 0)
    );
  }, [ordered, groupByIncident]);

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
            {t('timeline.title')}
          </span>
          <span className="px-2 py-0.5 bg-[var(--bg-panel)] text-[var(--accent-cyan)] border border-[var(--border-tactical)] rounded text-[11px] font-mono shrink-0">
            SEQ #{lastSeq}
          </span>
          {isExpanded ? <ChevronDown className="w-4 h-4 ml-auto" /> : <ChevronUp className="w-4 h-4 ml-auto" />}
        </button>

        {streamEvents.length > 0 && (
          <span className="hidden sm:inline-flex items-center gap-1 text-[11px] text-[var(--accent-healthy)] font-mono">
            <ShieldCheck className="w-3.5 h-3.5" aria-hidden="true" />
            <span>{t('timeline.buffered', { count: streamEvents.length })}</span>
          </span>
        )}
      </div>

      {isExpanded && (
        <div className="h-52 overflow-y-auto bg-[var(--bg-void)] border-t border-[var(--border-tactical)] p-2.5 space-y-1.5">
          <div className="flex items-center justify-between gap-2 pb-1.5 mb-1 border-b border-[var(--border-tactical)] flex-wrap">
            <span className="text-[11px] text-[var(--text-muted)] font-mono">
              {t('timeline.replay_from', { seq: lastSeq })}
            </span>
            <div className="flex items-center gap-2 flex-wrap">
              <button
                type="button"
                onClick={() => setGroupByIncident(!groupByIncident)}
                className="min-h-[44px] px-2.5 py-1 bg-[var(--bg-panel)] hover:bg-[var(--bg-panel-hover)] text-[var(--text-main)] border border-[var(--border-tactical)] rounded text-xs font-semibold"
              >
                {groupByIncident ? t('timeline.sort_time') : t('timeline.group_incident')}
              </button>
              {debugMode && (
                <button
                  type="button"
                  onClick={() => setShowRawDebug(!showRawDebug)}
                  className="min-h-[44px] px-2.5 py-1 bg-[var(--bg-panel)] hover:bg-[var(--bg-panel-hover)] text-[var(--text-muted)] border border-[var(--border-tactical)] rounded text-xs font-mono inline-flex items-center gap-1"
                >
                  <Bug className="w-3.5 h-3.5" aria-hidden="true" />
                  <span>{showRawDebug ? t('timeline.hide_raw') : t('timeline.debug_raw')}</span>
                </button>
              )}
              <button
                type="button"
                onClick={onTriggerReplay}
                className="min-h-[44px] px-3 py-1 bg-[var(--bg-panel)] hover:bg-[var(--bg-panel-hover)] text-[var(--accent-cyan)] border border-[var(--border-tactical)] rounded text-xs font-bold flex items-center gap-1.5"
              >
                <RefreshCw className="w-3.5 h-3.5" aria-hidden="true" />
                <span>{t('timeline.trigger_replay')}</span>
              </button>
            </div>
          </div>

          {displayedEvents.length === 0 ? (
            <div className="text-center py-6 text-xs text-[var(--text-dim)] font-mono">
              {t('timeline.empty')}
            </div>
          ) : (
            displayedEvents.map((ev, idx) => {
              const formatted = formatPayload(ev.payload, ev.event_type || ev.type);
              return (
                <div
                  key={`${ev.stream_seq}-${ev.event_id || idx}`}
                  className="flex items-start justify-between gap-3 p-2 bg-[var(--bg-surface)] border border-[var(--border-tactical)] rounded text-xs"
                >
                  <div className="flex items-start gap-2.5 min-w-0 flex-1">
                    <span className="font-mono text-[11px] text-[var(--accent-cyan)] font-bold shrink-0">
                      #{ev.stream_seq}
                    </span>
                    <div className="min-w-0 flex-1">
                      <div className="flex items-center gap-1.5 flex-wrap">
                        <span className="font-bold text-[var(--text-main)] uppercase">
                          {formatted.title}
                        </span>
                        <span className="px-1.5 py-0.5 rounded bg-[var(--bg-panel)] text-[10px] font-mono text-[var(--accent-cyan)]">
                          {formatted.label}
                        </span>
                        <span className="text-[var(--text-dim)] font-mono">
                          [{(ev.aggregate_id || '').substring(0, 12)}]
                        </span>
                      </div>
                      <p className="text-[11px] text-[var(--text-muted)] mt-0.5">
                        {formatted.summary}
                      </p>
                      {debugMode && showRawDebug && formatted.rawJson && (
                        <details className="mt-1">
                          <summary className="cursor-pointer text-[10px] font-mono text-[var(--text-dim)]">
                            {t('timeline.debug_summary')}
                          </summary>
                          <pre className="mt-1 p-1.5 bg-[var(--bg-void)] rounded text-[10px] font-mono overflow-x-auto">
                            {formatted.rawJson}
                          </pre>
                        </details>
                      )}
                    </div>
                  </div>
                  <div className="flex items-center gap-1 text-[11px] text-[var(--text-dim)] font-mono shrink-0">
                    <Clock className="w-3 h-3" aria-hidden="true" />
                    <span>{formatTime(ev.occurred_at)}</span>
                  </div>
                </div>
              );
            })
          )}
        </div>
      )}
    </div>
  );
}
