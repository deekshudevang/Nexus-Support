import { renderHook, act } from '@testing-library/react';
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { useAlertWebSocket } from './hooks/useAlertWebSocket';
import * as api from './api';

describe('useAlertWebSocket keepalive', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.restoreAllMocks();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('sends periodic ping frames so idle connections stay open beyond 1-2 minutes', async () => {
    const sentMessages = [];
    let latestSocket = null;
    class MockWebSocket {
      static OPEN = 1;
      constructor(url) {
        this.url = url;
        this.readyState = MockWebSocket.OPEN;
        latestSocket = this;
      }
      send(msg) {
        sentMessages.push(msg);
      }
      close() {}
    }
    global.WebSocket = MockWebSocket;
    vi.spyOn(api, 'requestWsTicket').mockResolvedValue('ticket-123');
    vi.spyOn(api, 'getWsBaseUrl').mockReturnValue('ws://localhost:8000');

    renderHook(() =>
      useAlertWebSocket({
        token: 'jwt-token',
        soundEnabled: false,
        muteUntilMs: 0,
      })
    );

    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });

    await act(async () => {
      await latestSocket.onopen();
    });

    act(() => {
      vi.advanceTimersByTime(60_000);
    });

    const pings = sentMessages.filter((m) => m.includes('"ping"'));
    expect(pings.length).toBeGreaterThanOrEqual(2);
  });
});
