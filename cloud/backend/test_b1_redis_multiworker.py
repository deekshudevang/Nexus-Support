"""Tests for B1: Redis shared rate limiting, single-use WS tickets, ECDSA replay, pub/sub across 2 Uvicorn workers, and fail-closed production check."""

import json
import os
import socket
import subprocess
import sys
import tempfile
import time

import httpx
import pytest
import websockets

from app.core.config import validate_production_configuration
from app.core.redis_state import reset_client_cache, verify_redis_startup_or_fail_closed


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def _wait_ready(base_url: str, timeout_sec: float = 15.0) -> None:
    deadline = time.time() + timeout_sec
    last_err = None
    while time.time() < deadline:
        try:
            r = httpx.get(f"{base_url}/health", timeout=1.0)
            if r.status_code == 200:
                return
        except Exception as exc:
            last_err = exc
        time.sleep(0.2)
    raise RuntimeError(f"Worker at {base_url} failed to become healthy: {last_err}")


def _redis_reachable(url: str) -> bool:
    try:
        import redis
        c = redis.Redis.from_url(url, socket_connect_timeout=1.0, socket_timeout=1.0)
        return bool(c.ping())
    except Exception:
        return False


def test_production_config_requires_redis_and_fails_closed_when_unreachable(monkeypatch):
    with pytest.raises(RuntimeError, match="REDIS_URL"):
        validate_production_configuration(
            "production",
            {"prod-gw-key-99"},
            {"prod-op-tok-99"},
            ["https://dispatch.example.org"],
            database_url="postgresql://user:pass@db:5432/rescuemesh",
            jwt_secret="super-strong-prod-jwt-secret-key-at-least-32-chars",
            redis_url="",
        )

    monkeypatch.setenv("ENVIRONMENT", "production")
    monkeypatch.setenv("REDIS_URL", "redis://127.0.0.1:6399/0")
    reset_client_cache()
    try:
        with pytest.raises(RuntimeError, match="Production Redis connection failed|unreachable"):
            verify_redis_startup_or_fail_closed()
    finally:
        reset_client_cache()


