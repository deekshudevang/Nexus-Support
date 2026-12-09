import React from 'react';
import { describe, it, expect, beforeEach } from 'vitest';
import { render, screen, fireEvent, act } from '@testing-library/react';
import i18n, { resources, SUPPORTED_LOCALES, t } from './i18n';
import TopHUD from './components/TopHUD';
import IncidentQueue from './components/IncidentQueue';
import en from './locales/en.json';

function flattenKeys(obj, prefix = '') {
  const out = {};
  for (const [k, v] of Object.entries(obj)) {
    const nextKey = prefix ? `${prefix}.${k}` : k;
    if (v && typeof v === 'object' && !Array.isArray(v)) {
      Object.assign(out, flattenKeys(v, nextKey));
    } else {
      out[nextKey] = String(v);
    }
  }
  return out;
}

function extractPlaceholders(str) {
  return (str.match(/\{\{[a-zA-Z0-9_]+\}\}/g) || []).sort();
}

describe('Web Command Console i18next 7-locale catalogs', () => {
  beforeEach(async () => {
    await i18n.changeLanguage('en');
  });

  it('ships complete key and placeholder parity across en, hi, kn, ta, te, bn, mr', () => {
    const enFlat = flattenKeys(en);
    const enKeys = Object.keys(enFlat).sort();
    expect(enKeys.length).toBeGreaterThanOrEqual(190);

    for (const { code } of SUPPORTED_LOCALES) {
      const cat = resources[code]?.translation;
      expect(cat, `Missing catalog for ${code}`).toBeDefined();
      const locFlat = flattenKeys(cat);
      expect(Object.keys(locFlat).sort(), `Key mismatch for ${code}`).toEqual(enKeys);

      for (const k of enKeys) {
        expect(locFlat[k].trim().length, `Empty value for ${code}.${k}`).toBeGreaterThan(0);
        expect(extractPlaceholders(locFlat[k]), `Placeholder mismatch on ${code}.${k}`).toEqual(
          extractPlaceholders(enFlat[k])
        );
      }

      if (code !== 'en') {
        expect(locFlat['queue.title']).not.toEqual(enFlat['queue.title']);
        expect(locFlat['hud.connection_lost_banner']).not.toEqual(enFlat['hud.connection_lost_banner']);
      }
    }
  });

  it('switches TopHUD and IncidentQueue text dynamically across all 7 locales', async () => {
    const { rerender } = render(
      <>
        <TopHUD
          wsStatus="LIVE"
          activeIncidentCount={2}
          unreadSosCount={1}
          activeNodesCount={4}
          totalNodesCount={5}
          onRefresh={() => {}}
          onLogout={() => {}}
          soundEnabled={true}
          onToggleSound={() => {}}
          locale="en"
          onToggleLocale={() => {}}
          onSelectLocale={(code) => i18n.changeLanguage(code)}
        />
        <IncidentQueue incidents={[]} />
      </>
    );

    expect(screen.getByText('ACTIVE SOS QUEUE')).toBeInTheDocument();

    const select = screen.getByTestId('locale-select');
    for (const { code } of SUPPORTED_LOCALES) {
      await act(async () => {
        fireEvent.change(select, { target: { value: code } });
        await i18n.changeLanguage(code);
      });

      rerender(
        <>
          <TopHUD
            wsStatus="LIVE"
            activeIncidentCount={2}
            unreadSosCount={1}
            activeNodesCount={4}
            totalNodesCount={5}
            onRefresh={() => {}}
            onLogout={() => {}}
            soundEnabled={true}
            onToggleSound={() => {}}
            locale={code}
            onToggleLocale={() => {}}
            onSelectLocale={(next) => i18n.changeLanguage(next)}
          />
          <IncidentQueue incidents={[]} />
        </>
      );

      expect(screen.getByText(t('queue.title', code))).toBeInTheDocument();
      expect(screen.getByText(t('hud.title', code))).toBeInTheDocument();
    }
  });
});
