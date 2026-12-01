"""Sustained HTTP + WebSocket load test & latency percentile reporter for MeshLink Backend (C6)."""

import argparse
import asyncio
import json
import os
import statistics
import subprocess
import sys
import time
import urllib.request
import uuid
from pathlib import Path
from typing import Dict, List

import httpx
import websockets


def percentile(values: List[float], pct: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    idx = min(len(ordered) - 1, max(0, int(round((pct / 100.0) * (len(ordered) - 1)))))
    return ordered[idx]


async def ws_listener(ws_url: str, op_headers: Dict[str, str], base_url: str, stop_at: float, stats: dict) -> None:
    async with httpx.AsyncClient(base_url=base_url, timeout=5.0) as client:
        r = await client.post("/api/auth/ws-ticket", headers=op_headers)
        r.raise_for_status()
        ticket = r.json()["ticket"]

    uri = f"{ws_url}/ws/alerts?ticket={ticket}"
    try:
        async with websockets.connect(uri) as ws:
            welcome = json.loads(await asyncio.wait_for(ws.recv(), timeout=5.0))
            if welcome.get("type") == "authenticated":
                stats["ws_connected"] += 1
            while time.perf_counter() < stop_at:
                try:
                    raw = await asyncio.wait_for(ws.recv(), timeout=0.5)
                    msg = json.loads(raw)
                    if msg.get("type") == "sos_alert":
                        stats["ws_alerts_received"] += 1
                except asyncio.TimeoutError:
                    continue
    except Exception:
        stats["ws_errors"] += 1


async def http_worker(
    worker_id: int,
    base_url: str,
    gw_headers: Dict[str, str],
    op_headers: Dict[str, str],
    stop_at: float,
    latencies_ms: List[float],
    errors: List[str],
) -> None:
    lat_base = 12.97 + (worker_id * 0.005)
    lon_base = 77.59 + (worker_id * 0.005)
    async with httpx.AsyncClient(base_url=base_url, timeout=10.0) as client:
        seq = 0
        while time.perf_counter() < stop_at:
            seq += 1
            t0 = time.perf_counter()
            try:
                if seq % 3 != 0:
                    payload = [
                        {
                            "uuid": f"load-{worker_id}-{seq}-{uuid.uuid4().hex[:8]}",
                            "senderId": f"load-node-{worker_id}",
                            "senderName": f"Load Node {worker_id}",
                            "emergencyType": "MEDICAL",
                            "severity": 6,
                            "latitude": lat_base + (seq % 5) * 0.0005,
                            "longitude": lon_base + (seq % 5) * 0.0005,
                            "gpsFixAvailable": True,
                            "message": f"Sustained load probe #{seq}",
                            "timestamp": int(time.time()),
                            "status": "ACTIVE",
                            "hopCount": 1,
                        }
                    ]
                    resp = await client.post("/api/v1/sync/sos", json=payload, headers=gw_headers)
                else:
                    resp = await client.get("/api/v1/incidents?limit=25", headers=op_headers)

                dt_ms = (time.perf_counter() - t0) * 1000.0
                latencies_ms.append(dt_ms)
                if resp.status_code >= 400:
                    errors.append(f"HTTP {resp.status_code} on {resp.request.url.path}")
            except Exception as exc:
                latencies_ms.append((time.perf_counter() - t0) * 1000.0)
                errors.append(str(exc))


async def run_load(
    base_url: str,
    ws_url: str,
    duration_sec: float,
    concurrency: int,
    ws_clients: int,
) -> dict:
    gw_key = os.getenv("LOAD_GW_KEY", "meshlink_gw_dev_secret")
    op_tok = os.getenv("LOAD_OP_TOKEN", "meshlink_op_dev_secret")
    gw_headers = {"X-Gateway-Key": gw_key}
    op_headers = {"Authorization": f"Bearer {op_tok}"}

    stop_at = time.perf_counter() + duration_sec
    latencies_ms: List[float] = []
    errors: List[str] = []
    ws_stats = {"ws_connected": 0, "ws_alerts_received": 0, "ws_errors": 0}

    t_start = time.perf_counter()
    tasks = [
        asyncio.create_task(ws_listener(ws_url, op_headers, base_url, stop_at, ws_stats))
        for _ in range(ws_clients)
    ]
    await asyncio.sleep(0.6)
    tasks.extend(
        asyncio.create_task(http_worker(i, base_url, gw_headers, op_headers, stop_at, latencies_ms, errors))
        for i in range(concurrency)
    )
    await asyncio.gather(*tasks)
    elapsed = max(0.001, time.perf_counter() - t_start)

    total = len(latencies_ms)
    err_rate = (len(errors) / total) if total else 1.0
    return {
        "duration_sec": round(elapsed, 2),
        "concurrency": concurrency,
        "ws_clients": ws_clients,
        "total_http_requests": total,
        "throughput_rps": round(total / elapsed, 2),
        "http_errors": len(errors),
        "error_rate_pct": round(err_rate * 100.0, 3),
        "p50_ms": round(percentile(latencies_ms, 50), 2),
        "p95_ms": round(percentile(latencies_ms, 95), 2),
        "p99_ms": round(percentile(latencies_ms, 99), 2),
        "mean_ms": round(statistics.mean(latencies_ms), 2) if latencies_ms else 0.0,
        **ws_stats,
        "sample_errors": errors[:5],
    }


def _wait_ready(url: str, timeout: float = 25.0) -> None:
    deadline = time.perf_counter() + timeout
    while time.perf_counter() < deadline:
        try:
            with urllib.request.urlopen(f"{url}/readyz", timeout=2.0) as r:
                if r.status == 200:
                    return
        except Exception:
            pass
        time.sleep(0.3)
    raise RuntimeError(f"Server at {url} did not become ready within {timeout}s")


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description="MeshLink sustained HTTP + WebSocket load benchmark")
    parser.add_argument("--base-url", default="http://127.0.0.1:8000")
    parser.add_argument("--duration", type=float, default=12.0)
    parser.add_argument("--concurrency", type=int, default=8)
    parser.add_argument("--ws-clients", type=int, default=8)
    parser.add_argument("--max-p95-ms", type=float, default=1500.0)
    parser.add_argument("--workers", type=int, default=1 if os.name == "nt" else 2)
    parser.add_argument("--spawn-server", action="store_true", help="Spawn local uvicorn against Postgres+Redis for benchmark")
    args = parser.parse_args(argv)

    proc = None
    base_url = args.base_url.rstrip("/")
    ws_url = base_url.replace("https://", "wss://").replace("http://", "ws://")

    try:
        if args.spawn_server:
            port = 8199
            base_url = f"http://127.0.0.1:{port}"
            ws_url = f"ws://127.0.0.1:{port}"
            backend_dir = str(Path(__file__).resolve().parents[2] / "cloud" / "backend")
            env = os.environ.copy()
            env.setdefault("ENVIRONMENT", "development")
            env.setdefault("DATABASE_URL", "postgresql://rescuemesh:rescuemesh_dev_secret@127.0.0.1:5432/rescuemesh")
            env.setdefault("REDIS_URL", "redis://127.0.0.1:6379/0")
            env["RATE_LIMIT_REQUESTS"] = "20000"
            env["AUTH_RATE_LIMIT_REQUESTS"] = "1000"
            proc = subprocess.Popen(
                [sys.executable, "-m", "uvicorn", "main:app", "--host", "127.0.0.1", "--port", str(port), "--workers", str(args.workers), "--log-level", "warning"],
                cwd=backend_dir,
                env=env,
            )
            _wait_ready(base_url)

        summary = asyncio.run(
            run_load(
                base_url=base_url,
                ws_url=ws_url,
                duration_sec=args.duration,
                concurrency=args.concurrency,
                ws_clients=args.ws_clients,
            )
        )
        print(json.dumps(summary, indent=2))
        if summary["http_errors"] > 0 or summary["p95_ms"] > args.max_p95_ms:
            return 1
        return 0
    finally:
        if proc is not None:
            proc.terminate()
            try:
                proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                proc.kill()


if __name__ == "__main__":
    sys.exit(main())
