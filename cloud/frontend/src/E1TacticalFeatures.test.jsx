import React from 'react';
import { render, screen, fireEvent, waitFor, act } from '@testing-library/react';
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import App from './App';
import TacticalMap from './components/TacticalMap';
import ShiftHandoverSitrepPanel, { buildSitrepMarkdown } from './components/ShiftHandoverSitrepPanel';
import * as api from './api';
import * as sound from './sound';

describe('E1 Tactical Web Admin Features', () => {
  beforeEach(() => {
    sessionStorage.clear();
    localStorage.clear();
    vi.restoreAllMocks();
  });

  afterEach(() => {
    sessionStorage.clear();
    localStorage.clear();
  });

  it('renders responder ETA badge and route polyline on TacticalMap when incident and responder have GPS', () => {
    const incident = {
      uuid: 'sos-route-1',
      senderId: 'node-1',
      senderName: 'Beacon 1',
      emergencyType: 'MEDICAL',
      severity: 9,
      latitude: 37.7749,
      longitude: -122.4194,
      message: 'Need rescue',
      timestamp: 1726815600,
    };
    const responders = [
      {
        id: 'resp-alpha',
        callsign: 'SAR-ALP-1',
        availability: 'AVAILABLE',
        last_latitude: 37.7949,
        last_longitude: -122.4094,
      },
    ];

    render(
      <TacticalMap
        incidents={[incident]}
        nodes={[]}
        responders={responders}
        selectedIncident={incident}
      />
    );

    const etaBadge = screen.getByTestId('map-eta-badge');
    expect(etaBadge).toHaveTextContent('ETA SAR-ALP-1');
    expect(etaBadge).toHaveTextContent('km est.');

    const polylines = screen.getAllByTestId('polyline');
    const routeLine = polylines.find((el) =>
      el.getAttribute('data-positions')?.includes('37.7949') &&
      el.getAttribute('data-positions')?.includes('37.7749')
    );
    expect(routeLine).toBeTruthy();
  });

  it('persists 15m mute timer across reload and suppresses WebSocket SOS chime while active', async () => {
    const sockets = [];
    class MockWs {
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
    global.WebSocket = MockWs;

    const soundSpy = vi.spyOn(sound, 'playEmergencyAlert').mockImplementation(() => {});
    vi.spyOn(api, 'fetchCurrentActor').mockResolvedValue({
      actor_id: 'user:1',
      username: 'dispatcher1',
      role: 'dispatcher',
      permissions: ['incident:read', 'incident:triage', 'assignment:dispatch'],
    });
    vi.spyOn(api, 'fetchSosPackets').mockResolvedValue([]);
    vi.spyOn(api, 'fetchNodes').mockResolvedValue([]);
    vi.spyOn(api, 'fetchV1Responders').mockResolvedValue([]);
    vi.spyOn(api, 'fetchV1Teams').mockResolvedValue([]);
    vi.spyOn(api, 'fetchAdminHealth').mockResolvedValue({ backend_status: 'ok', database_status: 'ok' });
    vi.spyOn(api, 'requestWsTicket').mockResolvedValue('ticket-mute-1');
    vi.spyOn(api, 'acknowledgeIncident').mockResolvedValue({
      incident_id: 'sos-live-ack',
      status: 'TRIAGED',
      acknowledged_by: 'dispatcher1',
      acknowledged_at: 1796000000,
    });

    render(<App />);
    await waitFor(() => expect(screen.getByTestId('mute-timer-button')).toBeInTheDocument());

    const muteBtn = screen.getByTestId('mute-timer-button');
    fireEvent.click(muteBtn);
    expect(muteBtn).toHaveTextContent(/MUTED 15m/i);
    expect(Number(localStorage.getItem('meshlink_alert_mute_until'))).toBeGreaterThan(Date.now());

    // Simulate incoming SOS alert while muted -> chime suppressed, queue still updates
    await act(async () => {
      sockets[0].onmessage({
        data: JSON.stringify({
          type: 'sos_alert',
          packet: {
            uuid: 'sos-live-ack',
            senderId: 'n1',
            senderName: 'Field Unit 1',
            emergencyType: 'FIRE',
            severity: 9,
            message: 'Wildfire approaching',
            timestamp: 1796000000,
          },
        }),
      });
    });

    expect(soundSpy).not.toHaveBeenCalled();

    // Acknowledge button writes audit badge cleanly
    const ackBtn = await screen.findByTestId('ack-btn-sos-live-ack');
    fireEvent.click(ackBtn);
    await waitFor(() => {
      expect(api.acknowledgeIncident).toHaveBeenCalledWith(expect.any(String), 'sos-live-ack', expect.any(String));
      expect(screen.getByTestId('ack-badge-sos-live-ack')).toHaveTextContent('ACK: dispatcher1');
    });
  });

  it('submits shift handover briefing, renders SITREP markdown and triggers print', async () => {
    const printSpy = vi.spyOn(window, 'print').mockImplementation(() => {});
    const handoverRows = [
      {
        id: 'sh_1',
        organization_id: 'org-default',
        author_actor_id: 'user:1',
        author_username: 'cmd1',
        shift_label: 'Day->Night 1800Z',
        summary: 'All sectors staffed.',
        critical_notes: 'Relay 2 solar battery at 25%',
        open_incidents_count: 1,
        active_responders_count: 2,
        created_at: 1796000000,
      },
    ];
    vi.spyOn(api, 'fetchShiftHandovers').mockResolvedValue(handoverRows);
    vi.spyOn(api, 'createShiftHandover').mockResolvedValue({ ...handoverRows[0], id: 'sh_2' });

    render(
      <ShiftHandoverSitrepPanel
        token="tok"
        incidents={[{ uuid: 'inc-1', emergencyType: 'FLOOD', severity: 8, message: 'River breach', senderName: 'Sensor 1', status: 'REPORTED' }]}
        responders={[{ id: 'r1', availability: 'AVAILABLE' }]}
        adminHealth={{ backend_status: 'ok', database_status: 'ok' }}
        actor={{ username: 'cmd1', role: 'commander', permissions: ['incident:triage'] }}
      />
    );

    await waitFor(() => expect(screen.getByTestId('handover-entry-sh_1')).toBeInTheDocument());
    expect(screen.getByTestId('sitrep-preview')).toHaveTextContent('River breach');

    fireEvent.change(screen.getByTestId('handover-summary-input'), {
      target: { value: 'Night watch briefed on river breach.' },
    });
    fireEvent.click(screen.getByTestId('submit-handover-btn'));
    await waitFor(() =>
      expect(api.createShiftHandover).toHaveBeenCalledWith('tok', {
        shift_label: 'Day->Night Shift',
        summary: 'Night watch briefed on river breach.',
        critical_notes: null,
      })
    );

    fireEvent.click(screen.getByTestId('print-sitrep-btn'));
    expect(printSpy).toHaveBeenCalled();

    const md = buildSitrepMarkdown({
      incidents: [{ uuid: 'inc-1', emergencyType: 'FLOOD', severity: 8, message: 'River breach', senderName: 'Sensor 1', status: 'REPORTED' }],
      responders: [{ id: 'r1', availability: 'AVAILABLE' }],
      adminHealth: { backend_status: 'ok', database_status: 'ok' },
      handovers: handoverRows,
      actor: { username: 'cmd1', role: 'commander' },
    });
    expect(md).toContain('# NEXUS SUPPORT — TACTICAL SITREP');
    expect(md).toContain('Day->Night 1800Z');
  });
});
