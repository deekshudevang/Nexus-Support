import { useCallback, useEffect, useState } from 'react';
import * as api from '../api';

export const COOKIE_SESSION = api.COOKIE_SESSION_MARKER || '__cookie_session__';

export function useAuthSession({ onResetState } = {}) {
  const [token, setToken] = useState(null);
  const [actor, setActor] = useState(null);
  const [authError, setAuthError] = useState(null);
  const [isAuthenticating, setIsAuthenticating] = useState(false);

  const handleLogout = useCallback(() => {
    if (typeof api.logoutOperator === 'function') {
      api.logoutOperator(token).catch(() => {});
    }
    if (typeof api.setCsrfToken === 'function') {
      api.setCsrfToken(null);
    }
    setToken(null);
    setActor(null);
    if (onResetState) onResetState();
  }, [token, onResetState]);

  useEffect(() => {
    let active = true;
    if (typeof api.fetchCurrentActor === 'function') {
      api.fetchCurrentActor(COOKIE_SESSION)
        .then((actorData) => {
          if (active && actorData && (actorData.actor_id || actorData.username || actorData.role)) {
            setActor(actorData);
            setToken(COOKIE_SESSION);
          }
        })
        .catch(() => {});
    }
    return () => {
      active = false;
    };
  }, []);

  const handleLogin = useCallback(async (inputTokenOrPassword, username = 'operator') => {
    setIsAuthenticating(true);
    setAuthError(null);
    try {
      const res = await api.loginOperator(inputTokenOrPassword, username);
      if (res?.csrf_token && typeof api.setCsrfToken === 'function') {
        api.setCsrfToken(res.csrf_token);
      }
      setToken(COOKIE_SESSION);
    } catch (err) {
      if (err?.status === 429 && err?.message) {
        setAuthError(err.message);
      } else {
        setAuthError('Invalid operator token or password. Access Denied.');
      }
    } finally {
      setIsAuthenticating(false);
    }
  }, []);

  return { token, actor, setActor, authError, isAuthenticating, handleLogin, handleLogout };
}
