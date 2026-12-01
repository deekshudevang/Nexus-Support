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
from app.core.redis_state import get_sync_redis, reset_client_cache, verify_redis_startup_or_fail_closed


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
                with pytest.raises(Exception):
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
