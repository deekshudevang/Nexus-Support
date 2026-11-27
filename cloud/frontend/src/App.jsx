import React, { Suspense, lazy, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  ChevronLeft,
  ChevronRight,
  Map as MapIcon,
  Radio,
  Activity,
} from 'lucide-react';
import LoginTerminal from './components/LoginTerminal';
import TopHUD from './components/TopHUD';
import IncidentQueue from './components/IncidentQueue';
import IncidentInspector from './components/IncidentInspector';
import DispatchPanel from './components/DispatchPanel';
import EventTimeline from './components/EventTimeline';
import ErrorBoundary from './components/ErrorBoundary';
import PaneSkeleton from './components/PaneSkeleton';

const TacticalMap = lazy(() => import('./components/TacticalMap'));
import {
  bulkAcknowledgeV1Incidents,
  fetchNodes,
  fetchSosPackets,
  fetchV1CapAlerts,
  fetchV1Incidents,
  fetchV1Replay,
  fetchV1Responders,
  fetchV1Roles,
  fetchV1Sectors,
  fetchV1Teams,
  getWsBaseUrl,
  loginOperator,
  requestWsTicket,
} from './api';
import {
  playEmergencyAlert,
  requestNotificationPermission,
  sendBrowserNotification,
} from './sound';

const TOKEN_STORAGE_KEY = 'meshlink_op_token';
const LEFT_WIDTH_KEY = 'meshlink_left_width';
const LEFT_COLLAPSED_KEY = 'meshlink_left_collapsed';

function readStoredNumber(key, fallback, min, max) {
  try {
    const raw = Number(localStorage.getItem(key));
    if (Number.isFinite(raw) && raw >= min && raw <= max) return raw;
  } catch {
    // Ignore storage error
  }
  return fallback;
}

function readStoredBool(key, fallback) {
  try {
    const raw = localStorage.getItem(key);
    if (raw === 'true') return true;
    if (raw === 'false') return false;
  } catch {
    // Ignore storage error
  }
  return fallback;
}

export function computeBackoffDelayMs(attempt, jitterFn = Math.random) {
  const base = Math.min(30000, 1000 * Math.pow(2, Math.max(0, attempt)));
  const jitter = Math.floor(jitterFn() * 500);
  return base + jitter;
}

