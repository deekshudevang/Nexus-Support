"""Redis-backed shared state for multi-worker rate limiting, WS tickets, ECDSA replay cache, and Pub/Sub."""

import asyncio
import hashlib
import json
import logging
import os
import threading
import time
import uuid
from typing import Awaitable, Callable, Dict, List, Optional, Tuple

from fastapi import HTTPException, status

from app.core import config as core_config

logger = logging.getLogger("meshlink.redis")

WS_BROADCAST_CHANNEL = "meshlink:ws:broadcast"

_RATE_LIMIT_LUA = """
local key = KEYS[1]
local now = tonumber(ARGV[1])
local cutoff = tonumber(ARGV[2])
local limit = tonumber(ARGV[3])
local ttl_ms = tonumber(ARGV[4])
local member = ARGV[5]

redis.call('ZREMRANGEBYSCORE', key, '-inf', cutoff)
local count = redis.call('ZCARD', key)
if count >= limit then
    redis.call('PEXPIRE', key, ttl_ms)
    return {0, count}
end
redis.call('ZADD', key, now, member)
redis.call('PEXPIRE', key, ttl_ms)
return {1, count + 1}
"""

_sync_client = None
_sync_client_url: Optional[str] = None
_sync_client_disabled_until: float = 0.0
_client_lock = threading.Lock()


def get_redis_url() -> str:
    return (os.getenv("REDIS_URL") or getattr(core_config, "REDIS_URL", "") or "").strip()


def is_production() -> bool:
    env = (os.getenv("ENVIRONMENT") or os.getenv("ENV") or core_config.ENVIRONMENT or "development").strip().lower()
    return core_config.is_strict_environment(env)


def reset_client_cache() -> None:
    global _sync_client, _sync_client_url, _sync_client_disabled_until
    with _client_lock:
        if _sync_client is not None:
            try:
                _sync_client.close()
            except Exception:
                pass
        _sync_client = None
        _sync_client_url = None
        _sync_client_disabled_until = 0.0


def get_sync_redis(force_probe: bool = False):
    """
    Return a connected sync Redis client when REDIS_URL is configured and reachable.
    In production, raises RuntimeError if REDIS_URL is missing or unreachable (fail closed).
    In non-production dev/test mode, caches brief backoff if local Redis isn't running.
    """
    global _sync_client, _sync_client_url, _sync_client_disabled_until
    url = get_redis_url()
    if not url:
        if is_production():
            raise RuntimeError("REDIS_URL is required in production")
        return None

    now = time.monotonic()
    with _client_lock:
        if _sync_client is not None and _sync_client_url == url:
            return _sync_client
        if not force_probe and not is_production() and now < _sync_client_disabled_until:
            return None

        try:
            import redis

            client = redis.Redis.from_url(
                url,
                decode_responses=True,
                socket_connect_timeout=1.5,
                socket_timeout=1.5,
            )
            client.ping()
            _sync_client = client
            _sync_client_url = url
            _sync_client_disabled_until = 0.0
            return client
        except Exception as exc:
            if is_production():
                env = core_config.effective_environment()
                raise RuntimeError(f"Production/strict Redis connection failed ({url}, env={env}): unreachable ({exc})") from exc
            _sync_client = None
            _sync_client_url = None
            _sync_client_disabled_until = now + 5.0
            logger.debug("Redis unavailable in %s mode (%s); using in-process fallback", core_config.ENVIRONMENT, exc)
            return None


def verify_redis_startup_or_fail_closed() -> bool:
    """Validate Redis connectivity on application startup; fail closed in staging and production."""
    if is_production():
        client = get_sync_redis(force_probe=True)
        if client is None:
            raise RuntimeError(f"{core_config.effective_environment()} startup aborted: Redis is unreachable")
        logger.info("Redis startup health check OK (%s fail-closed active)", core_config.effective_environment())
        return True
    return get_sync_redis(force_probe=True) is not None


def check_sliding_window_rate_limit(
    bucket: str,
    limit: int,
    window_sec: int,
    in_memory_store: Dict[str, List[float]],
) -> Tuple[bool, int]:
    """
    Sliding-window rate limiter using Redis ZSET when available (multi-worker safe)
    or in-memory bucket in isolated dev/test mode.
    Returns (allowed, current_count).
    """
    now = time.time()
    cutoff = now - window_sec
    client = get_sync_redis()
    if client is not None:
        try:
            redis_key = f"meshlink:rl:{bucket}"
            member = f"{now:.6f}:{uuid.uuid4().hex[:12]}"
            res = client.eval(
                _RATE_LIMIT_LUA,
                1,
                redis_key,
                str(now),
                str(cutoff),
                str(limit),
                str(max(1000, window_sec * 1000)),
                member,
            )
            allowed = int(res[0]) == 1
            count = int(res[1])
            return allowed, count
        except Exception as exc:
            if is_production():
                logger.error("Redis rate limit check failed in production: %s", exc)
                raise HTTPException(
                    status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                    detail="Rate limiting service unavailable",
                ) from exc
            logger.warning("Redis rate limit fallback in dev mode: %s", exc)

    recent = [t for t in in_memory_store.get(bucket, []) if t > cutoff]
    if len(in_memory_store) > 2048:
        stale = [k for k, ts in in_memory_store.items() if not ts or ts[-1] <= cutoff]
        for k in stale:
            in_memory_store.pop(k, None)

    if len(recent) >= limit:
        in_memory_store[bucket] = recent
        return False, len(recent)

    recent.append(now)
    in_memory_store[bucket] = recent
    return True, len(recent)


