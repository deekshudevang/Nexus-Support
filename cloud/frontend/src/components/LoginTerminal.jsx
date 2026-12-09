import React, { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ShieldAlert, KeyRound, AlertTriangle, Lock, User } from 'lucide-react';
import '../i18n';

export default function LoginTerminal({ onAuthenticate, authError, isAuthenticating }) {
  const { t } = useTranslation();
  const [usernameInput, setUsernameInput] = useState('operator');
  const [tokenInput, setTokenInput] = useState('');

  const handleSubmit = (e) => {
    e.preventDefault();
    if (!tokenInput.trim()) return;
    onAuthenticate(tokenInput.trim(), usernameInput.trim() || 'operator');
  };

  return (
    <div className="min-h-screen w-screen bg-[var(--bg-void)] text-[var(--text-main)] flex flex-col items-center justify-center p-4 font-sans">
      <div className="w-full max-w-md bg-[var(--bg-surface)] border border-[var(--border-tactical)] rounded-lg shadow-xl p-6 relative">
        <div className="flex items-center gap-3 mb-4 border-b border-[var(--border-tactical)] pb-4">
          <div className="p-2.5 bg-[var(--bg-panel)] border border-[var(--border-tactical)] rounded">
            <ShieldAlert className="w-6 h-6 text-[var(--accent-sos)]" aria-hidden="true" />
          </div>
          <div>
            <h1 className="font-bold text-base text-[var(--text-main)] tracking-wide uppercase">
              {t('login.title')}
            </h1>
            <p className="text-xs text-[var(--text-muted)] font-medium">
              {t('login.subtitle')}
            </p>
          </div>
        </div>

        <p className="text-xs text-[var(--text-muted)] mb-5 leading-relaxed">
          {t('login.restricted_notice')}
        </p>

        {authError && (
          <div
            data-testid="auth-error"
            role="alert"
            className="mb-4 p-3 bg-[#450a0a] border border-[#dc2626] text-[#fecaca] text-xs rounded flex items-start gap-2.5"
          >
            <AlertTriangle className="w-4 h-4 text-[#ef4444] shrink-0 mt-0.5" aria-hidden="true" />
            <div className="space-y-0.5">
              <span className="font-bold block uppercase tracking-wider">{t('login.auth_rejected')}</span>
              <span className="text-[11px] block text-[#fecaca]">{authError}</span>
            </div>
          </div>
        )}

        <form onSubmit={handleSubmit} className="space-y-4">
          <div>
            <label
              htmlFor="operator-username-input"
              className="block text-xs font-semibold text-[var(--text-muted)] uppercase mb-1.5 flex items-center gap-1.5"
            >
              <User className="w-3.5 h-3.5 text-[var(--accent-cyan)]" aria-hidden="true" />
              <span>{t('login.username_label')}</span>
            </label>
            <input
              id="operator-username-input"
              data-testid="username-input"
              type="text"
              autoComplete="username"
              value={usernameInput}
              onChange={(e) => setUsernameInput(e.target.value)}
              placeholder={t('login.username_placeholder')}
              className="w-full min-h-[44px] bg-[var(--bg-void)] border border-[var(--border-tactical)] rounded text-[var(--text-main)] px-3 py-2 text-xs focus:border-[var(--accent-cyan)] outline-none transition-all font-mono"
            />
          </div>

          <div>
            <label
              htmlFor="operator-token-input"
              className="block text-xs font-semibold text-[var(--text-muted)] uppercase mb-1.5 flex items-center gap-1.5"
            >
              <KeyRound className="w-3.5 h-3.5 text-[var(--accent-cyan)]" aria-hidden="true" />
              <span>{t('login.token_label')}</span>
            </label>
            <input
              id="operator-token-input"
              data-testid="token-input"
              type="password"
              autoComplete="current-password"
              value={tokenInput}
              onChange={(e) => setTokenInput(e.target.value)}
              placeholder={t('login.token_placeholder')}
              className="w-full min-h-[44px] bg-[var(--bg-void)] border border-[var(--border-tactical)] rounded text-[var(--text-main)] px-3 py-2 text-xs focus:border-[var(--accent-cyan)] outline-none transition-all font-mono"
            />
          </div>

          <button
            data-testid="auth-submit"
            type="submit"
            disabled={isAuthenticating || !tokenInput.trim()}
            className={`w-full min-h-[44px] py-2.5 rounded font-semibold text-xs uppercase tracking-wider flex items-center justify-center gap-2 transition-all ${
              isAuthenticating || !tokenInput.trim()
                ? 'bg-[var(--bg-panel)] text-[var(--text-dim)] border border-[var(--border-tactical)] cursor-not-allowed'
                : 'bg-[var(--accent-blue)] hover:opacity-95 text-white border border-blue-400 shadow'
            }`}
          >
            <Lock className="w-4 h-4" aria-hidden="true" />
            <span>{isAuthenticating ? t('login.verifying') : t('login.sign_in')}</span>
          </button>
        </form>
      </div>
    </div>
  );
}
