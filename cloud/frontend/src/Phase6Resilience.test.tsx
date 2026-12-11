import React from 'react';
import '@testing-library/jest-dom/vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { describe, it, expect, beforeEach, vi } from 'vitest';
import fs from 'node:fs';
import path from 'node:path';
import './i18n';
import * as api from './api';
import App from './App';
import ErrorBoundary from './components/ErrorBoundary';
import StaleDataBanner from './components/StaleDataBanner';
import {
  saveOfflineSnapshot,
  loadOfflineSnapshot,
  clearOfflineSnapshot,
  formatStaleAge,
} from './utils/offlineSnapshot';

function ExplodingPanel({ shouldCrash }: { shouldCrash: boolean }) {
  if (shouldCrash) {
    throw new Error('Simulated map renderer failure');
  }
  return <div data-testid="recovered-panel">Operational Panel OK</div>;
}

describe('Phase 6 Web Console Resilience (ErrorBoundary, PWA & Offline Stale-Data)', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    localStorage.clear();
    sessionStorage.clear();
    Object.defineProperty(window.navigator, 'onLine', {
      configurable: true,
      value: true,
    });
  });

  it('ErrorBoundary isolates panel failures and recovers via Retry action', () => {
    const errSpy = vi.spyOn(console, 'error').mockImplementation(() => {});
    function RecoveryHarness() {
      const [shouldCrash, setShouldCrash] = React.useState(true);
      return (
        <ErrorBoundary scope="TacticalMap" onReset={() => setShouldCrash(false)}>
          <ExplodingPanel shouldCrash={shouldCrash} />
        </ErrorBoundary>
      );
    }
    render(<RecoveryHarness />);

    const fallback = screen.getByTestId('error-boundary-fallback');
    expect(fallback).toBeInTheDocument();
    expect(fallback.textContent).toContain('TacticalMap');
    expect(fallback.textContent).toContain('Simulated map renderer failure');

    fireEvent.click(screen.getByTestId('error-boundary-retry'));
    expect(screen.getByTestId('recovered-panel')).toBeInTheDocument();
    errSpy.mockRestore();
  });

  it('persists last-known snapshot safely and clears it on logout', () => {
    const now = Date.now();
    saveOfflineSnapshot({
      incidents: [{ uuid: 'sos-cached-1', emergencyType: 'MEDICAL', severity: 9 }],
      nodes: [{ deviceId: 'node-1', batteryLevel: 72 }],
      responders: [],
      teams: [],
      adminHealth: null,
      lastSyncedAtMs: now - 125_000,
    });

    const loaded = loadOfflineSnapshot();
    expect(loaded).not.toBeNull();
    expect(loaded?.incidents).toHaveLength(1);
    expect(loaded?.incidents[0].uuid).toBe('sos-cached-1');
    expect(formatStaleAge(now - 125_000, now)).toBe('2m');

    clearOfflineSnapshot();
    expect(loadOfflineSnapshot()).toBeNull();
  });

  it('renders StaleDataBanner when offline or sync-degraded and hides when fresh & live', () => {
    const onRetry = vi.fn();
    const { rerender } = render(
      <StaleDataBanner
        isOnline={false}
        isOfflineSnapshot={true}
        wsStatus="DISCONNECTED"
        queueError="Network offline"
        lastSyncedAtMs={Date.now() - 90_000}
        cachedIncidentCount={3}
        onRetry={onRetry}
      />
    );

    const banner = screen.getByTestId('stale-data-banner');
    expect(banner).toBeInTheDocument();
    expect(banner.textContent).toContain('3');
    fireEvent.click(screen.getByTestId('stale-retry-btn'));
    expect(onRetry).toHaveBeenCalledTimes(1);

    rerender(
      <StaleDataBanner
        isOnline={true}
        isOfflineSnapshot={false}
        wsStatus="LIVE"
        queueError={null}
        lastSyncedAtMs={Date.now()}
        cachedIncidentCount={3}
        onRetry={onRetry}
      />
    );
    expect(screen.queryByTestId('stale-data-banner')).not.toBeInTheDocument();
  });

  it('hydrates App in offline read-only mode with last-known snapshot when browser is offline', async () => {
    saveOfflineSnapshot({
      incidents: [
        {
          uuid: 'sos-offline-99',
          senderId: 'beacon-99',
          senderName: 'Sector 9 Beacon',
          emergencyType: 'RESCUE',
          severity: 8,
          message: 'Cached offline rescue alert',
          timestamp: Math.floor(Date.now() / 1000) - 180,
          status: 'ACTIVE',
        },
      ],
      nodes: [],
      responders: [],
      teams: [],
      adminHealth: null,
      lastSyncedAtMs: Date.now() - 180_000,
    });

    Object.defineProperty(window.navigator, 'onLine', {
      configurable: true,
      value: false,
    });
    vi.spyOn(api, 'fetchCurrentActor').mockRejectedValue(new TypeError('Failed to fetch'));
    vi.spyOn(api, 'fetchSosPackets').mockRejectedValue(new TypeError('Failed to fetch'));

    render(<App />);

    await waitFor(() => {
      expect(screen.getByTestId('stale-data-banner')).toBeInTheDocument();
    });
    expect(screen.getByTestId('incident-card-sos-offline-99')).toBeInTheDocument();
  });

  it('ships valid PWA manifest and self-hosted Service Worker without caching API/WS traffic', () => {
    const publicDir = path.resolve(process.cwd(), 'public');
    const manifestPath = path.join(publicDir, 'manifest.webmanifest');
    const swPath = path.join(publicDir, 'sw.js');
    expect(fs.existsSync(manifestPath)).toBe(true);
    expect(fs.existsSync(swPath)).toBe(true);

    const manifest = JSON.parse(fs.readFileSync(manifestPath, 'utf-8'));
    expect(manifest.name).toBeTruthy();
    expect(manifest.display).toBe('standalone');
    expect(Array.isArray(manifest.icons)).toBe(true);

    const swSrc = fs.readFileSync(swPath, 'utf-8');
    expect(swSrc).toContain('/api/');
    expect(swSrc).toContain('/ws/');
    expect(swSrc).toContain('caches.open');
  });
});
