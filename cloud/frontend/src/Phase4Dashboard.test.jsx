import React from 'react';
import { render, screen, fireEvent, waitFor, act } from '@testing-library/react';
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import App from './App';
import * as api from './api';
import { can, hasAnyPermission } from './utils/permissions';
import { parseRoutePath, buildRoutePath } from './utils/routes';
import AdminOperationsPanel from './components/AdminOperationsPanel';

describe('Phase 4 Dashboard Modularity, Routing, RBAC, and Accessibility', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    window.history.replaceState({}, '', '/');
    localStorage.clear();
  });

  afterEach(() => {
    window.history.replaceState({}, '', '/');
  });

  it('4.3: centralized can() enforces viewer/dispatcher/admin permissions accurately', () => {
    const viewer = { role: 'viewer', permissions: ['incident:read', 'team:read'] };
    const dispatcher = { role: 'dispatcher', permissions: ['incident:read', 'incident:triage', 'assignment:dispatch'] };
    const admin = { role: 'admin', permissions: ['*'] };

    expect(can(viewer, 'incident:read')).toBe(true);
    expect(can(viewer, 'incident:triage')).toBe(false);
    expect(can(viewer, 'user:manage')).toBe(false);
    expect(hasAnyPermission(dispatcher, ['incident:triage', 'user:manage'])).toBe(true);
    expect(can(dispatcher, 'user:manage')).toBe(false);
    expect(can(admin, 'user:manage')).toBe(true);
  });

  it('4.2: parses and builds deep-link URLs cleanly', () => {
    expect(parseRoutePath('/incidents/sos-42')).toEqual({ workspace: 'OPS', incidentId: 'sos-42' });
    expect(parseRoutePath('/admin/users')).toEqual({ workspace: 'ADMIN', incidentId: null });
    expect(parseRoutePath('/handover')).toEqual({ workspace: 'HANDOVER', incidentId: null });
    expect(parseRoutePath('/audit')).toEqual({ workspace: 'AUDIT', incidentId: null });
    expect(buildRoutePath('OPS', 'sos-42')).toBe('/incidents/sos-42');
    expect(buildRoutePath('ADMIN')).toBe('/admin');
  });

  it('4.3: requestWsTicket does not fall back to legacy endpoint on 401 auth failure', async () => {
    const fetchSpy = vi.spyOn(global, 'fetch').mockResolvedValue({
      ok: false,
      status: 401,
      json: async () => ({ detail: 'Token has been invalidated' }),
    });

    await expect(api.requestWsTicket('revoked-jwt')).rejects.toThrow(/invalidated/i);
    expect(fetchSpy).toHaveBeenCalledTimes(1);
    expect(fetchSpy.mock.calls[0][0]).toContain('/api/v1/auth/ws-ticket');
  });

  it('4.3/4.4: AdminOperationsPanel enforces 12-char min password and toggles user activation', async () => {
    vi.spyOn(api, 'fetchV1Devices').mockResolvedValue([]);
    vi.spyOn(api, 'fetchAdminUsers').mockResolvedValue([
      { id: 7, username: 'dispatch_raj', role: 'dispatcher', status: 'active', is_active: true },
    ]);
    const createSpy = vi.spyOn(api, 'createAdminUser').mockResolvedValue({});
    const updateSpy = vi.spyOn(api, 'updateAdminUser').mockResolvedValue({});

    render(
      <AdminOperationsPanel
        token="admin-tok"
        mode="ADMIN"
        actor={{ role: 'admin', permissions: ['user:manage', 'responder:manage', 'audit:read'] }}
      />
    );

    await waitFor(() => {
      expect(screen.getByText('dispatch_raj')).toBeInTheDocument();
    });

    // Attempt short 8-char password -> blocked client-side without API call
    fireEvent.change(screen.getByLabelText('New username'), { target: { value: 'shortpass_u' } });
    fireEvent.change(screen.getByLabelText('New user password'), { target: { value: 'Short123' } });
    fireEvent.click(screen.getByText('ADD USER'));

    await waitFor(() => {
      expect(screen.getByRole('alert')).toHaveTextContent(/at least 12 characters/i);
    });
    expect(createSpy).not.toHaveBeenCalled();

    // Deactivate user via button -> calls PATCH /api/v1/admin/users/7
    fireEvent.click(screen.getByTestId('toggle-user-active-7'));
    await waitFor(() => {
      expect(updateSpy).toHaveBeenCalledWith('admin-tok', 7, { is_active: false, status: 'disabled' });
    });
  });

  it('4.5: announces incoming SOS via aria-live region and switches EN/HI locale', async () => {
    let capturedWs = null;
    class MockWS {
      constructor(url) {
        this.url = url;
        capturedWs = this;
        setTimeout(() => this.onopen?.(), 5);
      }
      send() {}
      close() {}
    }
    global.WebSocket = MockWS;

    vi.spyOn(api, 'fetchCurrentActor').mockResolvedValue({
      actor_id: 'op:1',
      username: 'operator',
      role: 'commander',
      permissions: ['*'],
    });
    vi.spyOn(api, 'fetchSosPackets').mockResolvedValue([]);
    vi.spyOn(api, 'fetchNodes').mockResolvedValue([]);
    vi.spyOn(api, 'fetchV1Responders').mockResolvedValue([]);
    vi.spyOn(api, 'requestWsTicket').mockResolvedValue('tkt-1');

    render(<App />);

    await waitFor(() => {
      expect(screen.getByTestId('ws-status-badge')).toHaveTextContent(/WSS LIVE/i);
      expect(capturedWs).not.toBeNull();
    });

    await act(async () => {
      capturedWs.onmessage?.({
        data: JSON.stringify({
          type: 'sos_alert',
          packet: {
            uuid: 'sos-live-99',
            senderId: 'beacon-99',
            senderName: 'Team Bravo',
            emergencyType: 'FIRE',
            severity: 9,
            message: 'Wildfire approaching camp',
            timestamp: 1730000000,
            status: 'ACTIVE',
          },
        }),
      });
    });

    expect(screen.getByTestId('aria-live-alerts')).toHaveTextContent(/FIRE.*Team Bravo.*severity 9/i);

    // Switch EN -> HI
    fireEvent.click(screen.getByTestId('locale-toggle'));
    expect(screen.getByTestId('locale-toggle')).toHaveTextContent('HI');
    expect(screen.getByText(/नेक्सस सपोर्ट कमांड/i)).toBeInTheDocument();
  });
});
