import React from 'react';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as api from './api';
import { useAlertWebSocket } from './hooks/useAlertWebSocket';
import IncidentQueue from './components/IncidentQueue';

function WsHarness({ token, onDomainEvent }) {
  const { wsStatus, lastStreamSeq } = useAlertWebSocket({
    token,
    soundEnabled: false,
    muteUntilMs: 0,
    onDomainEvent,
  });
  return (
    <div data-testid="ws-state" data-status={wsStatus} data-seq={String(lastStreamSeq)} />
  );
}

describe('Frontend regressions', () => {
  const OriginalWebSocket = globalThis.WebSocket;
  let sockets = [];

  beforeEach(() => {
    sockets = [];
    globalThis.WebSocket = vi.fn().mockImplementation(function MockWebSocket(url) {
      this.url = url;
      this.readyState = 1;
      this.close = vi.fn();
      this.send = vi.fn();
      sockets.push(this);
    });
    globalThis.WebSocket.OPEN = 1;
  });

  afterEach(() => {
    globalThis.WebSocket = OriginalWebSocket;
    vi.restoreAllMocks();
  });

  it('does not reconnect WebSocket when stream_seq increments on domain events', async () => {
    vi.spyOn(api, 'requestWsTicket').mockResolvedValue('ticket-1');
    const onDomainEvent = vi.fn();

    render(<WsHarness token="tok" onDomainEvent={onDomainEvent} />);
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });

    expect(api.requestWsTicket).toHaveBeenCalledTimes(1);
    expect(sockets).toHaveLength(1);

    await act(async () => {
      sockets[0].onopen?.();
      sockets[0].onmessage?.({
        data: JSON.stringify({ type: 'event', stream_seq: 42, event_id: 'ev-42' }),
      });
    });

    expect(screen.getByTestId('ws-state')).toHaveAttribute('data-seq', '42');
    expect(api.requestWsTicket).toHaveBeenCalledTimes(1);
    expect(sockets).toHaveLength(1);
    expect(onDomainEvent).toHaveBeenCalledTimes(1);
  });

  it('cancels stale WebSocket connection if unmounted before ticket resolves', async () => {
    let resolveTicket;
    vi.spyOn(api, 'requestWsTicket').mockImplementation(
      () =>
        new Promise((resolve) => {
          resolveTicket = resolve;
        })
    );

    const { unmount } = render(<WsHarness token="tok" />);
    unmount();

    await act(async () => {
      resolveTicket('late-ticket');
      await Promise.resolve();
    });

    expect(sockets).toHaveLength(0);
  });

  it('handles object incident messages, string coords, and calls onCloseClick directly', () => {
    const onCloseClick = vi.fn();
    const onDispatchClick = vi.fn();
    const incident = {
      uuid: 'inc-1',
      senderName: 'Alpha Node',
      senderId: 'node-1',
      emergencyType: 'MEDICAL',
      severity: 9,
      status: 'ACCEPTED',
      latitude: '12.9716',
      longitude: '77.5946',
      message: { emergencyType: 'MEDICAL', message: 'Fracture injury reported' },
      timestamp: Math.floor(Date.now() / 1000),
    };

    render(
      <IncidentQueue
        incidents={[incident]}
        onSelect={vi.fn()}
        onDispatchClick={onDispatchClick}
        onCloseClick={onCloseClick}
      />
    );

    const searchInput = screen.getByTestId('search-input');
    fireEvent.change(searchInput, { target: { value: 'fracture' } });
    expect(screen.getByText(/12\.9716, 77\.5946/)).toBeInTheDocument();

    const closeBtn = screen.getByRole('button', { name: /close/i });
    fireEvent.click(closeBtn);
    expect(onCloseClick).toHaveBeenCalledWith(incident);
    expect(onDispatchClick).not.toHaveBeenCalled();
  });
});
