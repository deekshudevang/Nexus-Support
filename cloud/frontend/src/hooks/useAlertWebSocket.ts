import { useCallback, useEffect, useRef, useState } from 'react';
import * as api from '../api';
import { playEmergencyAlert, requestNotificationPermission, sendBrowserNotification } from '../sound';
import type { SosIncident, StreamEvent, WsConnectionStatus } from '../types/tactical';

export interface UseAlertWebSocketOptions {
  token: string | null;
  soundEnabled: boolean;
  muteUntilMs: number;
  onSosPacket?: (pkt: SosIncident) => void;
  onDomainEvent?: (msg: StreamEvent) => void;
  onRefreshState?: () => void | Promise<void>;
  onAuthFailure?: () => void;
  onAnnouncement?: (msg: string) => void;
}

export function useAlertWebSocket({
  token,
  soundEnabled,
  muteUntilMs,
  onSosPacket,
  onDomainEvent,
  onRefreshState,
  onAuthFailure,
  onAnnouncement,
}: UseAlertWebSocketOptions) {
  const [wsStatus, setWsStatus] = useState<WsConnectionStatus>('CLOSED');
  const [streamEvents, setStreamEvents] = useState<StreamEvent[]>([]);
  const [lastStreamSeq, setLastStreamSeq] = useState(0);

  const wsRef = useRef<WebSocket | null>(null);
  const reconnectTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const pingTimerRef = useRef<ReturnType<typeof setInterval> | null>(null);
  const reconnectAttemptsRef = useRef(0);
  const soundEnabledRef = useRef(soundEnabled);
  const muteUntilRef = useRef(muteUntilMs);
  const lastSeqRef = useRef(0);
  const hasConnectedWsRef = useRef(false);
  const connGenRef = useRef(0);
  const connectRef = useRef<() => Promise<void>>(async () => {});

  useEffect(() => {
    soundEnabledRef.current = soundEnabled;
    muteUntilRef.current = muteUntilMs;
  }, [soundEnabled, muteUntilMs]);

  const closeConnection = useCallback(() => {
    connGenRef.current += 1;
    if (pingTimerRef.current) {
      clearInterval(pingTimerRef.current);
      pingTimerRef.current = null;
    }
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
      const res = (await api.fetchV1Replay(token, lastSeqRef.current, 50)) as {
        events?: StreamEvent[];
        last_seq?: number;
        latest_seq?: number;
      };
      if (res?.events?.length) {
        const events = res.events;
        setStreamEvents((prev) => {
          const seen = new Set(prev.map((e) => e.stream_seq));
          const fresh = events.filter((e) => !seen.has(e.stream_seq));
          return [...fresh.reverse(), ...prev].slice(0, 100);
        });
        const nextSeq = res.last_seq ?? res.latest_seq ?? lastSeqRef.current;
        lastSeqRef.current = nextSeq;
        setLastStreamSeq(nextSeq);
      }
    } catch {
      // Best-effort replay
    }
  }, [token]);

  const connectWebSocket = useCallback(async () => {
    if (!token) return;
    const gen = ++connGenRef.current;
    setWsStatus('CONNECTING');
    try {
      const ticket = await api.requestWsTicket(token);
      if (gen !== connGenRef.current) return;
      const wsBase = api.getWsBaseUrl();
      const wsUrl = `${wsBase}/ws/alerts?ticket=${encodeURIComponent(ticket)}&since_seq=${lastSeqRef.current}`;

      const socket = new WebSocket(wsUrl);
      wsRef.current = socket;

      socket.onopen = async () => {
        if (gen !== connGenRef.current) {
          socket.onclose = null;
          socket.close();
          return;
        }
        setWsStatus('LIVE');
        reconnectAttemptsRef.current = 0;
        if (pingTimerRef.current) clearInterval(pingTimerRef.current);
        pingTimerRef.current = setInterval(() => {
          if (socket.readyState === WebSocket.OPEN) {
            try {
              socket.send(JSON.stringify({ type: 'ping' }));
            } catch {
              // Reconnect handler will recover on socket failure
            }
          }
        }, 25_000);
        const isReconnect = hasConnectedWsRef.current;
        hasConnectedWsRef.current = true;
        if (onAnnouncement) onAnnouncement('WebSocket alert stream connected');
        if (isReconnect && onRefreshState) {
          await onRefreshState();
        }
        if (gen !== connGenRef.current) return;
        if (typeof api.fetchV1Replay === 'function' && lastSeqRef.current > 0) {
          try {
            const res = (await api.fetchV1Replay(token, lastSeqRef.current, 100)) as {
              events?: StreamEvent[];
              last_seq?: number;
              latest_seq?: number;
            };
            if (gen !== connGenRef.current) return;
            if (res?.events?.length) {
              const events = res.events;
              setStreamEvents((prev) => {
                const seen = new Set(prev.map((e) => e.stream_seq));
                const fresh = events.filter((e) => !seen.has(e.stream_seq));
                return [...fresh.reverse(), ...prev].slice(0, 100);
              });
              const nextSeq = res.last_seq ?? res.latest_seq ?? lastSeqRef.current;
              lastSeqRef.current = nextSeq;
              setLastStreamSeq(nextSeq);
            }
          } catch {
            // Replay best-effort
          }
        }
      };

      socket.onmessage = (event: MessageEvent<string>) => {
        try {
          const msg = JSON.parse(event.data) as StreamEvent;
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
              `${pkt.emergencyType || 'SOS'} - ${pkt.senderName || pkt.senderId || 'Node'}`,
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
        if (pingTimerRef.current) {
          clearInterval(pingTimerRef.current);
          pingTimerRef.current = null;
        }
        setWsStatus('CLOSED');
        wsRef.current = null;
        if (gen !== connGenRef.current) return;
        const attempt = reconnectAttemptsRef.current++;
        const delayMs = Math.min(30000, 1000 * Math.pow(2, attempt)) + Math.random() * 500;
        reconnectTimerRef.current = setTimeout(() => {
          connectRef.current();
        }, delayMs);
      };

      socket.onerror = () => {
        socket.close();
      };
    } catch (err) {
      if (gen !== connGenRef.current) return;
      setWsStatus('CLOSED');
      const httpErr = err as { status?: number; message?: string } | null;
      const isAuthFailure =
        httpErr?.status === 401 || httpErr?.status === 403 || /\b(401|403)\b/.test(httpErr?.message || '');
      if (isAuthFailure) {
        if (reconnectTimerRef.current) clearTimeout(reconnectTimerRef.current);
        if (onAuthFailure) onAuthFailure();
        return;
      }
      const attempt = reconnectAttemptsRef.current++;
      const delayMs = Math.min(30000, 2000 * Math.pow(2, attempt));
      reconnectTimerRef.current = setTimeout(() => {
        connectRef.current();
      }, delayMs);
    }
  }, [token, onSosPacket, onDomainEvent, onRefreshState, onAuthFailure, onAnnouncement]);

  useEffect(() => {
    connectRef.current = connectWebSocket;
  }, [connectWebSocket]);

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
