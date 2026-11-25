import React, { useEffect, useRef, useState } from 'react';
import {
  AlertTriangle,
  Eye,
  EyeOff,
  Loader2,
  Lock,
  Moon,
  ShieldAlert,
  Sun,
} from 'lucide-react';
import { getApiBaseUrl } from '../api';
import { markUserGesture } from '../sound';

export default function LoginTerminal({
  onAuthenticate,
  authError,
  isAuthenticating = false,
  lockoutSeconds = 0,
  sunlightMode = false,
  onToggleSunlightMode,
  gatewayStatus: controlledGatewayStatus,
}) {
  const [tokenInput, setTokenInput] = useState('');
  const [showToken, setShowToken] = useState(false);
  const [localSunlight, setLocalSunlight] = useState(false);
  const [probedGatewayStatus, setProbedGatewayStatus] = useState(() =>
    typeof navigator !== 'undefined' && navigator.onLine === false
      ? 'unreachable'
      : 'checking'
  );

  const autoHideRef = useRef(null);
  const effectiveSunlight = onToggleSunlightMode ? sunlightMode : localSunlight;
  const gatewayStatus = controlledGatewayStatus || probedGatewayStatus;
  const appVersion =
    typeof __APP_VERSION__ !== 'undefined' ? __APP_VERSION__ : '1.0.0';

  useEffect(() => {
    return () => {
      if (autoHideRef.current) clearTimeout(autoHideRef.current);
    };
  }, []);

  useEffect(() => {
    if (controlledGatewayStatus) return undefined;

    let active = true;
    const controller =
      typeof AbortController !== 'undefined' ? new AbortController() : null;

    const probeHealth = async () => {
      if (typeof navigator !== 'undefined' && navigator.onLine === false) {
        if (active) setProbedGatewayStatus('unreachable');
        return;
      }
      try {
        const res = await fetch(`${getApiBaseUrl()}/health`, {
          method: 'GET',
          signal: controller?.signal,
        });
        if (active) {
          setProbedGatewayStatus(res.ok ? 'reachable' : 'unreachable');
        }
      } catch {
        if (active) setProbedGatewayStatus('unreachable');
      }
    };

    probeHealth();
    const handleOnline = () => probeHealth();
    const handleOffline = () => {
      if (active) setProbedGatewayStatus('unreachable');
    };
    window.addEventListener('online', handleOnline);
    window.addEventListener('offline', handleOffline);

    return () => {
      active = false;
      controller?.abort();
      window.removeEventListener('online', handleOnline);
      window.removeEventListener('offline', handleOffline);
    };
  }, [controlledGatewayStatus]);

  const hideToken = () => {
    if (autoHideRef.current) clearTimeout(autoHideRef.current);
    setShowToken(false);
  };

  const toggleReveal = () => {
    if (showToken) {
      hideToken();
    } else {
      setShowToken(true);
      if (autoHideRef.current) clearTimeout(autoHideRef.current);
      autoHideRef.current = setTimeout(() => {
        setShowToken(false);
      }, 10000);
    }
  };

  const handleToggleTheme = () => {
    if (onToggleSunlightMode) {
      onToggleSunlightMode();
    } else {
      setLocalSunlight((prev) => !prev);
    }
  };

  const isLockedOut = lockoutSeconds > 0;
  const isSubmitDisabled = isAuthenticating || isLockedOut || !tokenInput.trim();

  const handleSubmit = (e) => {
    e.preventDefault();
    markUserGesture();
    if (isSubmitDisabled) return;
    const credential = tokenInput.trim();
    hideToken();
    onAuthenticate?.(credential);
  };

  return (
    <div
      data-testid="login-screen"
      className={`min-h-screen w-full overflow-y-auto bg-[#0b0f19] text-[#f8fafc] flex flex-col items-center justify-center p-4 sm:p-6 font-sans ${
        effectiveSunlight && !onToggleSunlightMode ? 'theme-sunlight sunlight-mode' : ''
      }`}
    >
      <main className="w-full max-w-[440px] bg-[#111827] border border-[#334155] rounded-lg p-6 space-y-4 my-auto">
        {/* Header Bar */}
        <div className="flex items-start justify-between gap-3 pb-4 border-b border-[#334155]">
          <div className="flex items-center gap-3 min-w-0">
            <div className="w-10 h-10 bg-[#1e293b] border border-[#334155] rounded flex items-center justify-center shrink-0">
              <ShieldAlert className="w-5 h-5 text-[#f87171]" aria-hidden="true" />
            </div>
            <div className="min-w-0">
              <h1 className="text-base sm:text-lg font-bold tracking-tight text-[#f8fafc] uppercase leading-tight">
                MESHLINK COMMAND TERMINAL
              </h1>
              <p className="text-xs text-[#94a3b8] font-medium mt-0.5 truncate">
                EMERGENCY OPERATIONS // DISPATCH CONSOLE
              </p>
            </div>
          </div>

          <button
            type="button"
            data-testid="login-sunlight-toggle"
            aria-label={effectiveSunlight ? 'Switch to dark mode' : 'Switch to sunlight mode'}
            aria-pressed={effectiveSunlight}
            onClick={handleToggleTheme}
            className="min-w-[44px] min-h-[44px] bg-[#1e293b] hover:bg-[#334155] text-[#f8fafc] border border-[#475569] rounded flex items-center justify-center shrink-0"
          >
            {effectiveSunlight ? (
              <Moon className="w-4 h-4 text-[#0369a1]" aria-hidden="true" />
            ) : (
              <Sun className="w-4 h-4 text-[#38bdf8]" aria-hidden="true" />
            )}
          </button>
        </div>

        {/* Single Short Instruction */}
        <p className="text-xs text-[#cbd5e1] leading-5">
          Enter your operator security credential to initialize dispatch control.
        </p>

        {/* Credential Form */}
        <form onSubmit={handleSubmit} className="space-y-4" noValidate>
          <div>
            <label
              htmlFor="operator-token-input"
              className="block text-xs font-semibold text-[#cbd5e1] mb-2"
            >
              Operator credential
            </label>
            <div className="relative w-full">
              <input
                id="operator-token-input"
                data-testid="token-input"
                type={showToken ? 'text' : 'password'}
                autoFocus
                autoComplete="off"
                spellCheck={false}
                value={tokenInput}
                disabled={isLockedOut || isAuthenticating}
                onChange={(e) => setTokenInput(e.target.value)}
                aria-invalid={Boolean(authError || isLockedOut)}
                aria-describedby={
                  isLockedOut || authError ? 'login-inline-alert' : undefined
                }
                className="w-full min-h-[44px] bg-[#0b0f19] border border-[#475569] rounded text-[#f8fafc] pl-3 pr-12 py-2.5 text-sm font-mono focus:border-[#38bdf8]"
              />
              <button
                type="button"
                data-testid="toggle-token-visibility"
                onClick={toggleReveal}
                disabled={isLockedOut}
                aria-label={showToken ? 'Hide token' : 'Show token'}
                className="absolute right-0 inset-y-0 min-w-[44px] min-h-[44px] flex items-center justify-center text-[#cbd5e1] hover:text-[#f8fafc] disabled:opacity-50 rounded-r"
              >
                {showToken ? (
                  <EyeOff className="w-4 h-4 text-[#38bdf8]" aria-hidden="true" />
                ) : (
                  <Eye className="w-4 h-4 text-[#94a3b8]" aria-hidden="true" />
                )}
              </button>
            </div>
          </div>

          {/* Inline Validation / Server / Rate-Limit Alert */}
          {(isLockedOut || authError) && (
            <div
              id="login-inline-alert"
              role="alert"
              data-testid={isLockedOut ? 'login-lockout-banner' : 'auth-error'}
              className="p-3 bg-[#450a0a] border border-[#dc2626] text-[#fecaca] text-xs rounded flex items-start gap-2.5"
            >
              <AlertTriangle
                className="w-4 h-4 text-[#f87171] shrink-0 mt-0.5"
                aria-hidden="true"
              />
              <div className="space-y-0.5 min-w-0">
                <p className="font-bold">
                  {isLockedOut ? 'Rate limit lockout' : 'Authentication rejected'}
                </p>
                <p className="text-xs leading-4">
                  {isLockedOut
                    ? `Too many failed authentication attempts. Retry allowed in ${lockoutSeconds}s.`
                    : authError}
                </p>
              </div>
            </div>
          )}

          {/* Submit Action */}
          <button
            data-testid="auth-submit"
            type="submit"
            disabled={isSubmitDisabled}
            className={`w-full min-h-[44px] px-4 py-2.5 rounded font-semibold text-xs uppercase tracking-wider flex items-center justify-center gap-2 border ${
              isSubmitDisabled
                ? 'bg-[#1e293b] text-[#94a3b8] border-[#334155] cursor-not-allowed'
                : 'bg-[#0369a1] hover:bg-[#0284c7] text-white border-[#38bdf8] cursor-pointer'
            }`}
          >
            {isAuthenticating ? (
              <Loader2
                className="w-4 h-4 animate-spin motion-reduce:animate-none"
                aria-hidden="true"
              />
            ) : (
              <Lock className="w-4 h-4" aria-hidden="true" />
            )}
            <span>
              {isLockedOut
                ? `Locked (${lockoutSeconds}s)`
                : isAuthenticating
                ? 'Authenticating...'
                : 'Sign in to dispatch console'}
            </span>
          </button>
        </form>

        {/* Honest Gateway Status Footer */}
        <footer
          data-testid="login-gateway-footer"
          className="pt-3 border-t border-[#334155] flex items-center justify-between gap-2 text-[11px] font-mono text-[#94a3b8]"
        >
          <span className="flex items-center gap-2 min-w-0">
            <span
              aria-hidden="true"
              className={`w-2 h-2 rounded-full inline-block shrink-0 ${
                gatewayStatus === 'reachable'
                  ? 'bg-[#34d399]'
                  : gatewayStatus === 'checking'
                  ? 'bg-[#fbbf24]'
                  : 'bg-[#ef4444]'
              }`}
            />
            <span
              className={
                gatewayStatus === 'reachable'
                  ? 'text-[#34d399]'
                  : gatewayStatus === 'checking'
                  ? 'text-[#cbd5e1]'
                  : 'text-[#fca5a5]'
              }
            >
              {gatewayStatus === 'reachable'
                ? 'Gateway reachable'
                : gatewayStatus === 'checking'
                ? 'Checking gateway...'
                : 'Gateway unreachable'}
            </span>
          </span>
          <span className="shrink-0">v{appVersion}</span>
        </footer>
      </main>
    </div>
  );
}