def clear_rate_limit_prefix(prefix: str = "meshlink:rl:") -> None:
    """Test helper to clear Redis rate-limit keys when running isolated tests."""
    client = get_sync_redis()
    if client is None:
        return
    try:
        keys = list(client.scan_iter(match=f"{prefix}*", count=200))
        if keys:
            client.delete(*keys)
    except Exception:
        pass


def store_ws_ticket(
    ticket: str,
    ttl_sec: int = 30,
    organization_id: str = "org-default",
    user_id: Optional[int] = None,
    token_version: Optional[int] = None,
) -> bool:
    client = get_sync_redis()
    if client is None:
        if is_production():
            raise HTTPException(
                status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                detail="WebSocket ticket store unavailable",
            )
        return False
    try:
        org = organization_id or "org-default"
        payload = json.dumps({"org": org, "uid": user_id, "ver": token_version}) if user_id is not None else org
        client.set(f"meshlink:ws_ticket:{ticket}", payload, ex=ttl_sec)
        return True
    except Exception as exc:
        if is_production():
            raise HTTPException(
                status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                detail="WebSocket ticket store unavailable",
            ) from exc
        logger.warning("Failed storing WS ticket in Redis (%s); falling back locally", exc)
        return False


def consume_ws_ticket_context_redis(ticket: str) -> tuple[Optional[bool], dict]:
    """
    Atomically redeem a WS ticket via Redis GETDEL and recover bound organization_id & user context.
    """
    client = get_sync_redis()
    default_ctx = {"organization_id": "org-default", "user_id": None, "token_version": None}
    if client is None:
        return (False if is_production() else None), default_ctx
    try:
        val = client.getdel(f"meshlink:ws_ticket:{ticket}")
        if val is None:
            return False, default_ctx
        if isinstance(val, str) and val.startswith("{"):
            try:
                parsed = json.loads(val)
                return True, {
                    "organization_id": parsed.get("org") or "org-default",
                    "user_id": parsed.get("uid"),
                    "token_version": parsed.get("ver"),
                }
            except Exception:
                pass
        org_id = val if val != "1" else "org-default"
        return True, {"organization_id": org_id, "user_id": None, "token_version": None}
    except Exception as exc:
        if is_production():
            logger.error("Failed consuming WS ticket in production Redis: %s", exc)
            return False, default_ctx
        return None, default_ctx


def consume_ws_ticket_with_org_redis(ticket: str) -> tuple[Optional[bool], str]:
    ok, ctx = consume_ws_ticket_context_redis(ticket)
    return ok, ctx["organization_id"]


def consume_ws_ticket_redis(ticket: str) -> Optional[bool]:
    ok, _ = consume_ws_ticket_with_org_redis(ticket)
    return ok


def delete_ws_ticket_redis(ticket: str) -> None:
    client = get_sync_redis()
    if client is not None:
        try:
            client.delete(f"meshlink:ws_ticket:{ticket}")
        except Exception:
            pass


def check_and_record_device_replay_redis(replay_key: str, ttl_sec: int) -> Optional[bool]:
    """
    Atomically claim a device nonce/signature replay key using Redis SET NX EX.
    Returns True if fresh/recorded, False if replay detected, None if Redis inactive in dev.
    """
    client = get_sync_redis()
    if client is None:
        return None
    try:
        digest = hashlib.sha256(replay_key.encode("utf-8")).hexdigest()
        ok = client.set(f"meshlink:dev_replay:{digest}", "1", nx=True, ex=max(1, ttl_sec))
        return bool(ok)
    except Exception as exc:
        if is_production():
            raise HTTPException(
                status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                detail="Replay protection store unavailable",
            ) from exc
        return None


def publish_ws_broadcast(payload_json: str) -> bool:
    """Publish serialized WebSocket alert/event payload to Redis Pub/Sub channel."""
    client = get_sync_redis()
    if client is None:
        return False
    try:
        client.publish(WS_BROADCAST_CHANNEL, payload_json)
        return True
    except Exception as exc:
        logger.warning("Redis WS publish failed (%s); falling back to local connections only", exc)
        return False


async def run_ws_pubsub_listener(on_payload: Callable[[str], Awaitable[None]]) -> None:
    """Long-running asyncio task subscribing to Redis Pub/Sub channel across all workers."""
    import redis.asyncio as aioredis

    while True:
        url = get_redis_url()
        if not url:
            await asyncio.sleep(2.0)
            continue

        client = None
        pubsub = None
        try:
            client = aioredis.Redis.from_url(url, decode_responses=True, socket_connect_timeout=2.0)
            await client.ping()
            pubsub = client.pubsub()
            await pubsub.subscribe(WS_BROADCAST_CHANNEL)
            logger.info("Subscribed to Redis WebSocket channel %s", WS_BROADCAST_CHANNEL)
            async for message in pubsub.listen():
                if message and message.get("type") == "message":
                    data = message.get("data")
                    if isinstance(data, str):
                        await on_payload(data)
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            logger.warning("Redis WS Pub/Sub listener reconnecting after error: %s", exc)
            await asyncio.sleep(2.0)
        finally:
            if pubsub is not None:
                try:
                    await pubsub.unsubscribe(WS_BROADCAST_CHANNEL)
                    await pubsub.aclose()
                except Exception:
                    pass
            if client is not None:
                try:
                    await client.aclose()
                except Exception:
                    pass
