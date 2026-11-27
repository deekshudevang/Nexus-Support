import React, { useEffect, useState } from 'react';
import {
  ShieldAlert,
  Clock,
  Volume2,
  VolumeX,
  LogOut,
  RefreshCw,
  Activity,
  Radio,
  AlertTriangle,
  Sun,
  Moon,
  BellRing
} from 'lucide-react';
import { markUserGesture } from '../sound';

export default function TopHUD({
  wsStatus,
  reconnectAttempt = 0,
  nextRetrySeconds = 0,
  lastUpdatedAt = null,
  alertFeed = { configured: false, status: 'UNCONFIGURED', alerts: [] },
  soundEnabled,
  setSoundEnabled,
  onLogout,
  onRefresh,
  activeNodesCount = 0,
  totalNodesCount = 0,
  sunlightMode = false,
  onToggleSunlightMode,
  hasCriticalAlert = false,
}) {
  const [zuluTime, setZuluTime] = useState('');

  useEffect(() => {
    const updateZulu = () => {
      const now = new Date();
      setZuluTime(now.toISOString().replace('T', ' ').substring(0, 19) + ' UTC');
    };
    updateZulu();
    const interval = setInterval(updateZulu, 1000);
    return () => clearInterval(interval);
  }, []);

  const lastUpdateStr = lastUpdatedAt
    ? new Date(lastUpdatedAt).toLocaleTimeString()
    : 'Never';

  const isStale = wsStatus !== 'OPEN';

  return (
    <>
      <header className="bg-[#111827] border-b border-[#334155] flex flex-wrap justify-between items-center gap-2 w-full px-3 min-h-[52px] py-1.5 z-50 shrink-0">
        {/* Brand Anchor */}
        <div className="flex items-center gap-2 min-w-0">
          <ShieldAlert className="w-5 h-5 text-[#f87171] shrink-0" aria-hidden="true" />
          <span className="font-bold tracking-tight text-[#f8fafc] text-xs sm:text-sm md:text-base uppercase font-sans truncate">
            MESHLINK COMMAND // INCIDENT DISPATCH
          </span>
        </div>

        {/* Tactical Telemetry & Controls */}
        <div className="flex items-center gap-1.5 sm:gap-2 flex-wrap">
          <div className="flex lg:hidden items-center gap-1 text-[#34d399] font-mono text-[11px] font-semibold bg-[#1e293b] px-2 py-1.5 rounded border border-[#475569]">
            <Activity className="w-3.5 h-3.5" aria-hidden="true" />
            <span>N: {activeNodesCount}/{totalNodesCount}</span>
          </div>
          <div className="hidden lg:flex items-center gap-2 text-[#cbd5e1] font-sans text-xs bg-[#1e293b] px-2.5 py-1.5 rounded border border-[#475569]">
            <span className="flex items-center gap-1.5 text-[#34d399] font-semibold">
              <Activity className="w-3.5 h-3.5" aria-hidden="true" />
              <span>NODES: {activeNodesCount}/{totalNodesCount} ONLINE</span>
            </span>
            <span className="text-[#475569]" aria-hidden="true">|</span>
            <span className="flex items-center gap-1 text-[#38bdf8] font-semibold">
              <Radio className="w-3.5 h-3.5" aria-hidden="true" />
              <span>{wsStatus === 'OPEN' ? 'GATEWAY LIVE' : 'GATEWAY DISCONNECTED'}</span>
            </span>
          </div>

          {/* Connection Status & Backoff Badge */}
          <div
            data-testid="ws-status-badge"
            role="status"
            className={`flex items-center gap-1.5 px-2.5 py-1.5 font-mono text-[11px] font-semibold rounded border ${
              wsStatus === 'OPEN'
                ? 'bg-[#064e3b] text-[#a7f3d0] border-[#059669]'
                : wsStatus === 'CONNECTING'
                ? 'bg-[#451a03] text-[#fde68a] border-[#b45309]'
                : 'bg-[#450a0a] text-[#fecaca] border-[#dc2626]'
            }`}
          >
            <span
              className={`w-2 h-2 rounded-full inline-block ${
                wsStatus === 'OPEN'
                  ? 'bg-[#34d399]'
                  : wsStatus === 'CONNECTING'
                  ? 'bg-[#fbbf24]'
                  : 'bg-[#f87171]'
              }`}
              aria-hidden="true"
            />
            <span>
              {wsStatus === 'OPEN'
                ? 'WSS LIVE'
                : wsStatus === 'CONNECTING'
                ? `WSS SYNCING${reconnectAttempt > 0 ? ` (#${reconnectAttempt})` : ''}`
                : `WSS OFFLINE${nextRetrySeconds > 0 ? ` (RETRY ${nextRetrySeconds}s)` : ''}`}
            </span>
          </div>

          {hasCriticalAlert && (
            <div
              data-testid="visual-alert-beacon"
              role="status"
              className="flex items-center gap-1 px-2.5 py-1.5 bg-[#450a0a] text-[#fecaca] border border-[#dc2626] rounded text-[11px] font-bold sos-pulsing"
              title="Critical SOS incident active"
            >
              <BellRing className="w-3.5 h-3.5 text-[#f87171]" aria-hidden="true" />
              <span>ALERT</span>
            </div>
          )}

          {onToggleSunlightMode && (
            <button
              type="button"
              onClick={() => {
                markUserGesture();
                onToggleSunlightMode();
              }}
              className="min-h-[44px] min-w-[44px] p-2 bg-[#1e293b] hover:bg-[#334155] text-[#f8fafc] rounded border border-[#475569] flex items-center justify-center"
              title={sunlightMode ? 'Switch to Dark Slate Mode' : 'Switch to Sunlight High-Contrast Mode'}
              aria-label="Toggle sunlight mode"
            >
              {sunlightMode ? (
                <Moon className="w-4 h-4 text-[#fbbf24]" aria-hidden="true" />
              ) : (
                <Sun className="w-4 h-4 text-[#38bdf8]" aria-hidden="true" />
              )}
            </button>
          )}

          <button
            type="button"
            onClick={() => {
              markUserGesture();
              setSoundEnabled(!soundEnabled);
            }}
            className="min-h-[44px] min-w-[44px] p-2 bg-[#1e293b] hover:bg-[#334155] text-[#f8fafc] rounded border border-[#475569] flex items-center justify-center"
            title={soundEnabled ? 'Mute Alert Sirens' : 'Enable Alert Sirens'}
            aria-label="Toggle siren audio"
            aria-pressed={soundEnabled}
          >
            {soundEnabled ? (
              <Volume2 className="w-4 h-4 text-[#38bdf8]" aria-hidden="true" />
            ) : (
              <VolumeX className="w-4 h-4 text-[#94a3b8]" aria-hidden="true" />
            )}
          </button>

          {onRefresh && (
            <button
              type="button"
              onClick={() => {
                markUserGesture();
                onRefresh();
              }}
              className="min-h-[44px] min-w-[44px] p-2 bg-[#1e293b] hover:bg-[#334155] text-[#f8fafc] rounded border border-[#475569] flex items-center justify-center"
              title="Force Roster & Incident Sync"
              aria-label="Sync roster"
            >
              <RefreshCw className="w-4 h-4 text-[#38bdf8]" aria-hidden="true" />
            </button>
          )}

          <button
            type="button"
            data-testid="logout-button"
            onClick={onLogout}
            className="min-h-[44px] flex items-center gap-1.5 bg-[#1e293b] hover:bg-[#991b1b] text-[#f8fafc] px-3 py-2 rounded font-medium text-xs border border-[#475569] hover:border-[#dc2626]"
            title="Terminate Tactical Session"
          >
            <LogOut className="w-3.5 h-3.5 text-[#f87171]" aria-hidden="true" />
            <span className="hidden sm:inline font-semibold">SIGN OUT</span>
          </button>
        </div>
      </header>

      {/* Stale-Data Reconnect Warning Banner */}
      {isStale && (
        <div
          data-testid="stale-data-banner"
          role="status"
          className="bg-[#451a03] border-b border-[#b45309] px-3 py-1 flex flex-wrap items-center justify-between text-xs text-[#fde68a]"
        >
          <div className="flex items-center gap-2 font-semibold">
            <AlertTriangle className="w-3.5 h-3.5 text-[#fbbf24]" aria-hidden="true" />
            <span>
              Real-time stream disconnected — displayed data may be stale (Attempt #{reconnectAttempt}
              {nextRetrySeconds > 0 ? `, next retry in ${nextRetrySeconds}s` : ''})
            </span>
          </div>
          <span className="font-mono text-[11px]">Last update: {lastUpdateStr}</span>
        </div>
      )}

      {/* Honest CAP Alert Feed / Broadcast Ticker */}
      <section className="bg-[#0f172a] border-b border-[#334155] px-3 py-1 flex flex-wrap sm:flex-nowrap items-center justify-between gap-2 text-xs font-sans shrink-0">
        <div className="flex items-center gap-2 shrink-0">
          <div className="flex items-center gap-1.5 px-2 py-0.5 bg-[#1e293b] text-[#f8fafc] rounded border border-[#475569]">
            <span className="w-2 h-2 rounded-full bg-[#34d399] inline-block" aria-hidden="true" />
            <span className="text-[10px] tracking-wider font-bold uppercase">
              FEED: {alertFeed?.status || 'UNCONFIGURED'}
            </span>
          </div>
        </div>

        <div
          data-testid="broadcast-ticker"
          className="min-w-0 flex-1 overflow-hidden bg-[#0b0f19] px-2.5 py-0.5 rounded border border-[#334155] flex items-center text-xs"
        >
          <div className="flex items-center gap-1 text-[#fbbf24] font-semibold whitespace-nowrap shrink-0">
            <AlertTriangle className="w-3.5 h-3.5" aria-hidden="true" />
            <span>CAP FEED:</span>
          </div>
          <div
            className="min-w-0 flex-1 truncate pl-2 text-[#cbd5e1] font-mono text-[11px]"
            title={
              alertFeed?.alerts?.length > 0
                ? alertFeed.alerts.map((a) => `[${a.severity}] ${a.headline}`).join(' // ')
                : undefined
            }
          >
            {!alertFeed?.configured ? (
              <span>No alert feed configured</span>
            ) : alertFeed.alerts && alertFeed.alerts.length > 0 ? (
              <span>
                {alertFeed.alerts.map((a) => `[${a.severity}] ${a.headline}`).join(' // ')}
              </span>
            ) : alertFeed.status === 'UNREACHABLE' ? (
              <span>Configured CAP feed unreachable (offline or timeout)</span>
            ) : (
              <span>Configured CAP feed active — 0 active alerts</span>
            )}
          </div>
        </div>

        <div className="hidden xl:flex items-center gap-1.5 text-[#cbd5e1] font-mono">
          <Clock className="w-3.5 h-3.5 text-[#38bdf8]" aria-hidden="true" />
          <span className="text-[#f8fafc] font-semibold text-xs">{zuluTime}</span>
        </div>
      </section>
    </>
  );
}
