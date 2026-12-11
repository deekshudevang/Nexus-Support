import React, { useState, useEffect, useCallback, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import './App.css';
import * as api from './api';
import i18n, { LOCALE_STORAGE_KEY, getNextLocale } from './i18n';
import type { SosIncident, StreamEvent, WorkspaceId } from './types/tactical';
import { parseRoutePath, buildRoutePath } from './utils/routes';
import { useAuthSession } from './hooks/useAuthSession';
import { useTacticalState, mergeByUuid } from './hooks/useTacticalState';
import { useAlertWebSocket } from './hooks/useAlertWebSocket';
import ErrorBoundary from './components/ErrorBoundary';
import StaleDataBanner from './components/StaleDataBanner';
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

export default function App(): React.ReactElement {
  const { t } = useTranslation();
  const initialRoute = parseRoutePath(typeof window !== 'undefined' ? window.location.pathname : '/');

  const [isOnline, setIsOnline] = useState<boolean>(() =>
    typeof navigator !== 'undefined' && typeof navigator.onLine === 'boolean' ? navigator.onLine : true
  );
  const [soundEnabled, setSoundEnabled] = useState(true);
  const [muteUntilMs, setMuteUntilMs] = useState<number>(() => {
    const raw = Number(localStorage.getItem(MUTE_UNTIL_STORAGE_KEY) || '0');
    return Number.isFinite(raw) && raw > Date.now() ? raw : 0;
  });
  const [muteRemainingSec, setMuteRemainingSec] = useState<number>(() =>
    muteUntilMs > Date.now() ? Math.ceil((muteUntilMs - Date.now()) / 1000) : 0
  );
  const [theme, setTheme] = useState<string>(() => localStorage.getItem(THEME_STORAGE_KEY) || 'dark');
  const [locale, setLocale] = useState<string>(() => localStorage.getItem(LOCALE_STORAGE_KEY) || 'en');
  const [activeWorkspace, setActiveWorkspace] = useState<WorkspaceId>(initialRoute.workspace);
  const [mobileTab, setMobileTab] = useState<string>('QUEUE');
  const [dispatchModalOpen, setDispatchModalOpen] = useState(false);
  const [dispatchModalMode, setDispatchModalMode] = useState<'assign' | 'reassign' | 'close'>('assign');
  const [liveAnnouncement, setLiveAnnouncement] = useState('');

  const closeWsRef = useRef<() => void>(() => {});
  const resetTacticalRef = useRef<() => void>(() => {});
  const clearStreamRef = useRef<(events: StreamEvent[]) => void>(() => {});

  const handleFullReset = useCallback(() => {
    closeWsRef.current();
    resetTacticalRef.current();
    clearStreamRef.current([]);
  }, []);

  const {
    token,
    actor,
    setActor,
    authError,
    isAuthenticating,
    isOfflineSnapshot,
    handleLogin,
    handleLogout,
    revalidateSession,
  } = useAuthSession({ onResetState: handleFullReset });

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
    lastSyncedAtMs,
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

  useEffect(() => {
    resetTacticalRef.current = resetTacticalState;
  }, [resetTacticalState]);

  const handleIncomingSos = useCallback(
    (pkt: SosIncident) => {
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
    (msg: StreamEvent) => {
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

  useEffect(() => {
    closeWsRef.current = closeConnection;
    clearStreamRef.current = setStreamEvents;
  }, [closeConnection, setStreamEvents]);

  const handleRetrySync = useCallback(async () => {
    if (token) {
      await refreshTacticalState({ showSpinner: true });
      return;
    }
    const ok = await revalidateSession();
    if (ok) {
      await refreshTacticalState({ showSpinner: true });
    }
  }, [token, refreshTacticalState, revalidateSession]);

  useEffect(() => {
    if (typeof window === 'undefined') return undefined;
    const onOnline = () => {
      setIsOnline(true);
      handleRetrySync();
    };
    const onOffline = () => {
      setIsOnline(false);
    };
    window.addEventListener('online', onOnline);
    window.addEventListener('offline', onOffline);
    return () => {
      window.removeEventListener('online', onOnline);
      window.removeEventListener('offline', onOffline);
    };
  }, [handleRetrySync]);

  const syncUrl = useCallback((workspace: WorkspaceId, incidentId: string | null = null) => {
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
      return undefined;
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
    (workspace: WorkspaceId) => {
      setActiveWorkspace(workspace);
      syncUrl(workspace, workspace === 'OPS' ? (selectedIncident?.uuid ?? null) : null);
    },
    [syncUrl, selectedIncident]
  );

  const handleSelectIncident = useCallback(
    (inc: SosIncident | null) => {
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

  const openDispatchModal = (inc: SosIncident, mode: 'assign' | 'reassign' | 'close' = 'assign') => {
    handleSelectIncident(inc);
    setDispatchModalMode(mode);
    setDispatchModalOpen(true);
  };

  if (!token && !isOfflineSnapshot) {
    return (
      <LoginTerminal onAuthenticate={handleLogin} authError={authError} isAuthenticating={isAuthenticating} />
    );
  }

  const activeCount = incidents.filter(
    (i) => !['RESOLVED', 'CLOSED', 'CANCELLED'].includes((i.status || '').toUpperCase())
  ).length;
  const activeNodeCount = adminHealth?.devices
    ? adminHealth.devices.filter((d) => d.status?.toUpperCase() === 'ACTIVE').length
    : nodes.length;
  const totalNodeCount = adminHealth?.devices ? adminHealth.devices.length : nodes.length;

  return (
    <ErrorBoundary scope="Command Console">
      <div className="h-screen w-screen flex flex-col bg-[var(--bg-void)] text-[var(--text-main)] overflow-hidden font-sans">
        <div
          role="status"
          aria-live="assertive"
          aria-atomic="true"
          data-testid="aria-live-alerts"
          className="sr-only"
        >
          {liveAnnouncement}
        </div>

        <TopHUD
          wsStatus={wsStatus}
          activeIncidentCount={activeCount}
          unreadSosCount={unreadIds.size}
          onClearUnread={() => setUnreadIds(new Set())}
          activeNodesCount={activeNodeCount}
          totalNodesCount={totalNodeCount}
          onRefresh={handleRetrySync}
          onLogout={handleLogout}
          soundEnabled={soundEnabled}
          onToggleSound={() => setSoundEnabled(!soundEnabled)}
          muteRemainingSec={muteRemainingSec}
          onToggleMuteTimer={() =>
            setMuteUntilMs(muteUntilMs > Date.now() ? 0 : Date.now() + MUTE_DURATION_MS)
          }
          theme={theme}
          onToggleTheme={() => setTheme((prev) => (prev === 'dark' ? 'sunlight' : 'dark'))}
          locale={locale}
          onToggleLocale={() => setLocale((prev) => getNextLocale(prev))}
          onSelectLocale={(next: string) => setLocale(next)}
          activeWorkspace={activeWorkspace}
          onSelectWorkspace={handleSelectWorkspace}
          actor={actor}
          adminHealth={adminHealth}
          isSyncing={isLoadingQueue}
        />

        <StaleDataBanner
          isOnline={isOnline}
          isOfflineSnapshot={isOfflineSnapshot}
          wsStatus={wsStatus}
          queueError={queueError}
          lastSyncedAtMs={lastSyncedAtMs}
          cachedIncidentCount={incidents.length}
          isSyncing={isLoadingQueue}
          onRetry={handleRetrySync}
        />

        <nav
          aria-label={t('hud.mobile_nav_aria')}
          className="no-print flex lg:hidden bg-[var(--bg-surface)] border-b border-[var(--border-tactical)] shrink-0 overflow-x-auto"
        >
          {(
            [
              { id: 'QUEUE', label: t('mobile.queue_count', { count: incidents.length }) },
              { id: 'MAP', label: t('mobile.radar_map') },
              { id: 'DISPATCH', label: t('mobile.units_count', { count: responders.length }) },
              { id: 'HANDOVER', label: t('nav.handover') },
              { id: 'HEALTH', label: t('nav.health') },
              { id: 'ADMIN', label: t('nav.admin') },
              { id: 'AUDIT', label: t('nav.audit') },
            ] as const
          ).map((tab) => {
            const isCurrent = mobileTab === tab.id;
            return (
              <button
                key={tab.id}
                type="button"
                data-testid={`mobile-tab-${tab.id.toLowerCase()}`}
                onClick={() => {
                  setMobileTab(tab.id);
                  handleSelectWorkspace(
                    (['HANDOVER', 'HEALTH', 'ADMIN', 'AUDIT'].includes(tab.id)
                      ? tab.id
                      : 'OPS') as WorkspaceId
                  );
                }}
                className={`min-h-[44px] px-3 py-2 text-[11px] font-bold font-mono tracking-wider uppercase whitespace-nowrap border-b-2 transition-colors ${
                  isCurrent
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
            <ErrorBoundary scope="Shift Handover">
              <ShiftHandoverSitrepPanel
                token={token}
                incidents={incidents}
                responders={responders}
                adminHealth={adminHealth}
                actor={actor}
              />
            </ErrorBoundary>
          </div>
        ) : activeWorkspace !== 'OPS' ? (
          <div className="no-print flex-1 min-h-0 flex flex-col">
            <ErrorBoundary scope={activeWorkspace}>
              <AdminOperationsPanel
                token={token}
                mode={activeWorkspace}
                actor={actor}
                adminHealth={adminHealth}
                onRefreshHealth={() => loadHealth(token)}
              />
            </ErrorBoundary>
          </div>
        ) : (
          <div className="no-print flex-1 min-h-0 flex flex-col lg:grid lg:grid-cols-[360px_1fr_340px]">
            <div
              className={`${mobileTab === 'QUEUE' ? 'flex' : 'hidden'} lg:flex flex-col min-h-0 flex-1 overflow-hidden`}
            >
              <ErrorBoundary scope="Incident Queue">
                <IncidentQueue
                  incidents={incidents}
                  selectedId={selectedIncident?.uuid}
                  onSelect={handleSelectIncident}
                  onDispatchClick={openDispatchModal}
                  onEscalateClick={handleEscalateIncident}
                  onCloseClick={(inc: SosIncident) => openDispatchModal(inc, 'close')}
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
              </ErrorBoundary>
            </div>

            <div
              className={`${mobileTab === 'MAP' ? 'flex' : 'hidden'} lg:flex flex-col min-h-0 flex-1 overflow-hidden relative`}
            >
              <ErrorBoundary scope="Tactical Map">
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
              </ErrorBoundary>
            </div>

            <div
              className={`${mobileTab === 'DISPATCH' ? 'flex' : 'hidden'} lg:flex flex-col min-h-0 flex-1 overflow-hidden`}
            >
              <ErrorBoundary scope="Dispatch Panel">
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
                  onDispatchSubmit={async (payload: api.CreateAssignmentPayload) => {
                    await api.createV1Assignment(token, payload);
                    await refreshTacticalState();
                  }}
                  onReassignSubmit={async (payload: Record<string, unknown> & { incident_id: string }) => {
                    await api.reassignV1Assignment(token, payload.incident_id, payload);
                    await refreshTacticalState();
                  }}
                  onCloseIncidentSubmit={async (payload: {
                    incident_id: string;
                    notes: string;
                    target_status?: string;
                  }) => {
                    await api.closeIncidentWithNotes(
                      token,
                      payload.incident_id,
                      payload.notes,
                      payload.target_status
                    );
                    await refreshTacticalState();
                  }}
                  actor={actor}
                />
              </ErrorBoundary>
            </div>
          </div>
        )}

        <div className="no-print">
          <ErrorBoundary scope="Event Timeline">
            <EventTimeline
              streamEvents={streamEvents}
              lastSeq={lastStreamSeq}
              onTriggerReplay={triggerManualReplay}
            />
          </ErrorBoundary>
        </div>
      </div>
    </ErrorBoundary>
  );
}
