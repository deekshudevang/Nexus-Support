import React, { useState, useEffect, useCallback, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import './App.css';
import * as api from './api';
import i18n, { LOCALE_STORAGE_KEY, getNextLocale } from './i18n';
import { parseRoutePath, buildRoutePath } from './utils/routes';
import { useAuthSession } from './hooks/useAuthSession';
import { useTacticalState, mergeByUuid } from './hooks/useTacticalState';
import { useAlertWebSocket } from './hooks/useAlertWebSocket';
import LoginTerminal from './components/LoginTerminal';
import TopHUD from './components/TopHUD';
import IncidentQueue from './components/IncidentQueue';
import TacticalMap from './components/TacticalMap';
import DispatchPanel from './components/DispatchPanel';
import EventTimeline from './components/EventTimeline';
import AdminOperationsPanel from './components/AdminOperationsPanel';
import ShiftHandoverSitrepPanel from './components/ShiftHandoverSitrepPanel';

const THEME_STORAGE_KEY = 'meshlink_theme';
const MUTE_UNTIL_STORAGE_KEY = 'meshlink_alert_mute_until';
const MUTE_DURATION_MS = 15 * 60 * 1000;

export default function App() {
  const { t } = useTranslation();
  const initialRoute = parseRoutePath(typeof window !== 'undefined' ? window.location.pathname : '/');

  const [soundEnabled, setSoundEnabled] = useState(true);
  const [muteUntilMs, setMuteUntilMs] = useState(() => {
    const raw = Number(localStorage.getItem(MUTE_UNTIL_STORAGE_KEY) || '0');
    return Number.isFinite(raw) && raw > Date.now() ? raw : 0;
  });
  const [muteRemainingSec, setMuteRemainingSec] = useState(() =>
    muteUntilMs > Date.now() ? Math.ceil((muteUntilMs - Date.now()) / 1000) : 0
  );
  const [theme, setTheme] = useState(() => localStorage.getItem(THEME_STORAGE_KEY) || 'dark');
  const [locale, setLocale] = useState(() => localStorage.getItem(LOCALE_STORAGE_KEY) || 'en');
  const [activeWorkspace, setActiveWorkspace] = useState(initialRoute.workspace);
  const [mobileTab, setMobileTab] = useState('QUEUE');
  const [dispatchModalOpen, setDispatchModalOpen] = useState(false);
  const [dispatchModalMode, setDispatchModalMode] = useState('assign');
  const [liveAnnouncement, setLiveAnnouncement] = useState('');

  const closeWsRef = useRef(() => { });
  const resetTacticalRef = useRef(() => { });
  const clearStreamRef = useRef(() => { });

  const handleFullReset = useCallback(() => {
    closeWsRef.current();
    resetTacticalRef.current();
    clearStreamRef.current([]);
  }, []);

  const { token, actor, setActor, authError, isAuthenticating, handleLogin, handleLogout } =
    useAuthSession({ onResetState: handleFullReset });

  const {
    incidents,
    setIncidents,
    nodes,
    responders,
    teams,
    selectedIncident,
    setSelectedIncident,
    setPendingSelectId,
    unreadIds,
    setUnreadIds,
    statusChains,
    acknowledgedMap,
    adminHealth,
    isLoadingQueue,
    queueError,
    loadHealth,
    refreshTacticalState,
    handleLoadStatusChain,
    handleEscalateIncident,
    handleAcknowledgeIncident,
    resetTacticalState,
  } = useTacticalState({
    token,
    actor,
    setActor,
    onAuthFailure: handleLogout,
    initialSelectedId: initialRoute.incidentId,
  });

  resetTacticalRef.current = resetTacticalState;

  const handleIncomingSos = useCallback(
    (pkt) => {
      setIncidents((prev) => mergeByUuid(prev, [pkt]));
      if (pkt?.uuid) {
        setUnreadIds((prev) => {
          const next = new Set(prev);
          next.add(pkt.uuid);
          return next;
        });
      }
    },
    [setIncidents, setUnreadIds]
  );

  const handleDomainEvent = useCallback(
    (msg) => {
      if (
        msg.aggregate_type === 'INCIDENT' ||
        msg.aggregate_type === 'ASSIGNMENT' ||
        msg.aggregate_type === 'SOS' ||
        msg.aggregate_type === 'NODE'
      ) {
        refreshTacticalState();
      }
    },
    [refreshTacticalState]
  );

  const { wsStatus, streamEvents, lastStreamSeq, setStreamEvents, closeConnection, triggerManualReplay } =
    useAlertWebSocket({
      token,
      soundEnabled,
      muteUntilMs,
      onSosPacket: handleIncomingSos,
      onDomainEvent: handleDomainEvent,
      onRefreshState: refreshTacticalState,
      onAuthFailure: handleLogout,
      onAnnouncement: setLiveAnnouncement,
    });

  closeWsRef.current = closeConnection;
  clearStreamRef.current = setStreamEvents;

  // Browser URL deep-link sync (/incidents/:id, /handover, /health, /admin, /audit)
  const syncUrl = useCallback((workspace, incidentId = null) => {
    if (typeof window === 'undefined' || typeof window.history?.pushState !== 'function') return;
    const nextPath = buildRoutePath(workspace, incidentId);
    if (window.location.pathname !== nextPath) {
      try {
        window.history.pushState({ workspace, incidentId }, '', nextPath);
      } catch {
        // Ignore security error in non-standard environments
      }
    }
  }, []);

  useEffect(() => {
    const onPopState = () => {
      const parsed = parseRoutePath(window.location.pathname);
      setActiveWorkspace(parsed.workspace);
      setPendingSelectId(parsed.incidentId);
      if (!parsed.incidentId) setSelectedIncident(null);
    };
    window.addEventListener('popstate', onPopState);
    return () => window.removeEventListener('popstate', onPopState);
  }, [setPendingSelectId, setSelectedIncident]);

  useEffect(() => {
    if (!muteUntilMs || muteUntilMs <= Date.now()) {
      setMuteRemainingSec(0);
      localStorage.removeItem(MUTE_UNTIL_STORAGE_KEY);
      return;
    }
    localStorage.setItem(MUTE_UNTIL_STORAGE_KEY, String(muteUntilMs));
    setMuteRemainingSec(Math.ceil((muteUntilMs - Date.now()) / 1000));
    const timer = setInterval(() => {
      const left = Math.ceil((muteUntilMs - Date.now()) / 1000);
      if (left <= 0) {
        setMuteUntilMs(0);
        setMuteRemainingSec(0);
        localStorage.removeItem(MUTE_UNTIL_STORAGE_KEY);
      } else {
        setMuteRemainingSec(left);
      }
    }, 1000);
    return () => clearInterval(timer);
  }, [muteUntilMs]);

  useEffect(() => {
    document.documentElement.setAttribute('data-theme', theme);
    localStorage.setItem(THEME_STORAGE_KEY, theme);
  }, [theme]);

  useEffect(() => {
    localStorage.setItem(LOCALE_STORAGE_KEY, locale);
    if (i18n.language !== locale) {
      i18n.changeLanguage(locale);
    }
  }, [locale]);

  const handleSelectWorkspace = useCallback(
    (workspace) => {
      setActiveWorkspace(workspace);
      syncUrl(workspace, workspace === 'OPS' ? selectedIncident?.uuid : null);
    },
    [syncUrl, selectedIncident]
  );

  const handleSelectIncident = useCallback(
    (inc) => {
      setSelectedIncident(inc);
      syncUrl('OPS', inc?.uuid || null);
      if (inc?.uuid && unreadIds.has(inc.uuid)) {
        setUnreadIds((prev) => {
          const next = new Set(prev);
          next.delete(inc.uuid);
          return next;
        });
      }
    },
    [setSelectedIncident, syncUrl, unreadIds, setUnreadIds]
  );

  const openDispatchModal = (inc, mode = 'assign') => {
    handleSelectIncident(inc);
    setDispatchModalMode(mode);
    setDispatchModalOpen(true);
  };

  if (!token) {
    return <LoginTerminal onAuthenticate={handleLogin} authError={authError} isAuthenticating={isAuthenticating} />;
  }

  const activeCount = incidents.filter((i) => !['RESOLVED', 'CLOSED', 'CANCELLED'].includes((i.status || '').toUpperCase())).length;
  const activeNodeCount = adminHealth?.devices ? adminHealth.devices.filter((d) => d.status?.toUpperCase() === 'ACTIVE').length : nodes.length;
  const totalNodeCount = adminHealth?.devices ? adminHealth.devices.length : nodes.length;

  return (
    <div className="h-screen w-screen flex flex-col bg-[var(--bg-void)] text-[var(--text-main)] overflow-hidden font-sans">
      <div role="status" aria-live="assertive" aria-atomic="true" data-testid="aria-live-alerts" className="sr-only">
        {liveAnnouncement}
      </div>

      <TopHUD
        wsStatus={wsStatus}
        activeIncidentCount={activeCount}
        unreadSosCount={unreadIds.size}
        onClearUnread={() => setUnreadIds(new Set())}
        activeNodesCount={activeNodeCount}
        totalNodesCount={totalNodeCount}
        onRefresh={() => refreshTacticalState()}
        onLogout={handleLogout}
        soundEnabled={soundEnabled}
        onToggleSound={() => setSoundEnabled(!soundEnabled)}
        muteRemainingSec={muteRemainingSec}
        onToggleMuteTimer={() => setMuteUntilMs(muteUntilMs > Date.now() ? 0 : Date.now() + MUTE_DURATION_MS)}
        theme={theme}
        onToggleTheme={() => setTheme((prev) => (prev === 'dark' ? 'sunlight' : 'dark'))}
        locale={locale}
        onToggleLocale={() => setLocale((prev) => getNextLocale(prev))}
        onSelectLocale={(next) => setLocale(next)}
        activeWorkspace={activeWorkspace}
        onSelectWorkspace={handleSelectWorkspace}
        actor={actor}
        adminHealth={adminHealth}
        isSyncing={isLoadingQueue}
      />

      <nav
        aria-label={t('hud.mobile_nav_aria')}
        className="no-print flex lg:hidden bg-[var(--bg-surface)] border-b border-[var(--border-tactical)] shrink-0 overflow-x-auto"
      >
        {[
          { id: 'QUEUE', label: t('mobile.queue_count', { count: incidents.length }) },
          { id: 'MAP', label: t('mobile.radar_map') },
          { id: 'DISPATCH', label: t('mobile.units_count', { count: responders.length }) },
          { id: 'HANDOVER', label: t('nav.handover') },
          { id: 'HEALTH', label: t('nav.health') },
          { id: 'ADMIN', label: t('nav.admin') },
          { id: 'AUDIT', label: t('nav.audit') },
        ].map((tab) => {
          const isCurrent = mobileTab === tab.id;
          return (
            <button
              key={tab.id}
              type="button"
              data-testid={`mobile-tab-${tab.id.toLowerCase()}`}
              onClick={() => {
                setMobileTab(tab.id);
                handleSelectWorkspace(['HANDOVER', 'HEALTH', 'ADMIN', 'AUDIT'].includes(tab.id) ? tab.id : 'OPS');
              }
              }
              className={`min-h-[44px] px-3 py-2 text-[11px] font-bold font-mono tracking-wider uppercase whitespace-nowrap border-b-2 transition-colors ${isCurrent
                ? 'border-[var(--accent-cyan)] text-[var(--text-main)] bg-[var(--bg-panel)]'
                : 'border-transparent text-[var(--text-muted)]'
                }`}
            >
              {tab.label}
            </button>
          );
        })}
      </nav>

      {activeWorkspace === 'HANDOVER' ? (
        <div className="flex-1 min-h-0 flex flex-col">
          <ShiftHandoverSitrepPanel token={token} incidents={incidents} responders={responders} adminHealth={adminHealth} actor={actor} />
        </div>
      ) : activeWorkspace !== 'OPS' ? (
        <div className="no-print flex-1 min-h-0 flex flex-col">
          <AdminOperationsPanel token={token} mode={activeWorkspace} actor={actor} adminHealth={adminHealth} onRefreshHealth={() => loadHealth(token)} />
        </div>
      ) : (
        <div className="no-print flex-1 min-h-0 flex flex-col lg:grid lg:grid-cols-[360px_1fr_340px]">
          <div className={`${mobileTab === 'QUEUE' ? 'flex' : 'hidden'} lg:flex flex-col min-h-0 flex-1 overflow-hidden`}>
            <IncidentQueue
              incidents={incidents}
              selectedId={selectedIncident?.uuid}
              onSelect={handleSelectIncident}
              onDispatchClick={openDispatchModal}
              onEscalateClick={handleEscalateIncident}
              onCloseClick={(inc) => openDispatchModal(inc, 'close')}
              onAcknowledgeClick={handleAcknowledgeIncident}
              onLoadStatusChain={handleLoadStatusChain}
              statusChains={statusChains}
              acknowledgedMap={acknowledgedMap}
              unreadIds={unreadIds}
              isLoading={isLoadingQueue}
              loadError={queueError}
              onRetry={() => refreshTacticalState({ showSpinner: true })}
              actor={actor}
            />
          </div>

          <div className={`${mobileTab === 'MAP' ? 'flex' : 'hidden'} lg:flex flex-col min-h-0 flex-1 overflow-hidden relative`}>
            <TacticalMap
              incidents={incidents}
              nodes={nodes}
              responders={responders}
              selectedIncident={selectedIncident}
              onSelectIncident={handleSelectIncident}
              onClearSelection={() => handleSelectIncident(null)}
              onDispatchClick={openDispatchModal}
              localTileUrl={import.meta.env.VITE_LOCAL_TILE_URL || null}
            />
          </div>

          <div className={`${mobileTab === 'DISPATCH' ? 'flex' : 'hidden'} lg:flex flex-col min-h-0 flex-1 overflow-hidden`}>
            <DispatchPanel
              responders={responders}
              teams={teams}
              selectedIncident={selectedIncident}
              isModalOpen={dispatchModalOpen}
              modalMode={dispatchModalMode}
              isLoading={isLoadingQueue}
              loadError={queueError}
              onRetry={() => refreshTacticalState({ showSpinner: true })}
              onCloseModal={() => setDispatchModalOpen(false)}
              onDispatchSubmit={async (payload) => {
                await api.createV1Assignment(token, payload);
                await refreshTacticalState();
              }}
              onReassignSubmit={async (payload) => {
                await api.reassignV1Assignment(token, payload.incident_id, payload);
                await refreshTacticalState();
              }}
              onCloseIncidentSubmit={async (payload) => {
                await api.closeIncidentWithNotes(token, payload.incident_id, payload.notes, payload.target_status);
                await refreshTacticalState();
              }}
              actor={actor}
            />
          </div>
        </div>
      )}

      <div className="no-print">
        <EventTimeline streamEvents={streamEvents} lastSeq={lastStreamSeq} onTriggerReplay={triggerManualReplay} />
      </div>
    </div>
  );
}
