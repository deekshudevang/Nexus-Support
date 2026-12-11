import { useCallback, useEffect, useRef, useState } from 'react';
import * as api from '../api';
import type {
  AcknowledgementRecord,
  ActorProfile,
  AdminHealth,
  NodeTelemetry,
  ResponderUnit,
  SosIncident,
  StatusChainResponse,
  TeamSummary,
} from '../types/tactical';
import { clearOfflineSnapshot, loadOfflineSnapshot, saveOfflineSnapshot } from '../utils/offlineSnapshot';

export function mergeByUuid<T extends { uuid?: string; timestamp?: number }>(
  existing: T[],
  incoming: T[]
): T[] {
  const map = new Map<string, T>();
  for (const item of existing) {
    if (item?.uuid) map.set(item.uuid, item);
  }
  for (const item of incoming) {
    if (item?.uuid) {
      const prior = map.get(item.uuid);
      map.set(item.uuid, prior ? { ...prior, ...item } : item);
    }
  }
  return Array.from(map.values()).sort((a, b) => (b.timestamp || 0) - (a.timestamp || 0));
}

export interface UseTacticalStateOptions {
  token: string | null;
  actor: ActorProfile | null;
  setActor: React.Dispatch<React.SetStateAction<ActorProfile | null>>;
  onAuthFailure?: () => void;
  initialSelectedId?: string | null;
}

export interface RefreshOptions {
  showSpinner?: boolean;
}

