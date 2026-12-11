import React from 'react';
import { render, screen, fireEvent, waitFor, act } from '@testing-library/react';
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import App from './App';
import * as api from './api';
import * as sound from './sound';

describe('Admin & Dispatch Console Upgrades (Part 2)', () => {
  beforeEach(() => {
    sessionStorage.clear();
    localStorage.clear();
    vi.restoreAllMocks();
  });

  afterEach(() => {
    sessionStorage.clear();
    localStorage.clear();
  });

  it('triggers sound on any SOS severity, increments unread badge, and backfills on WS reconnect without duplicates', async () => {
    const sockets = [];
    class MultiSocketMock {
      constructor(url) {
        this.url = url;
        sockets.push(this);
        setTimeout(() => this.onopen && this.onopen(), 5);
      }
      send() {}
      close() {
        if (this.onclose) this.onclose();
      }
    }
    global.WebSocket = MultiSocketMock;

    const fetchSosSpy = vi
      .spyOn(api, 'fetchSosPackets')
      .mockResolvedValueOnce([
        {
          uuid: 'sos-initial-1',
          senderId: 'node-a',
          senderName: 'Node A',
          emergencyType: 'LOST',
          severity: 3,
          message: 'Initial beacon',
          timestamp: 1726815000,
          status: 'ACTIVE',
          hopCount: 2,
          originChannel: 'MESH_RELAY',
          gatewayDeviceId: 'gw-1',
        },
      ])
      .mockResolvedValue([
        {
          uuid: 'sos-initial-1',
          senderId: 'node-a',
          senderName: 'Node A',
          emergencyType: 'LOST',
          severity: 3,
          message: 'Initial beacon',
          timestamp: 1726815000,
          status: 'ACTIVE',
          hopCount: 2,
          originChannel: 'MESH_RELAY',
          gatewayDeviceId: 'gw-1',
        },
        {
          uuid: 'sos-backfill-2',
          senderId: 'node-b',
          senderName: 'Node B',
          emergencyType: 'FLOOD',
          severity: 6,
          message: 'Backfilled while offline',
          timestamp: 1726815200,
          status: 'ACTIVE',
          hopCount: 0,
          originChannel: 'DIRECT_CLOUD',
        },
      ]);
    vi.spyOn(api, 'fetchNodes').mockResolvedValue([]);
    vi.spyOn(api, 'fetchV1Responders').mockResolvedValue([]);
    vi.spyOn(api, 'fetchV1Teams').mockResolvedValue([]);
    vi.spyOn(api, 'fetchCurrentActor').mockResolvedValue({
      actor_id: 'user:1',
      username: 'cmd1',
      role: 'admin',
      permissions: ['incident:read', 'incident:triage', 'incident:close', 'assignment:dispatch', 'responder:manage', 'user:manage', 'audit:read'],
    });
    vi.spyOn(api, 'fetchAdminHealth').mockResolvedValue({
      backend_status: 'ok',
      database_status: 'ok',
      websocket_subscribers: 1,
      outbox_queue_size: 2,
      devices: [],
    });
    vi.spyOn(api, 'requestWsTicket').mockResolvedValue('ticket-1');
    const soundSpy = vi.spyOn(sound, 'playEmergencyAlert').mockImplementation(() => {});

    render(<App />);

    await waitFor(() => {
      expect(screen.getByText('Initial beacon')).toBeInTheDocument();
      expect(screen.getByTestId('provenance-badge')).toHaveTextContent(/MESH RELAY/i);
    });

    // Live WS event with low severity (4 < 8) still sounds alert and updates unread counter
    await act(async () => {
      sockets[0].onmessage({
        data: JSON.stringify({
          type: 'sos_alert',
          packet: {
            uuid: 'sos-ws-low',
            senderId: 'node-c',
            senderName: 'Node C',
            emergencyType: 'OTHER',
            severity: 4,
            message: 'Low severity live tap',
            timestamp: 1726815300,
            status: 'ACTIVE',
            hopCount: 0,
          },
        }),
      });
    });

    expect(soundSpy).toHaveBeenCalledWith(4);
    expect(screen.getByTestId('unread-sos-badge')).toHaveTextContent('NEW: 1');

    // Simulate drop -> connection lost banner -> manual retry/reconnect backfills sos-backfill-2 without duplicating sos-initial-1
    await act(async () => {
      sockets[0].close();
    });
    expect(screen.getByTestId('connection-lost-banner')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('refresh-button'));
    await waitFor(() => {
      expect(screen.getByText('Backfilled while offline')).toBeInTheDocument();
    });
    expect(screen.getAllByText('Initial beacon').length).toBe(1);
    expect(fetchSosSpy.mock.calls.length).toBeGreaterThanOrEqual(2);
  });

  it('toggles high-contrast sunlight theme, loads status chain, and enforces viewer RBAC visibility', async () => {
    class SimpleWs {
      constructor() {
        setTimeout(() => this.onopen && this.onopen(), 5);
      }
      close() {}
    }
    global.WebSocket = SimpleWs;

    vi.spyOn(api, 'fetchSosPackets').mockResolvedValue([
      {
        uuid: 'sos-chain-9',
        senderId: 'node-x',
        senderName: 'Hiker X',
        emergencyType: 'MEDICAL',
        severity: 8,
        message: 'Needs splinting',
        timestamp: 1726815000,
        status: 'ACTIVE',
        hopCount: 1,
      },
    ]);
    vi.spyOn(api, 'fetchNodes').mockResolvedValue([]);
    vi.spyOn(api, 'fetchV1Responders').mockResolvedValue([]);
    vi.spyOn(api, 'fetchV1Teams').mockResolvedValue([]);
    vi.spyOn(api, 'fetchCurrentActor').mockResolvedValue({
      actor_id: 'user:9',
      username: 'viewer1',
      role: 'viewer',
      permissions: ['incident:read', 'assignment:read'],
    });
    vi.spyOn(api, 'fetchAdminHealth').mockResolvedValue({
      backend_status: 'ok',
      database_status: 'ok',
      websocket_subscribers: 1,
      outbox_queue_size: 0,
      devices: [],
    });
    vi.spyOn(api, 'requestWsTicket').mockResolvedValue('ticket-v');
    vi.spyOn(api, 'fetchIncidentStatusChain').mockResolvedValue({
      incident_id: 'sos-chain-9',
      steps: [
        { key: 'SENT', label: 'Sent', completed: true, timestamp: 1726815000 },
        { key: 'MESH_ACK', label: 'Mesh ACK', completed: true, timestamp: 1726815005 },
        { key: 'CLOUD_RECEIVED', label: 'Cloud Received', completed: true, timestamp: 1726815010 },
        { key: 'DISPATCHED', label: 'Dispatched', completed: false, timestamp: null },
        { key: 'RESPONDER_ACKNOWLEDGED', label: 'Responder ACK', completed: false, timestamp: null },
        { key: 'RESOLVED', label: 'Resolved', completed: false, timestamp: null },
      ],
    });

    render(<App />);

    await waitFor(() => {
      expect(screen.getByText('Needs splinting')).toBeInTheDocument();
    });

    // Viewer cannot see DEVICES & USERS or AUDIT LOG tabs, nor DISPATCH action button on cards
    await waitFor(() => {
      expect(screen.queryByTestId('nav-tab-admin')).not.toBeInTheDocument();
      expect(screen.queryByTestId('nav-tab-audit')).not.toBeInTheDocument();
    });

    // Expand incident lifecycle status chain
    fireEvent.click(screen.getByTestId('chain-btn-sos-chain-9'));
    await waitFor(() => {
      expect(screen.getByTestId('status-chain-sos-chain-9')).toBeInTheDocument();
      expect(screen.getByText('Mesh ACK')).toBeInTheDocument();
    });

    // Toggle high-contrast sunlight theme
    fireEvent.click(screen.getByTestId('theme-toggle'));
    expect(document.documentElement.getAttribute('data-theme')).toBe('sunlight');
  });

  it('inspects and replays Push Dead-Letter Queue items in HEALTH view', async () => {
    class SimpleWs {
      constructor() {
        setTimeout(() => this.onopen && this.onopen(), 5);
      }
      close() {}
    }
    global.WebSocket = SimpleWs;

    vi.spyOn(api, 'fetchCurrentActor').mockResolvedValue({
      actor_id: 'user:1',
      username: 'cmd1',
      role: 'admin',
      permissions: ['incident:read', 'incident:triage', 'audit:read'],
    });
    vi.spyOn(api, 'fetchSosPackets').mockResolvedValue([]);
    vi.spyOn(api, 'fetchNodes').mockResolvedValue([]);
    vi.spyOn(api, 'fetchV1Responders').mockResolvedValue([]);
    vi.spyOn(api, 'requestWsTicket').mockResolvedValue('ticket-dlq');
    vi.spyOn(api, 'fetchAdminHealth').mockResolvedValue({
      backend_status: 'ok',
      database_status: 'ok',
      websocket_subscribers: 1,
      outbox_queue_size: 0,
      devices: [],
    });
    vi.spyOn(api, 'fetchAdminPushDeliveries').mockResolvedValue({
      summary: { PENDING_ACK: 0, ACKNOWLEDGED: 0, FAILED_DLQ: 1, EXPIRED: 0 },
      deliveries: [],
    });
    vi.spyOn(api, 'fetchAdminPushDlq').mockResolvedValueOnce([
      {
        id: 'dlq-item-99',
        message_id: 'sos-999',
        channel: 'fcm',
        recipient: 'fcm:responder1',
        attempts: 3,
        reason: 'FCM HTTP 503',
      },
    ]).mockResolvedValue([]);
    const replaySpy = vi.spyOn(api, 'replayAdminPushDlq').mockResolvedValue({ status: 'REPLAYED' });

    render(<App />);

    await waitFor(() => {
      expect(screen.getByTestId('nav-tab-health')).toBeInTheDocument();
    });

    fireEvent.click(screen.getByTestId('nav-tab-health'));

    const replayBtn = await screen.findByTestId('replay-dlq-dlq-item-99');
    expect(screen.getByTestId('push-dlq-panel')).toBeInTheDocument();
    expect(screen.getByText('sos-999')).toBeInTheDocument();

    fireEvent.click(replayBtn);

    await waitFor(() => {
      expect(replaySpy).toHaveBeenCalledWith(api.COOKIE_SESSION_MARKER, 'dlq-item-99');
    });
  });
});