@pytest.mark.asyncio
async def test_two_uvicorn_workers_share_rate_limit_ticket_and_pubsub_over_redis():
    redis_url = os.getenv("TEST_REDIS_URL", "redis://127.0.0.1:6379/15")
    if not _redis_reachable(redis_url):
        pytest.skip(f"Live Redis server not reachable at {redis_url}")

    import redis as sync_redis
    rconn = sync_redis.Redis.from_url(redis_url, decode_responses=True)
    rconn.flushdb()

    port1 = _free_port()
    port2 = _free_port()
    url1 = f"http://127.0.0.1:{port1}"
    url2 = f"http://127.0.0.1:{port2}"
    ws1_base = f"ws://127.0.0.1:{port1}"
    ws2_base = f"ws://127.0.0.1:{port2}"

    backend_dir = os.path.dirname(os.path.abspath(__file__))
    with tempfile.TemporaryDirectory() as tmpdir:
        db_file = os.path.join(tmpdir, "b1_multiworker.db")
        env = os.environ.copy()
        env.update({
            "ENVIRONMENT": "development",
            "DATABASE_URL": "",
            "DATABASE_PATH": db_file,
            "REDIS_URL": redis_url,
            "RATE_LIMIT_REQUESTS": "6",
            "RATE_LIMIT_WINDOW_SEC": "60",
            "GATEWAY_API_KEYS": "meshlink_gw_dev_secret",
            "OPERATOR_TOKENS": "op_token_valid_1",
            "CORS_ORIGINS": f"{url1},{url2},http://localhost:5173",
        })

        # Initialize shared DB schema once before spawning both workers
        subprocess.run(
            [sys.executable, "-c", "import main; main.init_db()"],
            cwd=backend_dir,
            env=env,
            check=True,
        )

        p1 = subprocess.Popen(
            [sys.executable, "-m", "uvicorn", "main:app", "--host", "127.0.0.1", "--port", str(port1)],
            cwd=backend_dir,
            env=env,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        p2 = subprocess.Popen(
            [sys.executable, "-m", "uvicorn", "main:app", "--host", "127.0.0.1", "--port", str(port2)],
            cwd=backend_dir,
            env=env,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )

        try:
            _wait_ready(url1)
            _wait_ready(url2)

            headers = {"Authorization": "Bearer op_token_valid_1"}
            gw_headers = {"X-Gateway-Key": "meshlink_gw_dev_secret"}

            # 1. Mint ticket on Worker 1, redeem on Worker 2, verify replay fails on Worker 1
            t_resp = httpx.post(f"{url1}/api/v1/auth/ws-ticket", headers=headers, timeout=5.0)
            assert t_resp.status_code == 200
            ticket_cross = t_resp.json()["ticket"]

            t2_resp = httpx.post(f"{url2}/api/v1/auth/ws-ticket", headers=headers, timeout=5.0)
            assert t2_resp.status_code == 200
            ticket_w1 = t2_resp.json()["ticket"]

            async with (
                websockets.connect(f"{ws1_base}/ws/alerts?ticket={ticket_w1}") as ws_w1,
                websockets.connect(f"{ws2_base}/ws/alerts?ticket={ticket_cross}") as ws_w2,
            ):
                auth_1 = json.loads(await ws_w1.recv())
                auth_2 = json.loads(await ws_w2.recv())
                assert auth_1["type"] == "authenticated"
                assert auth_2["type"] == "authenticated"

                # Redeeming cross-worker ticket a second time on Worker 1 must fail
                with pytest.raises((websockets.exceptions.WebSocketException, OSError)):
                    async with websockets.connect(f"{ws1_base}/ws/alerts?ticket={ticket_cross}") as ws_dup:
                        await ws_dup.recv()

                # 2. SOS ingested on Worker 1 reaches WS clients on BOTH Worker 1 and Worker 2
                sos_payload = [{
                    "uuid": "b1-cross-worker-sos-1",
                    "senderId": "node-b1-1",
                    "senderName": "MultiWorker Relay",
                    "emergencyType": "MEDICAL",
                    "severity": 9,
                    "latitude": 12.9716,
                    "longitude": 77.5946,
                    "gpsFixAvailable": True,
                    "message": "Cross-worker Redis broadcast test",
                    "timestamp": int(time.time()),
                    "status": "ACTIVE",
                    "hopCount": 1,
                }]
                sync_resp = httpx.post(f"{url1}/api/v1/sync/sos", json=sos_payload, headers=gw_headers, timeout=5.0)
                assert sync_resp.status_code == 200

                msg_w1 = json.loads(await ws_w1.recv())
                msg_w2 = json.loads(await ws_w2.recv())
                assert msg_w1["type"] == "sos_alert"
                assert msg_w2["type"] == "sos_alert"
                assert msg_w1["packet"]["uuid"] == "b1-cross-worker-sos-1"
                assert msg_w2["packet"]["uuid"] == "b1-cross-worker-sos-1"

            # 3. Shared rate limit: requests already sent (t_resp + t2_resp + sync_resp = 3).
            # Send 3 more split across Worker 1 and Worker 2, then 7th hits 429 on Worker 2.
            for idx in range(3):
                target = url1 if idx % 2 == 0 else url2
                r = httpx.get(f"{target}/api/sos", headers=headers, timeout=5.0)
                assert r.status_code == 200, f"Unexpected {r.status_code} at idx={idx}"

            limited = httpx.get(f"{url2}/api/sos", headers=headers, timeout=5.0)
            assert limited.status_code == 429
        finally:
            p1.terminate()
            p2.terminate()
            p1.wait(timeout=5)
            p2.wait(timeout=5)
            rconn.flushdb()


@pytest.mark.parametrize("bad_env", ["prod", "stag", "qa", "invalid"])
def test_unknown_environment_refuses_to_start(bad_env):
    with pytest.raises(RuntimeError, match="Invalid ENVIRONMENT"):
        validate_production_configuration(
            bad_env,
            {"prod-gw-key-99"},
            {"prod-op-tok-99"},
            ["https://dispatch.example.org"],
        )

    backend_dir = os.path.dirname(os.path.abspath(__file__))
    env = os.environ.copy()
    env["ENVIRONMENT"] = bad_env
    proc = subprocess.run(
        [sys.executable, "-c", "import app.core.config"],
        cwd=backend_dir,
        env=env,
        capture_output=True,
        text=True,
    )
    assert proc.returncode != 0
    assert "Invalid ENVIRONMENT" in (proc.stderr + proc.stdout)


def test_test_environment_is_allowed_for_startup():
    backend_dir = os.path.dirname(os.path.abspath(__file__))
    env = os.environ.copy()
    env["ENVIRONMENT"] = "test"
    env.pop("CORS_ORIGINS", None)
    env.pop("REDIS_URL", None)
    env["DATABASE_URL"] = ""
    proc = subprocess.run(
        [sys.executable, "-c", "import app.core.config as c; assert c.ENVIRONMENT == 'test'"],
        cwd=backend_dir,
        env=env,
        capture_output=True,
        text=True,
    )
    assert proc.returncode == 0, proc.stderr


@pytest.mark.parametrize(
    ("kwargs", "err_pattern"),
    [
        ({"gateway_keys": {"meshlink_gw_dev_secret"}}, "Unsafe staging configuration"),
        ({"operator_tokens": {"meshlink_op_dev_secret"}}, "Unsafe staging configuration"),
        ({"allowed_origins": []}, "Unsafe staging configuration"),
        ({"allowed_origins": ["http://staging.example.org"]}, "Unsafe staging configuration"),
        ({"allowed_origins": ["https://localhost:8443"]}, "Unsafe staging configuration"),
        ({"allowed_origins": ["*"]}, "Unsafe staging configuration"),
        ({"jwt_secret": ""}, "JWT_SECRET"),
        ({"jwt_secret": "short-secret"}, "JWT_SECRET"),
        ({"database_url": "sqlite:///./staging.db"}, "SQLite"),
        ({"database_url": ""}, "SQLite"),
        ({"redis_url": ""}, "REDIS_URL"),
        ({"redis_url": "http://localhost:6379/0"}, "REDIS_URL"),
    ],
)
def test_staging_enforces_production_strict_checks(kwargs, err_pattern):
    params = {
        "environment": "staging",
        "gateway_keys": {"staging-gw-key-99"},
        "operator_tokens": {"staging-op-tok-99"},
        "allowed_origins": ["https://staging.rescuemesh.org"],
        "database_url": "postgresql+psycopg2://user:pass@db.internal:5432/rescuemesh",
        "jwt_secret": "super-strong-staging-jwt-secret-key-at-least-32-chars",
        "redis_url": "rediss://redis.internal:6380/0",
    }
    params.update(kwargs)
    with pytest.raises(RuntimeError, match=err_pattern):
        validate_production_configuration(**params)


def test_staging_fails_closed_when_redis_unreachable_and_disables_docs(monkeypatch):
    import main

    monkeypatch.setenv("ENVIRONMENT", "staging")
    monkeypatch.setenv("REDIS_URL", "redis://127.0.0.1:6399/0")
    reset_client_cache()
    try:
        with pytest.raises(RuntimeError, match="unreachable"):
            verify_redis_startup_or_fail_closed()
    finally:
        reset_client_cache()

    staging_app = main.create_app("staging")
    assert staging_app.openapi_url is None
    assert staging_app.docs_url is None
    with pytest.raises(RuntimeError, match="Invalid ENVIRONMENT"):
        main.create_app("unknown-env")


@pytest.mark.parametrize("strict_env", ["staging", "production"])
def test_strict_environments_remove_in_memory_ws_ticket_fallback(monkeypatch, strict_env):
    from fastapi import HTTPException
    from app.core import config as core_config
    from app.core import redis_state, security

    monkeypatch.setattr(core_config, "ENVIRONMENT", strict_env)
    monkeypatch.setenv("ENVIRONMENT", strict_env)
    monkeypatch.setattr(redis_state, "get_sync_redis", lambda force_probe=False: None)
    security._ws_tickets.clear()

    with pytest.raises(HTTPException) as exc_info:
        security.generate_ws_ticket(organization_id="org-strict", user_id=42, token_version=3)
    assert exc_info.value.status_code == 503
    assert security._ws_tickets == {}

    # Even if an entry were present in _ws_tickets, strict mode must ignore it completely
    forged_ticket = "in-memory-fallback-ticket-must-fail"
    security._ws_tickets[forged_ticket] = (time.time() + 60.0, "org-strict", 42, 3)
    try:
        assert security.consume_ws_ticket_context(forged_ticket) is None
    finally:
        security._ws_tickets.pop(forged_ticket, None)


def test_ws_ticket_redis_ttl_and_single_use_across_two_workers(monkeypatch):
    from app.core import config as core_config
    from app.core import redis_state, security

    class _FakeSharedRedis:
        def __init__(self):
            self.now = 1000.0
            self.data = {}

        def _purge_expired(self, key: str) -> None:
            item = self.data.get(key)
            if item is not None and self.now >= item[1]:
                self.data.pop(key, None)

        def set(self, key: str, value: str, ex: int = 30, nx: bool = False):
            self._purge_expired(key)
            if nx and key in self.data:
                return False
            self.data[key] = (value, self.now + ex)
            return True

        def getdel(self, key: str):
            self._purge_expired(key)
            item = self.data.pop(key, None)
            return item[0] if item is not None else None

        def delete(self, *keys: str):
            for k in keys:
                self.data.pop(k, None)

    shared_redis = _FakeSharedRedis()
    monkeypatch.setattr(core_config, "ENVIRONMENT", "production")
    monkeypatch.setenv("ENVIRONMENT", "production")
    monkeypatch.setattr(redis_state, "get_sync_redis", lambda force_probe=False: shared_redis)
    security._ws_tickets.clear()

    # Worker 1 mints ticket bound to user_id=7, token_version=2, org-alpha
    ticket_w1 = security.generate_ws_ticket(organization_id="org-alpha", user_id=7, token_version=2)
    assert security._ws_tickets == {}

    # Worker 2 consumes the exact ticket once
    ctx = security.consume_ws_ticket_context(ticket_w1)
    assert ctx == {"organization_id": "org-alpha", "user_id": 7, "token_version": 2}

    # Replay on Worker 1 must fail (single-use atomic GETDEL)
    assert security.consume_ws_ticket_context(ticket_w1) is None

    # Expired ticket (TTL elapsed) must fail even if untouched
    ticket_exp = security.generate_ws_ticket(organization_id="org-alpha", user_id=7, token_version=2)
    shared_redis.now += 31.0
    assert security.consume_ws_ticket_context(ticket_exp) is None
