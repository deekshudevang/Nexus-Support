import React, { useEffect, useState } from 'react';
import { WifiOff, RefreshCw, Clock } from 'lucide-react';
import { useTranslation } from 'react-i18next';
import type { WsConnectionStatus } from '../types/tactical';
import { formatStaleAge } from '../utils/offlineSnapshot';

export interface StaleDataBannerProps {
  isOnline: boolean;
  isOfflineSnapshot: boolean;
  wsStatus: WsConnectionStatus;
  queueError: string | null;
  lastSyncedAtMs: number | null;
  cachedIncidentCount: number;
  isSyncing?: boolean;
  onRetry: () => void;
}

export default function StaleDataBanner({
  isOnline,
  isOfflineSnapshot,
  wsStatus,
  queueError,
  lastSyncedAtMs,
  cachedIncidentCount,
  isSyncing = false,
  onRetry,
}: StaleDataBannerProps): React.ReactElement | null {
  const { t } = useTranslation();
  const [nowMs, setNowMs] = useState(() => Date.now());

  const isDegraded =
    !isOnline || isOfflineSnapshot || Boolean(queueError) || (wsStatus !== 'LIVE' && lastSyncedAtMs !== null);

  useEffect(() => {
    if (!isDegraded) return undefined;
    const id = setInterval(() => setNowMs(Date.now()), 10_000);
    return () => clearInterval(id);
  }, [isDegraded]);

  if (!isDegraded) return null;

  const isOffline = !isOnline || isOfflineSnapshot;
  const ageLabel = formatStaleAge(lastSyncedAtMs, nowMs);
  const syncedTimeLabel = lastSyncedAtMs
    ? new Date(lastSyncedAtMs).toLocaleTimeString([], { hour12: false })
    : '--:--:--';

  const statusReason = isOffline
    ? t('resilience.offline_mode')
    : queueError
      ? t('resilience.sync_degraded')
      : t('resilience.stream_reconnecting', { status: wsStatus });

  return (
    <div
      role="status"
      aria-live="polite"
      data-testid="stale-data-banner"
      className={`no-print px-3 sm:px-4 py-2 border-b flex items-center justify-between gap-3 flex-wrap text-xs font-mono ${
        isOffline
          ? 'bg-[var(--accent-sos)]/15 border-[var(--accent-sos)]/60 text-[var(--text-main)]'
          : 'bg-amber-500/15 border-amber-500/50 text-[var(--text-main)]'
      }`}
    >
      <div className="flex items-center gap-2 min-w-0 flex-wrap">
        <WifiOff className="w-4 h-4 shrink-0 text-[var(--accent-sos)]" aria-hidden="true" />
        <span className="font-bold uppercase tracking-wider">{statusReason}</span>
        <span className="text-[var(--text-muted)]">|</span>
        <span className="inline-flex items-center gap-1 tabular-nums text-[var(--text-muted)]">
          <Clock className="w-3.5 h-3.5 shrink-0" aria-hidden="true" />
          <span>{t('resilience.last_synced', { age: ageLabel, time: syncedTimeLabel })}</span>
        </span>
        <span className="text-[var(--text-muted)]">|</span>
        <span className="tabular-nums text-[var(--text-muted)]">
          {t('resilience.cached_count', { count: cachedIncidentCount })}
        </span>
      </div>

      <button
        type="button"
        data-testid="stale-retry-btn"
        onClick={onRetry}
        disabled={isSyncing}
        className="min-h-[36px] px-3 py-1 rounded border border-[var(--border-tactical)] bg-[var(--bg-panel)] hover:border-[var(--accent-cyan)] font-bold uppercase tracking-wider inline-flex items-center gap-1.5 disabled:opacity-50"
      >
        <RefreshCw className={`w-3.5 h-3.5 ${isSyncing ? 'animate-spin' : ''}`} aria-hidden="true" />
        <span>{t('resilience.retry_sync')}</span>
      </button>
    </div>
  );
}