export default function App() {
  const [token, setToken] = useState(() => {
    try {
      return sessionStorage.getItem(TOKEN_STORAGE_KEY) || '';
    } catch {
      return '';
    }
  });
  const [authError, setAuthError] = useState('');
  const [isAuthenticating, setIsAuthenticating] = useState(false);
  const [lockoutSeconds, setLockoutSeconds] = useState(0);

  const [incidents, setIncidents] = useState([]);
  const [nodes, setNodes] = useState([]);
  const [responders, setResponders] = useState([]);
  const [teams, setTeams] = useState([]);
  const [roles, setRoles] = useState([]);
  const [sectors, setSectors] = useState([]);
  const [alertFeed, setAlertFeed] = useState({
    configured: false,
    status: 'UNCONFIGURED',
    alerts: [],
  });
  const [streamEvents, setStreamEvents] = useState([]);
  const [isLoading, setIsLoading] = useState(false);

  const [selectedIncident, setSelectedIncident] = useState(null);
  const [dispatchIncident, setDispatchIncident] = useState(null);

  const [wsStatus, setWsStatus] = useState('CLOSED');
  const [reconnectAttempt, setReconnectAttempt] = useState(0);
  const [nextRetrySeconds, setNextRetrySeconds] = useState(0);
  const [lastUpdatedAt, setLastUpdatedAt] = useState(null);

  const [soundEnabled, setSoundEnabled] = useState(true);
  const [sunlightMode, setSunlightMode] = useState(false);

  // Responsive & Resizable Pane Layout State
  const [leftWidth, setLeftWidth] = useState(() =>
    readStoredNumber(LEFT_WIDTH_KEY, 380, 280, 560)
  );
  const [leftCollapsed, setLeftCollapsed] = useState(() =>
    readStoredBool(LEFT_COLLAPSED_KEY, false)
  );
  const [mobileTab, setMobileTab] = useState('QUEUE'); // 'QUEUE' | 'RADAR' | 'STREAM'

  const wsRef = useRef(null);
  const reconnectTimerRef = useRef(null);
  const retryCountdownRef = useRef(null);
  const reconnectAttemptRef = useRef(0);
  const isResizingRef = useRef(false);

  // Lockout timer countdown for HTTP 429 rate-limited login
  useEffect(() => {
    if (lockoutSeconds <= 0) return undefined;
    const t = setInterval(() => {
      setLockoutSeconds((prev) => (prev > 1 ? prev - 1 : 0));
    }, 1000);
    return () => clearInterval(t);
  }, [lockoutSeconds]);

  const handleLogout = useCallback(() => {
    try {
      sessionStorage.removeItem(TOKEN_STORAGE_KEY);
    } catch {
      // Ignore
    }
    if (reconnectTimerRef.current) clearTimeout(reconnectTimerRef.current);
    if (retryCountdownRef.current) clearInterval(retryCountdownRef.current);
    if (wsRef.current) {
      wsRef.current.close();
      wsRef.current = null;
    }
    setToken('');
    setIncidents([]);
    setNodes([]);
    setResponders([]);
    setTeams([]);
    setRoles([]);
    setSectors([]);
    setStreamEvents([]);
    setSelectedIncident(null);
    setDispatchIncident(null);
    setWsStatus('CLOSED');
    setAuthError('');
  }, []);

  const refreshAll = useCallback(async () => {
    if (!token) return;
    setIsLoading(true);
    try {
      const [
        sosRes,
        v1IncRes,
        nodesRes,
        respRes,
        teamsRes,
        rolesRes,
        sectorsRes,
        capRes,
        replayRes,
      ] = await Promise.allSettled([
        fetchSosPackets(token),
        fetchV1Incidents(token),
        fetchNodes(token),
        fetchV1Responders(token),
        fetchV1Teams(token),
        fetchV1Roles(token),
        fetchV1Sectors(token),
        fetchV1CapAlerts(token),
        fetchV1Replay(token, 0, 100),
      ]);

      // Check 401 expiration only against primary legacy endpoints so optional v1 polling
      // doesn't invalidate mocked unit-test sessions or partial backends.
      const unauthorized =
        (sosRes.status === 'rejected' && sosRes.reason?.status === 401) ||
        (nodesRes.status === 'rejected' && nodesRes.reason?.status === 401);
      if (unauthorized) {
        handleLogout();
        setAuthError('Operator session expired. Please authenticate again.');
        return;
      }

      const rawV1 =
        v1IncRes.status === 'fulfilled'
          ? Array.isArray(v1IncRes.value)
            ? v1IncRes.value
            : v1IncRes.value?.incidents || []
          : [];
      const rawSos =
        sosRes.status === 'fulfilled' && Array.isArray(sosRes.value)
          ? sosRes.value
          : [];

      const byKey = new Map();
      rawSos.forEach((p, idx) => {
        const key = String(p.id ?? p.uuid ?? p.packetId ?? `sos-${idx}`);
        byKey.set(key, p);
      });
      rawV1.forEach((inc, idx) => {
        const key = String(inc.id ?? inc.uuid ?? `v1-${idx}`);
        byKey.set(key, { ...(byKey.get(key) || {}), ...inc });
      });
      setIncidents(Array.from(byKey.values()));

      if (nodesRes.status === 'fulfilled' && Array.isArray(nodesRes.value)) {
        setNodes(nodesRes.value);
      }
      if (respRes.status === 'fulfilled') {
        const list = Array.isArray(respRes.value)
          ? respRes.value
          : respRes.value?.responders || [];
        setResponders(list);
      }
      if (teamsRes.status === 'fulfilled') {
        const list = Array.isArray(teamsRes.value)
          ? teamsRes.value
          : teamsRes.value?.teams || [];
        setTeams(list);
      }
      if (rolesRes.status === 'fulfilled' && Array.isArray(rolesRes.value?.roles)) {
        setRoles(rolesRes.value.roles);
      } else if (rolesRes.status === 'fulfilled' && Array.isArray(rolesRes.value)) {
        setRoles(rolesRes.value);
      }
      if (sectorsRes.status === 'fulfilled' && Array.isArray(sectorsRes.value?.sectors)) {
        setSectors(sectorsRes.value.sectors);
      } else if (sectorsRes.status === 'fulfilled' && Array.isArray(sectorsRes.value)) {
        setSectors(sectorsRes.value);
      }
      if (capRes.status === 'fulfilled' && capRes.value) {
        setAlertFeed(capRes.value);
      }
      if (replayRes.status === 'fulfilled') {
        const evs = Array.isArray(replayRes.value)
          ? replayRes.value
          : replayRes.value?.events || [];
        setStreamEvents(evs);
      }

      setLastUpdatedAt(Date.now());
    } finally {
      setIsLoading(false);
    }
  }, [token, handleLogout]);

  // Initial load + WebSocket real-time stream with capped jittered exponential backoff
  useEffect(() => {
    if (!token) return undefined;
    let cancelled = false;

    Promise.resolve().then(() => {
      if (!cancelled) refreshAll();
    });

    const connectWebSocket = async () => {
      if (cancelled) return;
      setWsStatus('CONNECTING');
      try {
        const ticket = await requestWsTicket(token);
        if (cancelled) return;
        const wsUrl = `${getWsBaseUrl()}/ws/events?ticket=${encodeURIComponent(ticket)}`;
        const ws = new WebSocket(wsUrl);
        wsRef.current = ws;

        ws.onopen = () => {
          if (cancelled) return;
          reconnectAttemptRef.current = 0;
          setReconnectAttempt(0);
          setNextRetrySeconds(0);
          setWsStatus('OPEN');
          setLastUpdatedAt(Date.now());
          if (retryCountdownRef.current) {
            clearInterval(retryCountdownRef.current);
            retryCountdownRef.current = null;
          }
        };

        ws.onmessage = (event) => {
          if (cancelled) return;
          setLastUpdatedAt(Date.now());
          try {
            const msg = JSON.parse(event.data);
            setStreamEvents((prev) => [msg, ...prev].slice(0, 1000));
            const type = (msg.event_type || msg.type || '').toUpperCase();
            if (type.includes('SOS') || type === 'INCIDENT_CREATED') {
              const inc = msg.packet || msg.payload || msg.data || msg;
              setIncidents((prev) => {
                const key = String(inc.id ?? inc.uuid ?? Date.now());
                const filtered = prev.filter(
                  (p) => String(p.id ?? p.uuid) !== key
                );
                return [inc, ...filtered];
              });
              if (soundEnabled && Number(inc.severity ?? 5) >= 8) {
                playEmergencyAlert(Number(inc.severity ?? 8));
              }
              sendBrowserNotification(
                inc.title || 'Mesh SOS',
                inc.message || 'Emergency beacon received',
                Number(inc.severity ?? 8)
              );
            } else if (type.includes('ASSIGN') || type.includes('ACK')) {
              if (soundEnabled) playEmergencyAlert(5);
              refreshAll();
            } else if (type.includes('NODE')) {
              refreshAll();
            }
          } catch {
            // Non-JSON keepalive frame
          }
        };

        ws.onerror = () => {
          if (!cancelled) setWsStatus('CLOSED');
        };

        ws.onclose = () => {
          if (cancelled) return;
          setWsStatus('CLOSED');
          const attempt = reconnectAttemptRef.current;
          const delayMs = computeBackoffDelayMs(attempt);
          reconnectAttemptRef.current = attempt + 1;
          setReconnectAttempt(attempt + 1);
          setNextRetrySeconds(Math.max(1, Math.ceil(delayMs / 1000)));

          if (retryCountdownRef.current) clearInterval(retryCountdownRef.current);
          retryCountdownRef.current = setInterval(() => {
            setNextRetrySeconds((s) => (s > 1 ? s - 1 : 0));
          }, 1000);

          if (reconnectTimerRef.current) clearTimeout(reconnectTimerRef.current);
          reconnectTimerRef.current = setTimeout(connectWebSocket, delayMs);
        };
      } catch {
        if (cancelled) return;
        setWsStatus('CLOSED');
        const attempt = reconnectAttemptRef.current;
        const delayMs = computeBackoffDelayMs(attempt);
        reconnectAttemptRef.current = attempt + 1;
        setReconnectAttempt(attempt + 1);
        setNextRetrySeconds(Math.max(1, Math.ceil(delayMs / 1000)));

        if (reconnectTimerRef.current) clearTimeout(reconnectTimerRef.current);
        reconnectTimerRef.current = setTimeout(connectWebSocket, delayMs);
      }
    };

    connectWebSocket();

    return () => {
      cancelled = true;
      if (reconnectTimerRef.current) clearTimeout(reconnectTimerRef.current);
      if (retryCountdownRef.current) clearInterval(retryCountdownRef.current);
      if (wsRef.current) {
        wsRef.current.close();
        wsRef.current = null;
      }
    };
  }, [token, soundEnabled, refreshAll]);

  // Desktop left-pane drag resize persistence
  useEffect(() => {
    const handleMouseMove = (e) => {
      if (!isResizingRef.current) return;
      const clamped = Math.min(560, Math.max(280, e.clientX));
      setLeftWidth(clamped);
      try {
        localStorage.setItem(LEFT_WIDTH_KEY, String(clamped));
      } catch {
        // Ignore
      }
    };
    const handleMouseUp = () => {
      isResizingRef.current = false;
    };
    window.addEventListener('mousemove', handleMouseMove);
    window.addEventListener('mouseup', handleMouseUp);
    return () => {
      window.removeEventListener('mousemove', handleMouseMove);
      window.removeEventListener('mouseup', handleMouseUp);
    };
  }, []);

  const toggleLeftCollapsed = () => {
    setLeftCollapsed((prev) => {
      const next = !prev;
      try {
        localStorage.setItem(LEFT_COLLAPSED_KEY, String(next));
      } catch {
        // Ignore
      }
      return next;
    });
  };

  const handleAuthenticate = async (credential) => {
    setIsAuthenticating(true);
    setAuthError('');
    try {
      let accessToken = '';
      let initialPackets = null;
      // Support either an existing operator bearer JWT or password login via /api/auth/token
      try {
        initialPackets = await fetchSosPackets(credential);
        accessToken = credential;
      } catch (probeErr) {
        if (probeErr.status === 429) throw probeErr;
        const data = await loginOperator(credential);
        accessToken = data?.access_token || data?.token || '';
      }
      if (!accessToken) {
        throw new Error('Authentication succeeded without session token');
      }
      try {
        sessionStorage.setItem(TOKEN_STORAGE_KEY, accessToken);
      } catch {
        // Ignore
      }
      if (Array.isArray(initialPackets)) {
        setIncidents(initialPackets);
      }
      setLockoutSeconds(0);
      setToken(accessToken);
      requestNotificationPermission();
    } catch (err) {
      if (err.status === 429) {
        setLockoutSeconds(err.retryAfterSeconds || 30);
        setAuthError(err.message || 'Too many failed authentication attempts.');
      } else {
        setAuthError('Invalid operator token or credentials. Check configuration.');
      }
    } finally {
      setIsAuthenticating(false);
    }
  };

  const handleBulkAcknowledge = async (incidentIds, notes) => {
    const res = await bulkAcknowledgeV1Incidents(token, incidentIds, notes);
    await refreshAll();
    return res;
  };

  const handleRefreshRoles = useCallback(async () => {
    if (!token) return;
    try {
      const res = await fetchV1Roles(token);
      setRoles(res?.roles || res || []);
    } catch {
      // Handled inside child if invoked directly
    }
  }, [token]);

  const handleRefreshSectors = useCallback(async () => {
    if (!token) return;
    try {
      const res = await fetchV1Sectors(token);
      setSectors(res?.sectors || res || []);
    } catch {
      // Handled inside child
    }
  }, [token]);

  const activeNodesCount = useMemo(
    () => nodes.filter((n) => n.status === 'ONLINE' || n.isOnline).length,
    [nodes]
  );

  const hasCriticalAlert = useMemo(
    () =>
      incidents.some(
        (inc) =>
          Number(inc.severity ?? inc.priority_score ?? 0) >= 9 &&
          (inc.status || 'OPEN').toUpperCase() !== 'RESOLVED'
      ),
    [incidents]
  );

  if (!token) {
    return (
      <div className={sunlightMode ? 'theme-sunlight sunlight-mode' : ''}>
        <LoginTerminal
          onAuthenticate={handleAuthenticate}
          authError={authError}
          isAuthenticating={isAuthenticating}
          lockoutSeconds={lockoutSeconds}
          sunlightMode={sunlightMode}
          onToggleSunlightMode={() => setSunlightMode((s) => !s)}
        />
      </div>
    );
  }

  return (
    <div
      className={`h-screen w-screen flex flex-col bg-[#090d16] text-[#f8fafc] overflow-hidden ${
        sunlightMode ? 'theme-sunlight sunlight-mode' : ''
      }`}
    >
      <TopHUD
        wsStatus={wsStatus}
        reconnectAttempt={reconnectAttempt}
        nextRetrySeconds={nextRetrySeconds}
        lastUpdatedAt={lastUpdatedAt}
        alertFeed={alertFeed}
        soundEnabled={soundEnabled}
        setSoundEnabled={setSoundEnabled}
        onLogout={handleLogout}
        onRefresh={refreshAll}
        activeNodesCount={activeNodesCount}
        totalNodesCount={nodes.length}
        sunlightMode={sunlightMode}
        onToggleSunlightMode={() => setSunlightMode((s) => !s)}
        hasCriticalAlert={hasCriticalAlert}
      />

      {/* Tablet / Mobile (<1024px) Single-Pane Tab Switcher */}
      <nav
        aria-label="Mobile Console View Switcher"
        className="lg:hidden grid grid-cols-3 gap-1 p-1 bg-[#111827] border-b border-[#334155] shrink-0"
      >
        {[
          { id: 'QUEUE', label: `QUEUE (${incidents.length})`, Icon: Radio },
          { id: 'RADAR', label: 'RADAR', Icon: MapIcon },
          { id: 'STREAM', label: `STREAM (${streamEvents.length})`, Icon: Activity },
        ].map(({ id, label, Icon }) => (
          <button
            key={id}
            type="button"
            onClick={() => setMobileTab(id)}
            className={`min-h-[44px] px-2 text-xs font-bold rounded border flex items-center justify-center gap-1.5 ${
              mobileTab === id
                ? 'bg-[#0369a1] text-[#f8fafc] border-[#38bdf8]'
                : 'bg-[#1e293b] text-[#cbd5e1] border-[#475569]'
            }`}
          >
            <Icon className="w-3.5 h-3.5" aria-hidden="true" />
            <span>{label}</span>
          </button>
        ))}
      </nav>

      {/* Main Split Workspace */}
      <div className="flex-1 min-h-0 flex flex-col lg:flex-row relative">
        {/* Left Incident Queue Pane */}
        <div
          className={`${
            mobileTab === 'QUEUE' ? 'flex' : 'hidden'
          } lg:flex h-full shrink-0 relative transition-all`}
          style={{
            width: leftCollapsed ? '48px' : undefined,
            maxWidth: '100%',
          }}
        >
          {leftCollapsed ? (
            <div className="hidden lg:flex w-12 h-full bg-[#111827] border-r border-[#334155] flex-col items-center py-2">
              <button
                type="button"
                aria-label="Expand incident queue"
                onClick={toggleLeftCollapsed}
                className="min-w-[44px] min-h-[44px] flex items-center justify-center bg-[#1e293b] hover:bg-[#334155] text-[#f8fafc] border border-[#475569] rounded"
              >
                <ChevronRight className="w-4 h-4" aria-hidden="true" />
              </button>
            </div>
          ) : (
            <div
              className="w-full lg:w-[var(--left-pane-w)] h-full flex flex-col relative"
              style={{ '--left-pane-w': `${leftWidth}px` }}
            >
              <div className="hidden lg:flex items-center justify-between px-3 py-1 bg-[#111827] border-b border-r border-[#334155] shrink-0">
                <span className="text-[10px] font-mono uppercase tracking-wider text-[#94a3b8]">
                  QUEUE WORKSPACE ({leftWidth}px)
                </span>
                <button
                  type="button"
                  aria-label="Collapse incident queue"
                  onClick={toggleLeftCollapsed}
                  className="min-w-[44px] min-h-[44px] px-2 flex items-center justify-center bg-[#1e293b] hover:bg-[#334155] text-[#f8fafc] border border-[#475569] rounded text-[11px] font-bold gap-1"
                >
                  <ChevronLeft className="w-3.5 h-3.5" aria-hidden="true" />
                  <span>HIDE</span>
                </button>
              </div>
              <div className="flex-1 min-h-0">
                <ErrorBoundary paneTitle="Incident Queue">
                  <IncidentQueue
                    incidents={incidents}
                    selectedIncident={selectedIncident}
                    onSelectIncident={(inc) => {
                      setSelectedIncident(inc);
                      if (window.innerWidth < 1024) setMobileTab('RADAR');
                    }}
                    onOpenDispatch={(inc) => setDispatchIncident(inc)}
                    onBulkAcknowledge={handleBulkAcknowledge}
                    isLoading={isLoading}
                  />
                </ErrorBoundary>
              </div>
            </div>
          )}
        </div>

        {/* Desktop Drag & Keyboard Resizer */}
        {!leftCollapsed && (
          <button
            type="button"
            aria-label={`Resize incident queue width (${leftWidth}px, use Left/Right arrows)`}
            onMouseDown={() => {
              isResizingRef.current = true;
            }}
            onKeyDown={(e) => {
              if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') {
                e.preventDefault();
                const delta = e.key === 'ArrowLeft' ? -24 : 24;
                setLeftWidth((w) => {
                  const next = Math.min(560, Math.max(280, w + delta));
                  try {
                    localStorage.setItem(LEFT_WIDTH_KEY, String(next));
                  } catch {
                    // Ignore
                  }
                  return next;
                });
              }
            }}
            className="hidden lg:block w-1.5 h-full p-0 border-0 bg-[#1e293b] hover:bg-[#38bdf8] focus:bg-[#38bdf8] cursor-col-resize shrink-0 transition-colors"
          />
        )}

        {/* Center Tactical Radar Canvas */}
        <div
          className={`${
            mobileTab === 'RADAR' ? 'flex' : 'hidden'
          } lg:flex flex-1 min-w-0 h-full`}
        >
          <ErrorBoundary paneTitle="Tactical Radar">
            <Suspense fallback={<PaneSkeleton rows={6} label="Initializing tactical radar..." />}>
              <TacticalMap
                incidents={incidents}
                nodes={nodes}
                responders={responders}
                sectors={sectors}
                token={token}
                selectedIncident={selectedIncident}
                onSelectIncident={setSelectedIncident}
                onOpenDispatch={(inc) => setDispatchIncident(inc)}
                onSectorsChanged={handleRefreshSectors}
              />
            </Suspense>
          </ErrorBoundary>
        </div>

        {/* Mobile Stream View */}
        {mobileTab === 'STREAM' && (
          <div className="lg:hidden flex-1 min-h-0 flex flex-col">
            <ErrorBoundary paneTitle="Event Stream">
              <EventTimeline
                events={streamEvents}
                token={token}
                onReplayLoaded={(evs) =>
                  setStreamEvents((prev) => [...prev, ...evs])
                }
              />
            </ErrorBoundary>
          </div>
        )}
      </div>

      {/* Desktop Bottom Event Timeline */}
      <div className="hidden lg:block shrink-0">
        <ErrorBoundary paneTitle="Event Stream">
          <EventTimeline
            events={streamEvents}
            token={token}
            onReplayLoaded={(evs) =>
              setStreamEvents((prev) => [...prev, ...evs])
            }
          />
        </ErrorBoundary>
      </div>

      {/* Incident Detail Inspector Drawer */}
      <IncidentInspector
        incident={selectedIncident}
        token={token}
        onClose={() => setSelectedIncident(null)}
        onOpenDispatch={(inc) => setDispatchIncident(inc)}
        onTransitioned={(updated) => {
          setSelectedIncident(updated);
          refreshAll();
        }}
      />

      {/* Always-Mounted Dispatch Modal & Delayed-Commit Undo Toast */}
      <DispatchPanel
        incident={dispatchIncident}
        isOpen={Boolean(dispatchIncident)}
        onClose={() => setDispatchIncident(null)}
        token={token}
        responders={responders}
        teams={teams}
        roles={roles}
        onRolesChanged={handleRefreshRoles}
        onDispatchSuccess={() => refreshAll()}
      />
    </div>
  );
}
