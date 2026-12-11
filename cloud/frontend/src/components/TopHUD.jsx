import React, { useEffect, useRef, useState } from 'react';
import {
  ShieldAlert,
  Radio,
  Users,
  AlertTriangle,
  Wifi,
  WifiOff,
  LogOut,
  RefreshCw,
  Volume2,
  VolumeX,
  Sun,
  Moon,
  Bell,
  Activity,
  ServerCog,
  FileText,
  Layers,
  ClipboardList,
  Timer,
  Languages,
} from 'lucide-react';
import { can, hasAnyPermission } from '../utils/permissions';
import { SUPPORTED_LOCALES, t } from '../i18n';

function CountUpNumber({ value = 0 }) {
  const numeric = Number(value) || 0;
  const [display, setDisplay] = useState(numeric);
  const displayRef = useRef(numeric);

  useEffect(() => {
    const prefersReduced =
      typeof window !== 'undefined' &&
      typeof window.matchMedia === 'function' &&
      window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    const start = displayRef.current;
    if (prefersReduced || start === numeric) {
      displayRef.current = numeric;
      setDisplay(numeric);
      return undefined;
    }
    const diff = numeric - start;
    const steps = 6;
    let frame = 0;
    const timer = setInterval(() => {
      frame += 1;
      if (frame >= steps) {
        displayRef.current = numeric;
        setDisplay(numeric);
        clearInterval(timer);
      } else {
        const val = Math.round(start + (diff * frame) / steps);
        displayRef.current = val;
        setDisplay(val);
      }
    }, 30);
    return () => clearInterval(timer);
  }, [numeric]);

  return <>{display}</>;
}