export function useTacticalState({
  token,
  actor,
  setActor,
  onAuthFailure,
  initialSelectedId = null,
}: UseTacticalStateOptions) {
  const initialSnapshotRef = useRef(loadOfflineSnapshot());
  const initialSnap = initialSnapshotRef.current;

  const [incidents, setIncidents] = useState<SosIncident[]>(() => initialSnap?.incidents ?? []);
  const [nodes, setNodes] = useState<NodeTelemetry[]>(() => initialSnap?.nodes ?? []);
  const [responders, setResponders] = useState<ResponderUnit[]>(() => initialSnap?.responders ?? []);
  const [teams, setTeams] = useState<TeamSummary[]>(() => initialSnap?.teams ?? []);
  const [selectedIncident, setSelectedIncident] = useState<SosIncident | null>(null);
  const [pendingSelectId, setPendingSelectId] = useState<string | null>(initialSelectedId);
  const [unreadIds, setUnreadIds] = useState<Set<string>>(() => new Set());
  const [statusChains, setStatusChains] = useState<Record<string, StatusChainResponse>>({});
  const [acknowledgedMap, setAcknowledgedMap] = useState<Record<string, AcknowledgementRecord>>({});
  const [adminHealth, setAdminHealth] = useState<AdminHealth | null>(() => initialSnap?.adminHealth ?? null);
  const [isLoadingQueue, setIsLoadingQueue] = useState(false);
  const [queueError, setQueueError] = useState<string | null>(null);
  const [lastSyncedAtMs, setLastSyncedAtMs] = useState<number | null>(
    () => initialSnap?.lastSyncedAtMs ?? null
  );

  const snapshotStateRef = useRef<{
    incidents: SosIncident[];
    nodes: NodeTelemetry[];
    responders: ResponderUnit[];
    teams: TeamSummary[];
    adminHealth: AdminHealth | null;
  }>({
    incidents,
    nodes,
    responders,
    teams,
    adminHealth,
  });

  useEffect(() => {
    snapshotStateRef.current = { incidents, nodes, responders, teams, adminHealth };
  }, [incidents, nodes, responders, teams, adminHealth]);

  const resetTacticalState = useCallback(() => {
    clearOfflineSnapshot();
    setIncidents([]);
    setNodes([]);
    setResponders([]);
    setTeams([]);
    setUnreadIds(new Set());
    setStatusChains({});
    setAcknowledgedMap({});
    setPendingSelectId(null);
    setQueueError(null);
    setAdminHealth(null);
    setSelectedIncident(null);
    setLastSyncedAtMs(null);
  }, []);

  const loadHealth = useCallback(
    async (authToken: string | null = token) => {
      if (!authToken || typeof api.fetchAdminHealth !== 'function') return;
      try {
        const h = await api.fetchAdminHealth(authToken);
        if (h) setAdminHealth(h);
      } catch {
        // Optional health poll
      }
    },
    [token]
  );

  const refreshTacticalState = useCallback(
    async ({ showSpinner = false }: RefreshOptions = {}) => {
      if (!token) return;
      if (showSpinner) setIsLoadingQueue(true);
      setQueueError(null);
      try {
        const [sosData, nodesData, respondersData] = await Promise.all([
          api.fetchSosPackets(token),
          api.fetchNodes(token).catch(() => [] as NodeTelemetry[]),
          api.fetchV1Responders(token).catch(() => [] as ResponderUnit[]),
        ]);

        const incoming = Array.isArray(sosData) ? sosData : [];
        const safeNodes = Array.isArray(nodesData) ? nodesData : [];
        const safeResponders = Array.isArray(respondersData) ? respondersData : [];

        const mergedIncidents = mergeByUuid(snapshotStateRef.current.incidents, incoming);
        setIncidents(mergedIncidents);
        setNodes(safeNodes);
        setResponders(safeResponders);

        const syncedAt = Date.now();
        setLastSyncedAtMs(syncedAt);
        saveOfflineSnapshot({
          incidents: mergedIncidents,
          nodes: safeNodes,
          responders: safeResponders,
          teams: snapshotStateRef.current.teams,
          adminHealth: snapshotStateRef.current.adminHealth,
          lastSyncedAtMs: syncedAt,
        });

        if (showSpinner) setIsLoadingQueue(false);

        Promise.all([
          typeof api.fetchV1Teams === 'function'
            ? api.fetchV1Teams(token).catch(() => [] as TeamSummary[])
            : Promise.resolve([] as TeamSummary[]),
          typeof api.fetchCurrentActor === 'function'
            ? api.fetchCurrentActor(token).catch(() => null)
            : Promise.resolve(null),
        ]).then(([teamsData, actorData]) => {
          const safeTeams = Array.isArray(teamsData) ? teamsData : snapshotStateRef.current.teams;
          if (Array.isArray(teamsData)) setTeams(teamsData);
          if (actorData && setActor) setActor(actorData);
          saveOfflineSnapshot({
            incidents: mergedIncidents,
            nodes: safeNodes,
            responders: safeResponders,
            teams: safeTeams,
            adminHealth: snapshotStateRef.current.adminHealth,
            lastSyncedAtMs: syncedAt,
          });
        });
        loadHealth(token);
      } catch (err) {
        const httpErr = err as { status?: number; message?: string } | null;
        if (
          httpErr?.status === 401 ||
          httpErr?.status === 403 ||
          /\b(401|403)\b/.test(httpErr?.message || '')
        ) {
          if (onAuthFailure) onAuthFailure();
        } else {
          setQueueError(httpErr?.message || 'Failed to sync dashboard state');
        }
        if (showSpinner) setIsLoadingQueue(false);
      }
    },
    [token, loadHealth, setActor, onAuthFailure]
  );

  useEffect(() => {
    if (!pendingSelectId || incidents.length === 0) return;
    const match = incidents.find((i) => i.uuid === pendingSelectId || i.id === pendingSelectId);
    if (match) {
      setSelectedIncident(match);
      setPendingSelectId(null);
    }
  }, [pendingSelectId, incidents]);

  useEffect(() => {
    if (!token) return undefined;
    refreshTacticalState({ showSpinner: true });
    const pollId = setInterval(() => loadHealth(token), 15000);
    return () => clearInterval(pollId);
  }, [token, refreshTacticalState, loadHealth]);

  const handleLoadStatusChain = useCallback(
    async (incidentId: string) => {
      if (!token || typeof api.fetchIncidentStatusChain !== 'function') return;
      try {
        const chain = await api.fetchIncidentStatusChain(token, incidentId);
        setStatusChains((prev) => ({ ...prev, [incidentId]: chain }));
      } catch {
        // Optional
      }
    },
    [token]
  );

  const handleEscalateIncident = useCallback(
    async (inc: SosIncident | null) => {
      if (!token || !inc?.uuid || typeof api.escalateIncident !== 'function') return;
      try {
        await api.escalateIncident(token, inc.uuid, 'Dispatcher manual escalation');
        await refreshTacticalState();
      } catch {
        // Best-effort
      }
    },
    [token, refreshTacticalState]
  );

  const handleAcknowledgeIncident = useCallback(
    async (inc: SosIncident | null) => {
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
        // Best-effort
      }
    },
    [token, actor, refreshTacticalState, handleLoadStatusChain]
  );

  return {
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
  };
}
