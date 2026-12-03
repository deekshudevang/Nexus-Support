import { afterEach, describe, expect, it, vi } from 'vitest';
import { getApiBaseUrl, getWsBaseUrl, loadRuntimeConfig, setRuntimeConfig } from './api';

describe('Runtime /config.json configuration (3.8)', () => {
  afterEach(() => {
    setRuntimeConfig({});
  });

  it('overrides API and WebSocket URLs cleanly from /config.json', async () => {
    const mockFetch = vi.fn().mockResolvedValue({
      ok: true,
      json: async () => ({
        apiUrl: 'https://ops.meshlink.example/',
        wsUrl: 'wss://ws.meshlink.example/',
      }),
    });

    await loadRuntimeConfig(mockFetch);
    expect(mockFetch).toHaveBeenCalledWith('/config.json', { cache: 'no-store' });
    expect(getApiBaseUrl()).toBe('https://ops.meshlink.example');
    expect(getWsBaseUrl()).toBe('wss://ws.meshlink.example');
  });

  it('derives wss:// from runtime apiUrl when wsUrl is omitted', () => {
    setRuntimeConfig({ apiUrl: 'https://relay.meshlink.example' });
    expect(getApiBaseUrl()).toBe('https://relay.meshlink.example');
    expect(getWsBaseUrl()).toBe('wss://relay.meshlink.example');
  });
});
