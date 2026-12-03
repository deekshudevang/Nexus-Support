import React, { useState, useEffect, useCallback, useRef } from 'react';
import './App.css';
import * as api from './api';
import { playEmergencyAlert, requestNotificationPermission, sendBrowserNotification } from './sound';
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
const COOKIE_SESSION = api.COOKIE_SESSION_MARKER || '__cookie_session__';

function mergeByUuid(existing, incoming) {
  const map = new Map();
  for (const item of existing) {
    if (item?.uuid) map.set(item.uuid, item);
  }
  for (const item of incoming) {
    if (item?.uuid) {
      map.set(item.uuid, { ...(map.get(item.uuid) || {}), ...item });
    }
  }
  return Array.from(map.values()).sort((a, b) => (b.timestamp || 0) - (a.timestamp || 0));
}

export default function App() {
  const [token, setToken] = useState(null);
  const [authError, setAuthError] = useState(null);
  const [isAuthenticating, setIsAuthenticating] = useState(false);

  const [incidents, setIncidents] = useState([]);
  const [nodes, setNodes] = useState([]);
  const [responders, setResponders] = useState([]);
  const [teams, setTeams] = useState([]);
  const [streamEvents, setStreamEvents] = useState([]);
  const [lastStreamSeq, setLastStreamSeq] = useState(0);
  const [selectedIncident, setSelectedIncident] = useState(null);
  const [wsStatus, setWsStatus] = useState('CLOSED');
  const [soundEnabled, setSoundEnabled] = useState(true);
  const [muteUntilMs, setMuteUntilMs] = useState(() => {
    const raw = Number(localStorage.getItem(MUTE_UNTIL_STORAGE_KEY) || '0');
    return Number.isFinite(raw) && raw > Date.now() ? raw : 0;
  });
  const [muteRemainingSec, setMuteRemainingSec] = useState(() =>
    muteUntilMs > Date.now() ? Math.ceil((muteUntilMs - Date.now()) / 1000) : 0
  );
  const [unreadIds, setUnreadIds] = useState(() => new Set());
  const [statusChains, setStatusChains] = useState({});
  const [acknowledgedMap, setAcknowledgedMap] = useState({});
  const [actor, setActor] = useState(null);
  const [adminHealth, setAdminHealth] = useState(null);
  const [isLoadingQueue, setIsLoadingQueue] = useState(false);
  const [queueError, setQueueError] = useState(null);

  const [theme, setTheme] = useState(() => localStorage.getItem(THEME_STORAGE_KEY) || 'dark');
  const [activeWorkspace, setActiveWorkspace] = useState('OPS'); // OPS | HEALTH | ADMIN | AUDIT
  const [mobileTab, setMobileTab] = useState('QUEUE'); // QUEUE | MAP | DISPATCH | HEALTH | ADMIN | AUDIT
  const [dispatchModalOpen, setDispatchModalOpen] = useState(false);
  const [dispatchModalMode, setDispatchModalMode] = useState('assign');

  const wsRef = useRef(null);
  const reconnectTimerRef = useRef(null);
  const reconnectAttemptsRef = useRef(0);
  const soundEnabledRef = useRef(soundEnabled);
  const muteUntilRef = useRef(muteUntilMs);
  const lastSeqRef = useRef(0);
  const hasConnectedWsRef = useRef(false);
  soundEnabledRef.current = soundEnabled;
  muteUntilRef.current = muteUntilMs;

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

  const handleLogout = useCallback(() => {
    if (wsRef.current) {
      wsRef.current.onclose = null;
      wsRef.current.close();
    }
    if (reconnectTimerRef.current) clearTimeout(reconnectTimerRef.current);
    if (typeof api.logoutOperator === 'function') {
      api.logoutOperator(token).catch(() => {});
    }
    hasConnectedWsRef.current = false;
    setToken(null);
    setIncidents([]);
    setNodes([]);
    setResponders([]);
    setTeams([]);
    setStreamEvents([]);
    setUnreadIds(new Set());
    setActor(null);
    setAdminHealth(null);
    setSelectedIncident(null);
  }, [token]);

  const loadHealth = useCallback(async (authToken = token) => {
    if (!authToken || typeof api.fetchAdminHealth !== 'function') return;
    try {
      const h = await api.fetchAdminHealth(authToken);
      if (h) setAdminHealth(h);
    } catch {
      // Optional health poll when running in minimal mocked environments
    }
  }, [token]);

  const refreshTacticalState = useCallback(async ({ showSpinner = false } = {}) => {
    if (!token) return;
    if (showSpinner) setIsLoadingQueue(true);
    setQueueError(null);
    try {
      const [sosData, nodesData, respondersData] = await Promise.all([
        api.fetchSosPackets(token),
        api.fetchNodes(token).catch(() => []),
        api.fetchV1Responders(token).catch(() => []),
      ]);

      const incoming = Array.isArray(sosData) ? sosData : [];
      setIncidents((prev) => mergeByUuid(prev, incoming));
      setNodes(Array.isArray(nodesData) ? nodesData : []);
      setResponders(Array.isArray(respondersData) ? respondersData : []);
      if (showSpinner) setIsLoadingQueue(false);

      // Non-blocking enrichment for RBAC, teams, and system health
      Promise.all([
        typeof api.fetchV1Teams === 'function' ? api.fetchV1Teams(token).catch(() => []) : Promise.resolve([]),
        typeof api.fetchCurrentActor === 'function' ? api.fetchCurrentActor(token).catch(() => null) : Promise.resolve(null),
      ]).then(([teamsData, actorData]) => {
        if (Array.isArray(teamsData)) setTeams(teamsData);
        if (actorData) setActor(actorData);
      });
      loadHealth(token);
    } catch (err) {
      if (err.message?.includes('401') || err.message?.includes('403')) {
        handleLogout();
      } else {
        setQueueError(err.message || 'Failed to sync dashboard state');
      }
      if (showSpinner) setIsLoadingQueue(false);
    }
  }, [token, loadHealth]);

  const connectWebSocket = useCallback(async () => {
    if (!token) return;
    setWsStatus('CONNECTING');
    try {
      const ticket = await api.requestWsTicket(token);
      const wsBase = api.getWsBaseUrl();
      const wsUrl = `${wsBase}/ws/alerts?ticket=${encodeURIComponent(ticket)}&since_seq=${lastSeqRef.current}`;

      const socket = new WebSocket(wsUrl);
      wsRef.current = socket;

      socket.onopen = async () => {
        setWsStatus('LIVE');
        reconnectAttemptsRef.current = 0;
        const isReconnect = hasConnectedWsRef.current;
        hasConnectedWsRef.current = true;
        // Backfill missed events & incidents from REST on every reconnect
        if (isReconnect) {
          await refreshTacticalState();
        }
        if (typeof api.fetchV1Replay === 'function' && lastSeqRef.current > 0) {
          try {
            const res = await api.fetchV1Replay(token, lastSeqRef.current, 100);
            if (res?.events?.length) {
              setStreamEvents((prev) => {
                const seen = new Set(prev.map((e) => e.stream_seq));
                const fresh = res.events.filter((e) => !seen.has(e.stream_seq));
                return [...fresh.reverse(), ...prev].slice(0, 100);
              });
              const nextSeq = res.last_seq || lastSeqRef.current;
              lastSeqRef.current = nextSeq;
              setLastStreamSeq(nextSeq);
            }
          } catch {
            // Replay best-effort
          }
        }
      };

      socket.onmessage = (event) => {
        try {
          const msg = JSON.parse(event.data);
          if (msg.type === 'sos_alert' && msg.packet) {
            const pkt = msg.packet;
            setIncidents((prev) => mergeByUuid(prev, [pkt]));
            if (pkt.uuid) {
              setUnreadIds((prev) => {
                const next = new Set(prev);
                next.add(pkt.uuid);
                return next;
              });
            }
            if (soundEnabledRef.current && Date.now() >= muteUntilRef.current) {
              playEmergencyAlert(pkt.severity || 5);
            }
            sendBrowserNotification(
              `${pkt.emergencyType || 'SOS'} - ${pkt.senderName || pkt.senderId}`,
              pkt.message || 'Emergency beacon activated',
              pkt.severity || 5
            );
          } else if (msg.type === 'event' || msg.type === 'replay_event') {
            setStreamEvents((prev) => {
              if (prev.some((e) => e.stream_seq === msg.stream_seq)) return prev;
              return [msg, ...prev].slice(0, 100);
            });
            if (msg.stream_seq && msg.stream_seq > lastSeqRef.current) {
              lastSeqRef.current = msg.stream_seq;
              setLastStreamSeq(msg.stream_seq);
            }
            if (msg.aggregate_type === 'INCIDENT' || msg.aggregate_type === 'ASSIGNMENT' || msg.aggregate_type === 'SOS') {
              refreshTacticalState();
            }
          }
        } catch {
          // Ignore unparseable WS frames
        }
      };

      socket.onclose = () => {
        setWsStatus('CLOSED');
        wsRef.current = null;
        const attempt = reconnectAttemptsRef.current++;
        const delayMs = Math.min(30000, 1000 * Math.pow(2, attempt)) + Math.random() * 500;
        reconnectTimerRef.current = setTimeout(() => {
          connectWebSocket();
        }, delayMs);
      };

      socket.onerror = () => {
        socket.close();
      };
    } catch (err) {
      setWsStatus('CLOSED');
      const isAuthFailure =
        err?.status === 401 ||
        err?.status === 403 ||
        /\b(401|403)\b/.test(err?.message || '');
      if (isAuthFailure) {
        if (reconnectTimerRef.current) clearTimeout(reconnectTimerRef.current);
        handleLogout();
        return;
      }
      const attempt = reconnectAttemptsRef.current++;
      const delayMs = Math.min(30000, 2000 * Math.pow(2, attempt));
      reconnectTimerRef.current = setTimeout(() => {
        connectWebSocket();
      }, delayMs);
    }
  }, [token, refreshTacticalState, handleLogout]);

  useEffect(() => {
    let active = true;
    if (typeof api.fetchCurrentActor === 'function') {
      api.fetchCurrentActor(COOKIE_SESSION)
        .then((actorData) => {
          if (active && actorData && (actorData.actor_id || actorData.username || actorData.role)) {
            setActor(actorData);
            setToken(COOKIE_SESSION);
          }
        })
        .catch(() => {
          // No active HttpOnly cookie session
        });
    }
    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    if (token) {
      requestNotificationPermission();
      refreshTacticalState({ showSpinner: true });
      connectWebSocket();
      const pollId = setInterval(() => loadHealth(token), 15000);
      return () => {
        clearInterval(pollId);
        if (wsRef.current) {
          wsRef.current.onclose = null;
          wsRef.current.close();
        }
        if (reconnectTimerRef.current) clearTimeout(reconnectTimerRef.current);
      };
    }
  }, [token, refreshTacticalState, connectWebSocket, loadHealth]);

  const handleLogin = async (inputTokenOrPassword, username = 'operator') => {
    setIsAuthenticating(true);
    setAuthError(null);
    try {
      const res = await api.loginOperator(inputTokenOrPassword, username);
      if (res?.csrf_token && typeof api.setCsrfToken === 'function') {
        api.setCsrfToken(res.csrf_token);
      }
      setToken(COOKIE_SESSION);
    } catch {
      setAuthError('Invalid operator token or password. Access Denied.');
    } finally {
      setIsAuthenticating(false);
    }
  };

  const handleTriggerReplay = async () => {
    if (!token) return;
    try {
      const res = await api.fetchV1Replay(token, lastStreamSeq, 50);
      if (res?.events?.length) {
        setStreamEvents((prev) => {
          const seen = new Set(prev.map((e) => e.stream_seq));
          const fresh = res.events.filter((e) => !seen.has(e.stream_seq));
          return [...fresh.reverse(), ...prev].slice(0, 100);
        });
        const nextSeq = res.last_seq || lastStreamSeq;
        lastSeqRef.current = nextSeq;
        setLastStreamSeq(nextSeq);
      }
    } catch {
      // Replay failure logged silently
    }
  };

  const handleLoadStatusChain = async (incidentId) => {
    if (!token || typeof api.fetchIncidentStatusChain !== 'function') return;
    try {
      const chain = await api.fetchIncidentStatusChain(token, incidentId);
      setStatusChains((prev) => ({ ...prev, [incidentId]: chain }));
    } catch {
      // Ignore if offline or endpoint missing in mock test
    }
  };

  const handleEscalateIncident = async (inc) => {
    if (!token || !inc?.uuid || typeof api.escalateIncident !== 'function') return;
    try {
      await api.escalateIncident(token, inc.uuid, 'Dispatcher manual escalation');
      await refreshTacticalState();
    } catch {
      // Handled silently or via toast
    }
  };

  const handleAcknowledgeIncident = async (inc) => {
    if (!token || !inc?.uuid || typeof api.acknowledgeIncident !== 'function') return;
    try {
      const ack = await api.acknowledgeIncident(token, inc.uuid, 'Dispatcher acknowledged alert');
      setAcknowledgedMap((prev) => ({
        ...prev,
        [inc.uuid]: {
          acknowledged_by: ack?.acknowledged_by || actor?.username || 'dispatcher',
          acknowledged_at: ack?.acknowledged_at || Math.floor(Date.now() / 1000),
        },
      }));
      setUnreadIds((prev) => {
        const next = new Set(prev);
        next.delete(inc.uuid);
        return next;
      });
      await Promise.all([refreshTacticalState(), handleLoadStatusChain(inc.uuid)]);
    } catch {
      // Best-effort ack UI
    }
  };

  const handleToggleMuteTimer = () => {
    if (muteUntilMs > Date.now()) {
      setMuteUntilMs(0);
    } else {
      setMuteUntilMs(Date.now() + MUTE_DURATION_MS);
    }
  };

  const openDispatchModal = (inc, mode = 'assign') => {
    setSelectedIncident(inc);
    setDispatchModalMode(mode);
    setDispatchModalOpen(true);
    if (inc?.uuid && unreadIds.has(inc.uuid)) {
      setUnreadIds((prev) => {
        const next = new Set(prev);
        next.delete(inc.uuid);
        return next;
      });
    }
  };

  if (!token) {
    return (
      <LoginTerminal
        onAuthenticate={handleLogin}
        authError={authError}
        isAuthenticating={isAuthenticating}
      />
    );
  }

  const activeCount = incidents.filter((i) => !['RESOLVED', 'CLOSED', 'CANCELLED'].includes((i.status || '').toUpperCase())).length;
  const activeNodeCount = adminHealth?.devices ? adminHealth.devices.filter((d) => d.status?.toUpperCase() === 'ACTIVE').length : nodes.length;
  const totalNodeCount = adminHealth?.devices ? adminHealth.devices.length : nodes.length;

  return (
    <div className="h-screen w-screen flex flex-col bg-[var(--bg-void)] text-[var(--text-main)] overflow-hidden font-sans">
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
        onToggleMuteTimer={handleToggleMuteTimer}
        theme={theme}
        onToggleTheme={() => setTheme((prev) => (prev === 'dark' ? 'sunlight' : 'dark'))}
        activeWorkspace={activeWorkspace}
        onSelectWorkspace={setActiveWorkspace}
        actor={actor}
        adminHealth={adminHealth}
        isSyncing={isLoadingQueue}
      />

      {/* Responsive Mobile Tab Switcher (390px - 1024px) */}
      <nav
        aria-label="Mobile workspace navigation"
        className="no-print flex lg:hidden bg-[var(--bg-surface)] border-b border-[var(--border-tactical)] shrink-0 overflow-x-auto"
      >
        {[
          { id: 'QUEUE', label: `QUEUE (${incidents.length})` },
          { id: 'MAP', label: 'RADAR MAP' },
          { id: 'DISPATCH', label: `UNITS (${responders.length})` },
          { id: 'HANDOVER', label: 'SITREP' },
          { id: 'HEALTH', label: 'HEALTH' },
          { id: 'ADMIN', label: 'ADMIN' },
          { id: 'AUDIT', label: 'AUDIT' },
        ].map((tab) => {
          const isCurrent = mobileTab === tab.id;
          return (
            <button
              key={tab.id}
              type="button"
              data-testid={`mobile-tab-${tab.id.toLowerCase()}`}
              onClick={() => {
                setMobileTab(tab.id);
                if (tab.id === 'HANDOVER' || tab.id === 'HEALTH' || tab.id === 'ADMIN' || tab.id === 'AUDIT') {
                  setActiveWorkspace(tab.id);
                } else {
                  setActiveWorkspace('OPS');
                }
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

      {/* Main Content */}
      {activeWorkspace === 'HANDOVER' ? (
        <div className="flex-1 min-h-0 flex flex-col">
          <ShiftHandoverSitrepPanel
            token={token}
            incidents={incidents}
            responders={responders}
            adminHealth={adminHealth}
            actor={actor}
          />
        </div>
      ) : activeWorkspace !== 'OPS' ? (
        <div className="no-print flex-1 min-h-0 flex flex-col">
          <AdminOperationsPanel
            token={token}
            mode={activeWorkspace}
            actor={actor}
            adminHealth={adminHealth}
            onRefreshHealth={() => loadHealth(token)}
          />
        </div>
      ) : (
        <div className="no-print flex-1 min-h-0 flex flex-col lg:grid lg:grid-cols-[360px_1fr_340px]">
          <div className={`${mobileTab === 'QUEUE' ? 'flex' : 'hidden'} lg:flex flex-col min-h-0 flex-1 overflow-hidden`}>
            <IncidentQueue
              incidents={incidents}
              selectedId={selectedIncident?.uuid}
              onSelect={(inc) => {
                setSelectedIncident(inc);
                if (inc?.uuid && unreadIds.has(inc.uuid)) {
                  setUnreadIds((prev) => {
                    const next = new Set(prev);
                    next.delete(inc.uuid);
                    return next;
                  });
                }
              }}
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
              onSelectIncident={setSelectedIncident}
              onClearSelection={() => setSelectedIncident(null)}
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
        <EventTimeline
          streamEvents={streamEvents}
          lastSeq={lastStreamSeq}
          onTriggerReplay={handleTriggerReplay}
        />
      </div>
    </div>
  );
}
