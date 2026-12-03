export const LOCALE_STORAGE_KEY = 'meshlink_locale';

const MESSAGES = {
  en: {
    'nav.ops': 'OPERATIONS',
    'nav.handover': 'LOGBOOK / SITREP',
    'nav.health': 'HEALTH',
    'nav.admin': 'DEVICES & USERS',
    'nav.audit': 'AUDIT LOG',
    'hud.title': 'MESHLINK COMMAND // INCIDENT DISPATCH',
    'hud.exit': 'EXIT',
    'hud.live': 'WSS LIVE',
    'hud.active': 'ACTIVE:',
    'hud.nodes': 'NODES:',
    'status.ok': 'STATUS: OPERATIONAL',
    'status.lost': 'STATUS: CONNECTION LOST (RECONNECTING)',
    'status.db_degraded': 'STATUS: DATABASE DEGRADED',
  },
  hi: {
    'nav.ops': 'संचालन',
    'nav.handover': 'लॉगबुक / सिटरेप',
    'nav.health': 'सिस्टम स्वास्थ्य',
    'nav.admin': 'उपकरण और उपयोगकर्ता',
    'nav.audit': 'ऑडिट लॉग',
    'hud.title': 'मेशलिंक कमांड // आपातकालीन प्रेषण',
    'hud.exit': 'लॉगआउट',
    'hud.live': 'लाइव स्ट्रीम',
    'hud.active': 'सक्रिय:',
    'hud.nodes': 'नोड्स:',
    'status.ok': 'स्थिति: सामान्य',
    'status.lost': 'स्थिति: कनेक्शन टूटा (पुनः प्रयास)',
    'status.db_degraded': 'स्थिति: डेटाबेस बाधित',
  },
};

export function t(key, locale = 'en') {
  const dict = MESSAGES[locale] || MESSAGES.en;
  return dict[key] || MESSAGES.en[key] || key;
}
