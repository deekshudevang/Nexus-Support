import { useCallback, useEffect, useState } from 'react';
import * as api from '../api';
import type { ActorProfile } from '../types/tactical';
import { clearOfflineSnapshot, loadOfflineSnapshot } from '../utils/offlineSnapshot';

export const COOKIE_SESSION = api.COOKIE_SESSION_MARKER || '__cookie_session__';

export interface UseAuthSessionOptions {
  onResetState?: () => void;
}

export interface UseAuthSessionResult {
  token: string | null;
  actor: ActorProfile | null;
  setActor: React.Dispatch<React.SetStateAction<ActorProfile | null>>;
  authError: string | null;
  isAuthenticating: boolean;
  isOfflineSnapshot: boolean;
  handleLogin: (inputTokenOrPassword: string, username?: string) => Promise<void>;
  handleLogout: () => void;
  revalidateSession: () => Promise<boolean>;
}

function isAuthRejection(err: unknown): boolean {
  const status = (err as { status?: number } | null)?.status;
  if (status === 401 || status === 403) return true;
  const msg = (err as { message?: string } | null)?.message || '';
  return /\b(401|403)\b/.test(msg);
}

export function useAuthSession({ onResetState }: UseAuthSessionOptions = {}): UseAuthSessionResult {
  const [token, setToken] = useState<string | null>(null);
  const [actor, setActor] = useState<ActorProfile | null>(null);
  const [authError, setAuthError] = useState<string | null>(null);
  const [isAuthenticating, setIsAuthenticating] = useState(false);
  const [isOfflineSnapshot, setIsOfflineSnapshot] = useState(false);

  const handleLogout = useCallback(() => {
    if (typeof api.logoutOperator === 'function') {
      api.logoutOperator(token || COOKIE_SESSION).catch(() => {});
    }
    if (typeof api.setCsrfToken === 'function') {
      api.setCsrfToken(null);
    }
    clearOfflineSnapshot();
    setToken(null);
    setActor(null);
    setIsOfflineSnapshot(false);
    if (onResetState) onResetState();
  }, [token, onResetState]);

  const revalidateSession = useCallback(async (): Promise<boolean> => {
    if (typeof api.fetchCurrentActor !== 'function') return false;
    try {
      const actorData = await api.fetchCurrentActor(COOKIE_SESSION);
      if (
        actorData &&
        ((actorData as ActorProfile & { actor_id?: string }).actor_id || actorData.username || actorData.role)
      ) {
        setActor(actorData);
        setToken(COOKIE_SESSION);
        setIsOfflineSnapshot(false);
        return true;
      }
      return false;
    } catch (err) {
      if (isAuthRejection(err)) {
        clearOfflineSnapshot();
        setToken(null);
        setActor(null);
        setIsOfflineSnapshot(false);
        return false;
      }
      const cached = loadOfflineSnapshot();
      if (cached) {
        setIsOfflineSnapshot(true);
      }
      return false;
    }
  }, []);

  useEffect(() => {
    let active = true;
    if (typeof api.fetchCurrentActor === 'function') {
      api
        .fetchCurrentActor(COOKIE_SESSION)
        .then((actorData) => {
          if (
            active &&
            actorData &&
            ((actorData as ActorProfile & { actor_id?: string }).actor_id ||
              actorData.username ||
              actorData.role)
          ) {
            setActor(actorData);
            setToken(COOKIE_SESSION);
            setIsOfflineSnapshot(false);
          }
        })
        .catch((err) => {
          if (!active) return;
          if (isAuthRejection(err)) {
            clearOfflineSnapshot();
            return;
          }
          const cached = loadOfflineSnapshot();
          if (cached && typeof navigator !== 'undefined' && navigator.onLine === false) {
            setIsOfflineSnapshot(true);
          }
        });
    }
    return () => {
      active = false;
    };
  }, []);

  const handleLogin = useCallback(async (inputTokenOrPassword: string, username = 'operator') => {
    setIsAuthenticating(true);
    setAuthError(null);
    try {
      const res = await api.loginOperator(inputTokenOrPassword, username);
      if (res?.csrf_token && typeof api.setCsrfToken === 'function') {
        api.setCsrfToken(res.csrf_token);
      }
      setIsOfflineSnapshot(false);
      setToken(COOKIE_SESSION);
    } catch (err) {
      const httpErr = err as { status?: number; message?: string } | null;
      if (httpErr?.status === 429 && httpErr?.message) {
        setAuthError(httpErr.message);
      } else {
        setAuthError('Invalid operator token or password. Access Denied.');
      }
    } finally {
      setIsAuthenticating(false);
    }
  }, []);

  return {
    token,
    actor,
    setActor,
    authError,
    isAuthenticating,
    isOfflineSnapshot,
    handleLogin,
    handleLogout,
    revalidateSession,
  };
}
