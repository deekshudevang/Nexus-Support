import React from 'react';
import { render, screen } from '@testing-library/react';
import axe from 'axe-core';
import LoginTerminal from './components/LoginTerminal';
import TopHUD from './components/TopHUD';
import IncidentQueue from './components/IncidentQueue';
import IncidentInspector from './components/IncidentInspector';
import DispatchPanel from './components/DispatchPanel';
import EventTimeline from './components/EventTimeline';

async function assertNoSeriousA11yViolations(container, label) {
  const results = await axe.run(container, {
    rules: {
      // jsdom does not compute layout/color pixels reliably for color-contrast; contrast is checked visually in Playwright
      'color-contrast': { enabled: false },
    },
  });
  const bad = results.violations.filter((v) => v.impact === 'critical' || v.impact === 'serious');
  if (bad.length > 0) {
    throw new Error(
      `A11y violations in ${label}: ` +
        bad.map((v) => `${v.id} (${v.impact}): ${v.nodes.map((n) => n.html).join(' | ')}`).join('; ')
    );
  }
}

const sampleIncident = {
  id: 'sos-axe-1',
  title: 'SOS: MEDICAL from Node Alpha',
  description: 'Trauma alert on ridge 2',
  severity: 10,
  status: 'REPORTED',
  latitude: 12.9716,
  longitude: 77.5946,
  hop_count: 1,
  signature_status: 'VERIFIED',
  suspected_flood: false,
  created_at: 1726815600,
};

describe('WCAG 2.1 AA / axe-core UI/UX Audit Sweep', () => {
  it('LoginTerminal (dark + sunlight) has zero critical/serious axe-core violations', async () => {
    const { container, rerender } = render(
      <LoginTerminal
        onAuthenticate={() => {}}
        authError="Invalid operator token"
        isAuthenticating={false}
        lockoutSeconds={0}
        gatewayStatus="reachable"
      />
    );
    await assertNoSeriousA11yViolations(container, 'LoginTerminal dark');

    rerender(
      <div className="theme-sunlight sunlight-mode">
        <LoginTerminal
          onAuthenticate={() => {}}
          authError=""
          isAuthenticating={false}
          lockoutSeconds={15}
          gatewayStatus="unreachable"
          sunlightMode
        />
      </div>
    );
    await assertNoSeriousA11yViolations(container, 'LoginTerminal sunlight lockout');
  });

  it('TopHUD, IncidentQueue, IncidentInspector, DispatchPanel, and EventTimeline pass axe-core', async () => {
    const { container } = render(
      <div>
        <TopHUD
          wsStatus="CLOSED"
          reconnectAttempt={2}
          nextRetrySeconds={5}
          lastUpdatedAt={1726815600000}
          alertFeed={{ configured: true, status: 'ACTIVE', alerts: [{ severity: 'Extreme', headline: 'Flash Flood Warning' }] }}
          soundEnabled
          setSoundEnabled={() => {}}
          onLogout={() => {}}
          onRefresh={() => {}}
          activeNodesCount={2}
          totalNodesCount={4}
          hasCriticalAlert
        />
        <IncidentQueue
          incidents={[sampleIncident]}
          selectedIncident={sampleIncident}
          onSelectIncident={() => {}}
          onOpenDispatch={() => {}}
          onBulkAcknowledge={async () => {}}
        />
        <IncidentInspector
          incident={sampleIncident}
          token="op-tok"
          onClose={() => {}}
          onOpenDispatch={() => {}}
          onTransitioned={() => {}}
        />
        <DispatchPanel
          incident={sampleIncident}
          isOpen
          onClose={() => {}}
          token="op-tok"
          responders={[{ id: 'r1', name: 'Unit 1', callsign: 'SAR-1', availability: 'AVAILABLE' }]}
          teams={[]}
          roles={[]}
        />
        <EventTimeline
          events={[{ id: 'e1', event_type: 'SOS_RECEIVED', payload: { severity: 10, emergencyType: 'MEDICAL', senderName: 'Alpha' }, timestamp: 1726815600 }]}
        />
      </div>
    );
    expect(screen.getByTestId('incident-inspector')).toBeInTheDocument();
    await assertNoSeriousA11yViolations(container, 'Dashboard workspace');
  });
});
