import { useCallback, useEffect, useState } from 'react';
import * as api from '../api';

export function mergeByUuid(existing, incoming) {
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

export function useTacticalState({ token, actor, setActor, onAuthFailure, initialSelectedId = null }) {
  const [incidents, setIncidents] = useState([]);
  const [nodes, setNodes] = useState([]);
  const [responders, setResponders] = useState([]);
  const [teams, setTeams] = useState([]);
  const [selectedIncident, setSelectedIncident] = useState(null);
  const [pendingSelectId, setPendingSelectId] = useState(initialSelectedId);
  const [unreadIds, setUnreadIds] = useState(() => new Set());
  const [statusChains, setStatusChains] = useState({});
  const [acknowledgedMap, setAcknowledgedMap] = useState({});
  const [adminHealth, setAdminHealth] = useState(null);
  const [isLoadingQueue, setIsLoadingQueue] = useState(false);
  const [queueError, setQueueError] = useState(null);

  const resetTacticalState = useCallback(() => {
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
  }, []);

  const loadHealth = useCallback(async (authToken = token) => {
    if (!authToken || typeof api.fetchAdminHealth !== 'function') return;
    try {
      const h = await api.fetchAdminHealth(authToken);
      if (h) setAdminHealth(h);
    } catch {
      // Optional health poll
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

      Promise.all([
        typeof api.fetchV1Teams === 'function' ? api.fetchV1Teams(token).catch(() => []) : Promise.resolve([]),
        typeof api.fetchCurrentActor === 'function' ? api.fetchCurrentActor(token).catch(() => null) : Promise.resolve(null),
      ]).then(([teamsData, actorData]) => {
        if (Array.isArray(teamsData)) setTeams(teamsData);
        if (actorData && setActor) setActor(actorData);
      });
      loadHealth(token);
    } catch (err) {
      if (err?.status === 401 || err?.status === 403 || /\b(401|403)\b/.test(err?.message || '')) {
        if (onAuthFailure) onAuthFailure();
      } else {
        setQueueError(err.message || 'Failed to sync dashboard state');
      }
      if (showSpinner) setIsLoadingQueue(false);
    }
  }, [token, loadHealth, setActor, onAuthFailure]);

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

  const handleLoadStatusChain = useCallback(async (incidentId) => {
    if (!token || typeof api.fetchIncidentStatusChain !== 'function') return;
    try {
      const chain = await api.fetchIncidentStatusChain(token, incidentId);
      setStatusChains((prev) => ({ ...prev, [incidentId]: chain }));
    } catch {
      // Optional
    }
  }, [token]);

  const handleEscalateIncident = useCallback(async (inc) => {
    if (!token || !inc?.uuid || typeof api.escalateIncident !== 'function') return;
    try {
      await api.escalateIncident(token, inc.uuid, 'Dispatcher manual escalation');
      await refreshTacticalState();
    } catch {
      // Best-effort
    }
  }, [token, refreshTacticalState]);

  const handleAcknowledgeIncident = useCallback(async (inc) => {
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
  }, [token, actor, refreshTacticalState, handleLoadStatusChain]);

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
    loadHealth,
    refreshTacticalState,
    handleLoadStatusChain,
    handleEscalateIncident,
    handleAcknowledgeIncident,
    resetTacticalState,
  };
}
