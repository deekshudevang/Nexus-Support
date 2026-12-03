import { useCallback, useEffect, useRef, useState } from 'react';
import * as api from '../api';
import { playEmergencyAlert, requestNotificationPermission, sendBrowserNotification } from '../sound';

export function useAlertWebSocket({
  token,
  soundEnabled,
  muteUntilMs,
  onSosPacket,
  onDomainEvent,
  onRefreshState,
  onAuthFailure,
  onAnnouncement,
}) {
  const [wsStatus, setWsStatus] = useState('CLOSED');
  const [streamEvents, setStreamEvents] = useState([]);
  const [lastStreamSeq, setLastStreamSeq] = useState(0);

  const wsRef = useRef(null);
  const reconnectTimerRef = useRef(null);
  const reconnectAttemptsRef = useRef(0);
  const soundEnabledRef = useRef(soundEnabled);
  const muteUntilRef = useRef(muteUntilMs);
  const lastSeqRef = useRef(0);
  const hasConnectedWsRef = useRef(false);

  soundEnabledRef.current = soundEnabled;
  muteUntilRef.current = muteUntilMs;

  const closeConnection = useCallback(() => {
    if (wsRef.current) {
      wsRef.current.onclose = null;
      wsRef.current.close();
      wsRef.current = null;
    }
    if (reconnectTimerRef.current) {
      clearTimeout(reconnectTimerRef.current);
      reconnectTimerRef.current = null;
    }
    hasConnectedWsRef.current = false;
  }, []);

  const triggerManualReplay = useCallback(async () => {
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
      // Best-effort replay
    }
  }, [token, lastStreamSeq]);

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
        if (onAnnouncement) onAnnouncement('WebSocket alert stream connected');
        if (isReconnect && onRefreshState) {
          await onRefreshState();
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
              const nextSeq = res.last_seq || lastStreamSeq;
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
            if (onSosPacket) onSosPacket(pkt);
            if (onAnnouncement) {
              onAnnouncement(
                `New SOS alert: ${pkt.emergencyType || 'EMERGENCY'} from ${pkt.senderName || pkt.senderId || 'Unknown'}, severity ${pkt.severity || 5}`
              );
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
            if (onDomainEvent) onDomainEvent(msg);
          }
        } catch {
          // Ignore malformed WS payloads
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
        if (onAuthFailure) onAuthFailure();
        return;
      }
      const attempt = reconnectAttemptsRef.current++;
      const delayMs = Math.min(30000, 2000 * Math.pow(2, attempt));
      reconnectTimerRef.current = setTimeout(() => {
        connectWebSocket();
      }, delayMs);
    }
  }, [token, lastStreamSeq, onSosPacket, onDomainEvent, onRefreshState, onAuthFailure, onAnnouncement]);

  useEffect(() => {
    if (!token) return undefined;
    requestNotificationPermission();
    connectWebSocket();
    return () => {
      closeConnection();
    };
  }, [token, connectWebSocket, closeConnection]);

  return {
    wsStatus,
    streamEvents,
    lastStreamSeq,
    setStreamEvents,
    closeConnection,
    triggerManualReplay,
  };
}