/** @param {Record<string, any>} props */
export default function TopHUD({
  wsStatus,
  activeIncidentCount,
  unreadSosCount = 0,
  onClearUnread,
  activeNodesCount,
  totalNodesCount,
  onRefresh,
  onLogout,
  soundEnabled,
  onToggleSound,
  theme = 'dark',
  onToggleTheme,
  activeWorkspace = 'OPS',
  onSelectWorkspace,
  actor = null,
  adminHealth = null,
  isSyncing = false,
  muteRemainingSec = 0,
  onToggleMuteTimer,
  locale = 'en',
  onToggleLocale,
  onSelectLocale,
}) {
  const isLive = wsStatus === 'LIVE';
  const dbHealthy = !adminHealth || adminHealth.database_status === 'ok';
  const roleLabel = (actor?.role || 'commander').toUpperCase();
  const canViewAdmin = hasAnyPermission(actor, ['responder:manage', 'user:manage']);
  const canViewAudit = can(actor, 'audit:read');

  const statusText = !isLive
    ? t('status.lost', locale)
    : !dbHealthy
    ? t('status.db_degraded', locale)
    : t('status.ok', locale);

  const workspaceTabs = [
    { id: 'OPS', label: t('nav.ops', locale), icon: Layers, visible: true },
    { id: 'HANDOVER', label: t('nav.handover', locale), icon: ClipboardList, visible: true },
    { id: 'HEALTH', label: t('nav.health', locale), icon: Activity, visible: true },
    { id: 'ADMIN', label: t('nav.admin', locale), icon: ServerCog, visible: canViewAdmin },
    { id: 'AUDIT', label: t('nav.audit', locale), icon: FileText, visible: canViewAudit },
  ].filter((tabItem) => tabItem.visible);

  return (
    <header className="no-print flex flex-col bg-[var(--bg-surface)] border-b border-[var(--border-tactical)] shrink-0 z-40">
      {/* Main Command Bar */}
      <div className="min-h-12 px-3 sm:px-4 py-1.5 flex items-center justify-between gap-2 flex-wrap">
        {/* Brand & Title */}
        <div className="flex items-center gap-2 sm:gap-3 min-w-0">
          <div className="p-1.5 bg-[var(--accent-sos)]/15 border border-[var(--accent-sos)]/50 rounded flex items-center justify-center shrink-0">
            <ShieldAlert className="w-5 h-5 text-[var(--accent-sos)]" aria-hidden="true" />
          </div>
          <div className="min-w-0">
            <h1 className="font-bold text-xs sm:text-sm tracking-wide text-[var(--text-main)] truncate">
              {t('hud.title', locale)}
            </h1>
            <div className="text-[11px] text-[var(--text-dim)] font-mono flex items-center gap-2">
              <span className="truncate">{t('hud.role', locale, { role: roleLabel })}</span>
              <span className="hidden md:inline">| {t('hud.stream', locale, { status: wsStatus })}</span>
            </div>
          </div>

          {/* Desktop Workspace Navigation */}
          {onSelectWorkspace && (
            <nav aria-label={t('hud.primary_nav_aria', locale)} className="hidden lg:flex items-center gap-1 ml-2 bg-[var(--bg-void)] p-1 rounded border border-[var(--border-tactical)]">
              {workspaceTabs.map((tab) => {
                const Icon = tab.icon;
                const active = activeWorkspace === tab.id;
                return (
                  <button
                    key={tab.id}
                    type="button"
                    data-testid={`nav-tab-${tab.id.toLowerCase()}`}
                    onClick={() => onSelectWorkspace(tab.id)}
                    className={`min-h-[44px] px-2.5 py-1 rounded text-[11px] font-bold flex items-center gap-1.5 transition-colors ${
                      active
                        ? 'bg-[var(--accent-blue)] text-white'
                        : 'text-[var(--text-muted)] hover:bg-[var(--bg-panel)]'
                    }`}
                  >
                    <Icon className="w-3.5 h-3.5" aria-hidden="true" />
                    <span>{tab.label}</span>
                  </button>
                );
              })}
            </nav>
          )}
        </div>

        {/* Metrics & Controls */}
        <div className="flex items-center gap-1.5 sm:gap-2 flex-wrap justify-end">
          {/* Unread SOS Alert Counter */}
          <button
            type="button"
            data-testid="unread-sos-badge"
            onClick={onClearUnread}
            aria-label={t('hud.unread_sos_aria', locale, { count: unreadSosCount })}
            className={`min-h-[44px] px-2.5 py-1 rounded border text-xs font-mono font-bold flex items-center gap-1.5 ${
              unreadSosCount > 0
                ? 'bg-[var(--accent-sos)] text-white border-red-400 sos-pulsing'
                : 'bg-[var(--bg-panel)] text-[var(--text-muted)] border-[var(--border-tactical)]'
            }`}
          >
            <Bell className="w-3.5 h-3.5" aria-hidden="true" />
            <span>{t('hud.new_count', locale, { count: unreadSosCount })}</span>
          </button>

          {/* Active SOS */}
          <div className="hidden xl:flex items-center gap-1.5 px-2.5 min-h-[44px] rounded border border-[var(--border-tactical)] bg-[var(--bg-void)] text-xs">
            <AlertTriangle className="w-3.5 h-3.5 text-[var(--accent-sos)]" aria-hidden="true" />
            <span className="text-[var(--text-dim)]">{t('hud.active_label', locale)}</span>
            <span className="font-mono font-bold text-[var(--text-main)] tabular-nums">
              <CountUpNumber value={activeIncidentCount} />
            </span>
          </div>

          {/* Nodes Online */}
          <div className="hidden xl:flex items-center gap-1.5 px-2.5 min-h-[44px] rounded border border-[var(--border-tactical)] bg-[var(--bg-void)] text-xs">
            <Users className="w-3.5 h-3.5 text-[var(--accent-cyan)]" aria-hidden="true" />
            <span className="text-[var(--text-dim)]">{t('hud.nodes_label', locale)}</span>
            <span className="font-mono font-bold text-[var(--text-main)] tabular-nums">
              <CountUpNumber value={activeNodesCount} />/<CountUpNumber value={totalNodesCount} />
            </span>
          </div>

          {/* WebSocket Live Indicator */}
          <div
            data-testid="ws-status-badge"
            className={`min-h-[44px] flex items-center gap-1.5 px-2.5 py-1 rounded border text-xs font-mono font-semibold ${
              isLive
                ? 'bg-[var(--accent-healthy)]/15 text-[var(--accent-healthy)] border-[var(--accent-healthy)]/40'
                : 'bg-[var(--accent-sos)]/15 text-[var(--accent-sos)] border-[var(--accent-sos)]/40'
            }`}
          >
            {isLive ? <Wifi className="w-3.5 h-3.5" aria-hidden="true" /> : <WifiOff className="w-3.5 h-3.5" aria-hidden="true" />}
            <span>{isLive ? t('hud.wss_live', locale) : wsStatus}</span>
          </div>

          {/* Sunlight Contrast Toggle */}
          <button
            type="button"
            data-testid="theme-toggle"
            onClick={onToggleTheme}
            aria-label={theme === 'sunlight' ? t('hud.theme_dark_aria', locale) : t('hud.theme_sunlight_aria', locale)}
            title={theme === 'sunlight' ? t('hud.theme_dark', locale) : t('hud.theme_sunlight', locale)}
            className="min-h-[44px] min-w-[44px] px-2.5 rounded border border-[var(--border-tactical)] bg-[var(--bg-panel)] hover:bg-[var(--bg-panel-hover)] text-[var(--text-main)] flex items-center justify-center gap-1.5 text-xs font-semibold"
          >
            {theme === 'sunlight' ? <Moon className="w-4 h-4" aria-hidden="true" /> : <Sun className="w-4 h-4" aria-hidden="true" />}
            <span className="hidden sm:inline">{theme === 'sunlight' ? t('hud.theme_dark', locale) : t('hud.theme_sunlight', locale)}</span>
          </button>

          {/* Audio Toggle */}
          <button
            type="button"
            data-testid="audio-toggle"
            onClick={onToggleSound}
            aria-label={soundEnabled ? t('hud.audio_mute_aria', locale) : t('hud.audio_enable_aria', locale)}
            className="min-h-[44px] min-w-[44px] rounded border border-[var(--border-tactical)] bg-[var(--bg-panel)] hover:bg-[var(--bg-panel-hover)] text-[var(--text-main)] flex items-center justify-center"
          >
            {soundEnabled ? <Volume2 className="w-4 h-4 text-[var(--accent-healthy)]" aria-hidden="true" /> : <VolumeX className="w-4 h-4 text-[var(--text-dim)]" aria-hidden="true" />}
          </button>

          {/* Persistent 15m Alert Mute Timer */}
          {onToggleMuteTimer && (
            <button
              type="button"
              data-testid="mute-timer-button"
              onClick={onToggleMuteTimer}
              aria-label={
                muteRemainingSec > 0
                  ? t('hud.mute_timer_active_aria', locale, { minutes: Math.ceil(muteRemainingSec / 60) })
                  : t('hud.mute_timer_idle_aria', locale)
              }
              className={`min-h-[44px] px-2.5 rounded border text-xs font-mono font-bold flex items-center gap-1.5 ${
                muteRemainingSec > 0
                  ? 'border-amber-500 bg-amber-950/80 text-amber-100'
                  : 'border-[var(--border-tactical)] bg-[var(--bg-panel)] hover:bg-[var(--bg-panel-hover)] text-[var(--text-muted)]'
              }`}
            >
              <Timer className="w-3.5 h-3.5 shrink-0" aria-hidden="true" />
              <span>
                {muteRemainingSec > 0
                  ? t('hud.muted_label', locale, { minutes: Math.ceil(muteRemainingSec / 60) })
                  : t('hud.mute_15m', locale)}
              </span>
            </button>
          )}

          {/* Refresh */}
          <button
            type="button"
            data-testid="refresh-button"
            onClick={onRefresh}
            aria-label={t('hud.refresh_aria', locale)}
            className="min-h-[44px] min-w-[44px] rounded border border-[var(--border-tactical)] bg-[var(--bg-panel)] hover:bg-[var(--bg-panel-hover)] text-[var(--text-main)] flex items-center justify-center"
          >
            <RefreshCw className={`w-4 h-4 ${isSyncing ? 'animate-spin' : ''}`} aria-hidden="true" />
          </button>

          {/* Language Cycle + Direct 7-Locale Selector */}
          {onToggleLocale && (
            <div className="flex items-center gap-1">
              <button
                type="button"
                data-testid="locale-toggle"
                onClick={onToggleLocale}
                aria-label={t('hud.switch_language_aria', locale, { lang: locale.toUpperCase() })}
                className="min-h-[44px] px-2.5 rounded border border-[var(--border-tactical)] bg-[var(--bg-panel)] hover:bg-[var(--bg-panel-hover)] text-[var(--text-main)] text-xs font-mono font-bold flex items-center gap-1"
              >
                <Languages className="w-3.5 h-3.5" aria-hidden="true" />
                <span>{locale.toUpperCase()}</span>
              </button>
              {onSelectLocale && (
                <select
                  data-testid="locale-select"
                  aria-label={t('hud.select_language_aria', locale)}
                  value={locale}
                  onChange={(e) => onSelectLocale(e.target.value)}
                  className="hidden sm:block min-h-[44px] px-2 rounded border border-[var(--border-tactical)] bg-[var(--bg-panel)] text-[var(--text-main)] text-xs font-mono"
                >
                  {SUPPORTED_LOCALES.map((loc) => (
                    <option key={loc.code} value={loc.code}>
                      {loc.nativeName} ({loc.label})
                    </option>
                  ))}
                </select>
              )}
            </div>
          )}

          {/* Logout */}
          <button
            type="button"
            data-testid="logout-button"
            onClick={onLogout}
            aria-label={t('hud.logout_aria', locale)}
            className="min-h-[44px] px-3 rounded border border-[var(--accent-sos)]/60 bg-[var(--accent-sos)]/15 hover:bg-[var(--accent-sos)]/25 text-[var(--accent-sos)] text-xs font-bold flex items-center gap-1.5"
          >
            <LogOut className="w-3.5 h-3.5" aria-hidden="true" />
            <span className="hidden sm:inline">{t('hud.exit', locale)}</span>
          </button>
        </div>
      </div>

      {/* Prominent Connection Lost Banner */}
      {(!isLive || !dbHealthy) && (
        <div
          data-testid="connection-lost-banner"
          role="status"
          aria-live="assertive"
          className="px-4 py-2 bg-[#7f1d1d] border-t border-red-500 text-white text-xs font-bold flex items-center justify-between gap-3"
        >
          <div className="flex items-center gap-2">
            <WifiOff className="w-4 h-4 shrink-0" aria-hidden="true" />
            <span>
              {!isLive
                ? t('hud.connection_lost_banner', locale)
                : t('hud.db_degraded_banner', locale)}
            </span>
          </div>
          <button
            type="button"
            onClick={onRefresh}
            className="min-h-[36px] px-3 rounded bg-white text-[#7f1d1d] font-extrabold text-[11px] uppercase shrink-0"
          >
            {t('hud.retry_sync', locale)}
          </button>
        </div>
      )}

      {/* Telemetry Ticker */}
      <div className="h-7 px-4 bg-[var(--bg-void)] border-t border-[var(--border-tactical)] flex items-center justify-between text-[11px] font-mono text-[var(--text-muted)]">
        <div className="flex items-center gap-2 truncate">
          <Radio className={`w-3.5 h-3.5 shrink-0 ${isLive ? 'text-[var(--accent-healthy)]' : 'text-[var(--accent-sos)]'}`} aria-hidden="true" />
          <span className="truncate">
            {t('hud.ticker', locale, {
              outbox: adminHealth?.outbox_queue_size ?? 0,
              clients: adminHealth?.websocket_subscribers ?? (isLive ? 1 : 0),
            })}
          </span>
        </div>
        <span className={`font-semibold shrink-0 ${isLive && dbHealthy ? 'text-[var(--accent-healthy)]' : 'text-[var(--accent-sos)]'}`}>
          {statusText}
        </span>
      </div>
    </header>
  );
}
