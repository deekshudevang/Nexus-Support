import React, { useState, useEffect, useRef } from 'react';
import { ShieldAlert, KeyRound, AlertTriangle, Lock, Eye, EyeOff } from 'lucide-react';
import { markUserGesture } from '../sound';

export default function LoginTerminal({
  onAuthenticate,
  authError,
  isAuthenticating,
  lockoutSeconds = 0,
}) {
  const [tokenInput, setTokenInput] = useState('');
  const [showToken, setShowToken] = useState(false);
  const autoHideRef = useRef(null);

  useEffect(() => {
    return () => {
      if (autoHideRef.current) clearTimeout(autoHideRef.current);
    };
  }, []);

  const revealTemporarily = () => {
    setShowToken(true);
    if (autoHideRef.current) clearTimeout(autoHideRef.current);
    autoHideRef.current = setTimeout(() => {
      setShowToken(false);
    }, 10000);
  };

  const hideToken = () => {
    if (autoHideRef.current) clearTimeout(autoHideRef.current);
    setShowToken(false);
  };

  const toggleReveal = () => {
    if (showToken) {
      hideToken();
    } else {
      revealTemporarily();
    }
  };

  const isLockedOut = lockoutSeconds > 0;

  const handleSubmit = (e) => {
    e.preventDefault();
    markUserGesture();
    if (!tokenInput.trim() || isLockedOut) return;
    hideToken();
    onAuthenticate(tokenInput.trim());
  };

  return (
    <div className="h-screen w-screen bg-[#0b0f19] text-[#f8fafc] flex flex-col items-center justify-center p-4 font-sans">
      <div className="w-full max-w-md bg-[#111827] border border-[#475569] rounded-lg p-6 relative">
        <div className="flex items-center gap-3 mb-4 border-b border-[#334155] pb-4">
          <div className="p-2.5 bg-[#1e293b] border border-[#475569] rounded">
            <ShieldAlert className="w-6 h-6 text-[#f87171]" aria-hidden="true" />
          </div>
          <div>
            <h1 className="font-bold text-base text-[#f8fafc] tracking-wide uppercase">
              MESHLINK COMMAND TERMINAL
            </h1>
            <p className="text-xs text-[#94a3b8] font-medium">
              EMERGENCY OPERATIONS // DISPATCH CONSOLE
            </p>
          </div>
        </div>

        <p className="text-xs text-[#cbd5e1] mb-5 leading-relaxed">
          Access restricted to authorized incident dispatchers and disaster response coordinators. Enter operator security credential to initialize console.
        </p>

        {isLockedOut && (
          <div
            role="alert"
            data-testid="login-lockout-banner"
            className="mb-4 p-3 bg-[#450a0a] border border-[#dc2626] text-[#fecaca] text-xs rounded flex items-start gap-2.5"
          >
            <AlertTriangle className="w-4 h-4 text-[#f87171] shrink-0 mt-0.5" aria-hidden="true" />
            <div>
              <span className="font-bold block uppercase tracking-wider">Rate Limit Lockout</span>
              <span className="text-xs block text-[#fecaca]">
                Too many failed authentication attempts. Retry allowed in {lockoutSeconds}s.
              </span>
            </div>
          </div>
        )}

        {!isLockedOut && authError && (
          <div
            role="alert"
            data-testid="auth-error"
            className="mb-4 p-3 bg-[#450a0a] border border-[#dc2626] text-[#fecaca] text-xs rounded flex items-start gap-2.5"
          >
            <AlertTriangle className="w-4 h-4 text-[#f87171] shrink-0 mt-0.5" aria-hidden="true" />
            <div className="space-y-0.5">
              <span className="font-bold block uppercase tracking-wider">Authentication Rejected</span>
              <span className="text-xs block text-[#fecaca]">{authError}</span>
            </div>
          </div>
        )}

        <form onSubmit={handleSubmit} className="space-y-4">
          <div>
            <label
              htmlFor="operator-token-input"
              className="block text-xs font-semibold text-[#cbd5e1] uppercase mb-1.5 flex items-center gap-1.5"
            >
              <KeyRound className="w-3.5 h-3.5 text-[#38bdf8]" aria-hidden="true" />
              <span>Operator Credential / Token</span>
            </label>
            <div className="flex items-stretch gap-1.5">
              <input
                id="operator-token-input"
                data-testid="token-input"
                type={showToken ? 'text' : 'password'}
                autoComplete="current-password"
                value={tokenInput}
                disabled={isLockedOut}
                onChange={(e) => setTokenInput(e.target.value)}
                placeholder="Enter operator token or password"
                className="flex-1 min-h-[44px] bg-[#0b0f19] border border-[#475569] rounded text-[#f8fafc] px-3 py-2 text-xs font-mono"
              />
              <button
                type="button"
                data-testid="toggle-token-visibility"
                onClick={toggleReveal}
                onMouseDown={revealTemporarily}
                onMouseUp={hideToken}
                aria-label={showToken ? 'Hide token' : 'Show token for 10 seconds'}
                title="Click or hold to reveal (auto-hides in 10s)"
                className="min-h-[44px] min-w-[44px] px-3 bg-[#1e293b] hover:bg-[#334155] text-[#cbd5e1] border border-[#475569] rounded flex items-center justify-center"
              >
                {showToken ? (
                  <EyeOff className="w-4 h-4 text-[#38bdf8]" aria-hidden="true" />
                ) : (
                  <Eye className="w-4 h-4 text-[#94a3b8]" aria-hidden="true" />
                )}
              </button>
            </div>
          </div>

          <button
            data-testid="auth-submit"
            type="submit"
            disabled={isAuthenticating || isLockedOut || !tokenInput.trim()}
            className={`w-full min-h-[44px] py-2.5 rounded font-semibold text-xs uppercase tracking-wider flex items-center justify-center gap-2 transition-colors ${
              isAuthenticating || isLockedOut || !tokenInput.trim()
                ? 'bg-[#1e293b] text-[#94a3b8] border border-[#475569] cursor-not-allowed'
                : 'bg-[#1d4ed8] hover:bg-[#1e40af] text-white border border-[#3b82f6]'
            }`}
          >
            <Lock className="w-4 h-4" aria-hidden="true" />
            <span>
              {isLockedOut
                ? `LOCKED (${lockoutSeconds}S)`
                : isAuthenticating
                ? 'VERIFYING CREDENTIALS...'
                : 'SIGN IN TO DISPATCH CONSOLE'}
            </span>
          </button>
        </form>
      </div>
    </div>
  );
}
