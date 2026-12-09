import i18n from 'i18next';
import { initReactI18next } from 'react-i18next';
import en from './locales/en.json';
import hi from './locales/hi.json';
import kn from './locales/kn.json';
import ta from './locales/ta.json';
import te from './locales/te.json';
import bn from './locales/bn.json';
import mr from './locales/mr.json';

export const LOCALE_STORAGE_KEY = 'meshlink_locale';

export const SUPPORTED_LOCALES = [
  { code: 'en', label: 'EN', nativeName: 'English' },
  { code: 'hi', label: 'HI', nativeName: 'हिन्दी' },
  { code: 'kn', label: 'KN', nativeName: 'ಕನ್ನಡ' },
  { code: 'ta', label: 'TA', nativeName: 'தமிழ்' },
  { code: 'te', label: 'TE', nativeName: 'తెలుగు' },
  { code: 'bn', label: 'BN', nativeName: 'বাংলা' },
  { code: 'mr', label: 'MR', nativeName: 'मराठी' },
];

export const resources = {
  en: { translation: en },
  hi: { translation: hi },
  kn: { translation: kn },
  ta: { translation: ta },
  te: { translation: te },
  bn: { translation: bn },
  mr: { translation: mr },
};

const storedLocale =
  typeof window !== 'undefined' && window.localStorage
    ? window.localStorage.getItem(LOCALE_STORAGE_KEY) || 'en'
    : 'en';

const initialLocale = SUPPORTED_LOCALES.some((l) => l.code === storedLocale)
  ? storedLocale
  : 'en';

if (!i18n.isInitialized) {
  i18n.use(initReactI18next).init({
    resources,
    lng: initialLocale,
    fallbackLng: 'en',
    supportedLngs: SUPPORTED_LOCALES.map((l) => l.code),
    interpolation: {
      escapeValue: false,
    },
    react: {
      useSuspense: false,
    },
  });
}

export function getNextLocale(current) {
  const codes = SUPPORTED_LOCALES.map((l) => l.code);
  const idx = codes.indexOf(current);
  return codes[(idx + 1) % codes.length];
}

export function t(key, locale = i18n.language || 'en', vars = {}) {
  const targetLang = SUPPORTED_LOCALES.some((l) => l.code === locale) ? locale : 'en';
  return i18n.getFixedT(targetLang)(key, vars);
}

export default i18n;
