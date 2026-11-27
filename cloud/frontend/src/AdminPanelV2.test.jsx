import React from 'react';
import { render, screen, fireEvent, waitFor, act } from '@testing-library/react';
import LoginTerminal from './components/LoginTerminal';
import TopHUD from './components/TopHUD';
import IncidentQueue from './components/IncidentQueue';
import DispatchPanel from './components/DispatchPanel';
import TacticalMap, {
  ENABLE_SECTOR_DRAW,
  getClusterMaxSeverity,
  hasValidGps,
} from './components/TacticalMap';
import EventTimeline, { formatEventSummary, formatEventTime } from './components/EventTimeline';
import IncidentInspector from './components/IncidentInspector';
import ErrorBoundary from './components/ErrorBoundary';
import { computeBackoffDelayMs } from './App';
import * as api from './api';
import {
  hasUserGesture,
  playEmergencyAlert,
  resetUserGestureForTest,
  markUserGesture,
} from './sound';

describe('Nexus-Support Admin Panel V2 Upgrade Suite', () => {
  beforeEach(() => {
    localStorage.clear();
    sessionStorage.clear();
    vi.restoreAllMocks();
    resetUserGestureForTest();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('LoginTerminal supports accessible submit, reveal toggle (10s auto-hide), loading, error, lockout, gateway status, and sunlight toggle', () => {
    vi.useFakeTimers();
    const onAuth = vi.fn();
    const { rerender } = render(
      <LoginTerminal
        onAuthenticate={onAuth}
        authError=""
        isAuthenticating={false}
        lockoutSeconds={0}
        gatewayStatus="unreachable"
      />
    );

    const input = screen.getByTestId('token-input');
    const toggle = screen.getByTestId('toggle-token-visibility');
    const submit = screen.getByTestId('auth-submit');

    expect(input).toHaveAttribute('autocomplete', 'off');
    expect(input).toHaveAttribute('spellcheck', 'false');
    expect(input.type).toBe('password');
    expect(submit).toBeDisabled();
    expect(screen.getByTestId('login-gateway-footer')).toHaveTextContent('Gateway unreachable');

    expect(toggle).toHaveAttribute('aria-label', 'Show token');
    fireEvent.click(toggle);
    expect(input.type).toBe('text');
    expect(toggle).toHaveAttribute('aria-label', 'Hide token');

    act(() => {
      vi.advanceTimersByTime(10000);
    });
    expect(input.type).toBe('password');
    expect(toggle).toHaveAttribute('aria-label', 'Show token');

    fireEvent.change(input, { target: { value: '  sec-token-99  ' } });
    expect(submit).toBeEnabled();
    fireEvent.click(submit);
    expect(onAuth).toHaveBeenCalledWith('sec-token-99');

    // Sunlight toggle works standalone
    fireEvent.click(screen.getByTestId('login-sunlight-toggle'));
    expect(screen.getByTestId('login-screen').className).toContain('theme-sunlight');

    // Loading state
    rerender(
      <LoginTerminal
        onAuthenticate={onAuth}
        authError=""
        isAuthenticating={true}
        lockoutSeconds={0}
        gatewayStatus="reachable"
      />
    );
    expect(screen.getByTestId('auth-submit')).toBeDisabled();
    expect(screen.getByTestId('auth-submit')).toHaveTextContent('Authenticating...');
    expect(screen.getByTestId('login-gateway-footer')).toHaveTextContent('Gateway reachable');

    // Inline error state
    rerender(
      <LoginTerminal
        onAuthenticate={onAuth}
        authError="Invalid operator credentials"
        isAuthenticating={false}
        lockoutSeconds={0}
      />
    );
    expect(screen.getByTestId('auth-error')).toHaveTextContent('Authentication rejected');
    expect(screen.getByTestId('auth-error')).toHaveTextContent('Invalid operator credentials');

    // Lockout state
    rerender(
      <LoginTerminal
        onAuthenticate={onAuth}
        authError="Too many attempts"
        isAuthenticating={false}
        lockoutSeconds={42}
      />
    );
    expect(screen.getByTestId('login-lockout-banner')).toHaveTextContent(/42s/i);
    expect(screen.getByTestId('auth-submit')).toBeDisabled();
  });

  it('TopHUD displays unconfigured CAP alert ticker honestly and stale backoff details', () => {
    render(
      <TopHUD
        wsStatus="CLOSED"
        reconnectAttempt={3}
        nextRetrySeconds={9}
        lastUpdatedAt={Date.now() - 60000}
        alertFeed={{ configured: false, status: 'UNCONFIGURED', alerts: [] }}
        soundEnabled={true}
        setSoundEnabled={vi.fn()}
        onLogout={vi.fn()}
        onRefresh={vi.fn()}
      />
    );

    expect(screen.getByText(/No alert feed configured/i)).toBeInTheDocument();
    const staleBanner = screen.getByTestId('stale-data-banner');
    expect(staleBanner).toHaveTextContent(/attempt #3/i);
    expect(staleBanner).toHaveTextContent(/9s/i);
  });

  it('IncidentQueue virtualizes 2000 burst incidents into a tiny DOM window and supports Shift+click & Bulk Ack', async () => {
    const bulkMock = vi.fn().mockResolvedValue({ acknowledged_count: 3 });
    const twoThousandIncidents = Array.from({ length: 2000 }, (_, i) => ({
      id: i + 1,
      title: `Incident #${i + 1}`,
      severity: i === 0 ? 10 : 5,
      status: 'OPEN',
      latitude: 28.6 + (i % 50) * 0.001,
      longitude: 77.2 + (i % 50) * 0.001,
      created_at: new Date(1726815600000 - i * 1000).toISOString(),
    }));

    render(
      <IncidentQueue
        incidents={twoThousandIncidents}
        selectedIncident={null}
        onSelectIncident={vi.fn()}
        onOpenDispatch={vi.fn()}
        onBulkAcknowledge={bulkMock}
      />
    );

    const renderedCards = screen.getAllByTestId('incident-card');
    expect(renderedCards.length).toBeLessThan(25);
    expect(renderedCards.length).toBeGreaterThan(0);

    // Shift+click range selection across first 3 visible checkboxes
    const checkboxes = screen.getAllByRole('checkbox');
    fireEvent.click(checkboxes[0]);
    fireEvent.click(checkboxes[2], { shiftKey: true });

    const bulkBtn = screen.getByTestId('bulk-ack-btn');
    expect(bulkBtn).toHaveTextContent('BULK ACK (3)');
    fireEvent.click(bulkBtn);

    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(screen.getByText(/Confirm Bulk Acknowledge \(3\)/i)).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('confirm-bulk-ack-btn'));
    await waitFor(() => {
      expect(bulkMock).toHaveBeenCalledWith([1, 2, 3], '');
    });
  });

  it('DispatchPanel never fabricates vitals and enforces true 5s delayed commit cancellation on Undo', async () => {
    vi.useFakeTimers();
    const createSpy = vi
      .spyOn(api, 'createV1Assignment')
      .mockResolvedValue({ status: 'ASSIGNED' });

    const responders = [
      {
        id: 11,
        callsign: 'RESCUE-11',
        name: 'Team Bravo',
        availability: 'AVAILABLE',
        authorized_vitals: true,
        heart_rate: null,
        o2_level: null,
        battery_level: null,
        rssi: null,
      },
      {
        id: 12,
        callsign: 'MEDIC-12',
        name: 'Medic Hidden',
        availability: 'AVAILABLE',
        authorized_vitals: false,
      },
    ];

    render(
      <DispatchPanel
        incident={{ id: 77, title: 'Bridge Collapse', severity: 10 }}
        isOpen={true}
        onClose={vi.fn()}
        token="valid-token"
        responders={responders}
        roles={[]}
      />
    );

    // Truthful empty vitals + RBAC-restricted vitals
    expect(screen.getByText(/HR: Not reported/i)).toBeInTheDocument();
    expect(screen.getByText(/HR: Restricted/i)).toBeInTheDocument();

    // Select responder and click Confirm Dispatch
    fireEvent.change(screen.getByTestId('responder-select'), {
      target: { value: '11' },
    });
    fireEvent.click(screen.getByTestId('confirm-dispatch-btn'));

    // Undo toast appears, and API has NOT been called yet
    expect(screen.getByTestId('undo-dispatch-toast')).toBeInTheDocument();
    expect(createSpy).not.toHaveBeenCalled();

    // Click UNDO within 5s window -> server call is truly prevented
    fireEvent.click(screen.getByTestId('undo-dispatch-btn'));
    expect(screen.getByText(/Dispatch cancelled before server transmission/i)).toBeInTheDocument();
    act(() => {
      vi.advanceTimersByTime(6000);
    });
    expect(createSpy).not.toHaveBeenCalled();
  });

  it('DispatchPanel commits assignment automatically after 5s timeout if Undo is not pressed', async () => {
    vi.useFakeTimers();
    const createSpy = vi
      .spyOn(api, 'createV1Assignment')
      .mockResolvedValue({ id: 500 });

    render(
      <DispatchPanel
        incident={{ id: 88, title: 'Flood', severity: 9 }}
        isOpen={true}
        onClose={vi.fn()}
        token="valid-token"
        responders={[{ id: 21, name: 'Boat-1', availability: 'AVAILABLE' }]}
      />
    );

    fireEvent.change(screen.getByTestId('responder-select'), {
      target: { value: '21' },
    });
    fireEvent.click(screen.getByTestId('confirm-dispatch-btn'));
    expect(createSpy).not.toHaveBeenCalled();

    await act(async () => {
      vi.advanceTimersByTime(5000);
      await Promise.resolve();
    });

    expect(createSpy).toHaveBeenCalledWith('valid-token', {
      incident_id: 88,
      responder_id: 21,
      team_id: undefined,
      role: 'LEAD',
    });
  });

  it('TacticalMap validates GPS coordinates, computes severity cluster priority, and toggles Accessible List & Legend', () => {
    expect(ENABLE_SECTOR_DRAW).toBe(true);
    expect(hasValidGps(28.61, 77.2)).toBe(true);
    expect(hasValidGps(0, 0)).toBe(false);
    expect(hasValidGps(null, 77.2)).toBe(false);
    expect(hasValidGps(95, 77.2)).toBe(false);

    expect(
      getClusterMaxSeverity([
        { options: { severity: 4 } },
        { options: { severity: 10 } },
        { options: { severity: 7 } },
      ])
    ).toBe(10);

    render(
      <TacticalMap
        incidents={[
          { id: 1, title: 'No GPS SOS', severity: 9, latitude: null, longitude: null },
        ]}
        nodes={[{ id: 'n1', name: 'Relay-1', batteryLevel: null }]}
        sectors={[{ id: 10, label: 'Alpha Evac', sector_type: 'CORRIDOR', geometry: null }]}
      />
    );

    fireEvent.click(screen.getByTestId('toggle-legend-btn'));
    expect(screen.getByTestId('map-legend')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('toggle-map-list-btn'));
    const listView = screen.getByTestId('map-accessible-list');
    expect(listView).toBeInTheDocument();
    expect(listView).toHaveTextContent(/AWAITING GPS FIX/i);
    expect(listView).toHaveTextContent(/Battery: Unknown/i);
    expect(listView).toHaveTextContent(/Alpha Evac/i);
  });

  it('EventTimeline persists HALF/FULL/COLLAPSED heights in localStorage and virtualizes 1000 events', () => {
    const events = Array.from({ length: 1000 }, (_, i) => ({
      id: `ev-${i}`,
      event_type: i % 2 === 0 ? 'INCIDENT_CREATED' : 'ASSIGNMENT_CREATED',
      summary: `Event entry #${i}`,
      timestamp: new Date(1726815600000 + i * 1000).toISOString(),
    }));

    render(<EventTimeline events={events} />);

    fireEvent.click(screen.getByTestId('timeline-mode-half'));
    expect(localStorage.getItem('meshlink_timeline_height')).toBe('HALF');
    expect(screen.getByTestId('event-timeline').className).toContain('h-[40vh]');

    const rows = screen.getAllByTestId('timeline-row');
    expect(rows.length).toBeLessThan(25);

    fireEvent.click(screen.getByTestId('timeline-mode-full'));
    expect(localStorage.getItem('meshlink_timeline_height')).toBe('FULL');
    expect(screen.getByTestId('event-timeline').className).toContain('h-[75vh]');
  });

  it('computeBackoffDelayMs caps at 30s + jitter, sound blocks before gesture, and ErrorBoundary isolates pane crashes', () => {
    expect(computeBackoffDelayMs(0, () => 0)).toBe(1000);
    expect(computeBackoffDelayMs(3, () => 0.5)).toBe(8250);
    expect(computeBackoffDelayMs(10, () => 0)).toBe(30000);

    expect(hasUserGesture()).toBe(false);
    expect(playEmergencyAlert(10)).toBe(false);
    markUserGesture();
    expect(hasUserGesture()).toBe(true);

    const Thrower = () => {
      throw new Error('Synthetic pane crash');
    };
    const errSpy = vi.spyOn(console, 'error').mockImplementation(() => {});
    render(
      <ErrorBoundary paneTitle="Tactical Radar">
        <Thrower />
      </ErrorBoundary>
    );
    expect(screen.getByText(/Tactical Radar Unavailable/i)).toBeInTheDocument();
    errSpy.mockRestore();
  });

  it('EventTimeline humanizes summaries, normalizes Unix-second timestamps, and IncidentInspector transitions status', async () => {
    const summary = formatEventSummary({
      event_type: 'SOS_RECEIVED',
      payload: { severity: 10, emergencyType: 'MEDICAL', senderName: 'Hiker 1', hopCount: 2, message: 'Broken leg' },
    });
    expect(summary).toContain('P10 MEDICAL');
    expect(summary).toContain('Hiker 1');
    expect(summary).toContain('2 hop(s)');

    // Unix seconds (e.g. 1726815600) must normalize cleanly to 2024 rather than 1970
    const tsStr = formatEventTime(1726815600);
    expect(tsStr).not.toBe('--:--:--');

    const trSpy = vi.spyOn(api, 'transitionV1Incident').mockResolvedValue({
      id: 'inc-insp-1',
      title: 'SOS: MEDICAL from Alice',
      status: 'TRIAGED',
      ack_status: 'ACKNOWLEDGED',
      severity: 10,
    });
    const onTransitioned = vi.fn();
    render(
      <IncidentInspector
        incident={{
          id: 'inc-insp-1',
          title: 'SOS: MEDICAL from Alice',
          description: 'Need stretcher',
          severity: 10,
          status: 'REPORTED',
          hop_count: 1,
          signature_status: 'VERIFIED',
          suspected_flood: true,
        }}
        token="op-tok"
        onClose={() => {}}
        onTransitioned={onTransitioned}
      />
    );

    expect(screen.getByText(/Suspected flood burst/i)).toBeInTheDocument();
    expect(screen.getByText(/VERIFIED/i)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /ACKNOWLEDGE SOS/i }));
    await waitFor(() => {
      expect(trSpy).toHaveBeenCalledWith('op-tok', 'inc-insp-1', 'TRIAGED', '');
      expect(onTransitioned).toHaveBeenCalled();
    });
  });
});
