"""Performance, Concurrent Load, and Sustained Soak Suite for Nexus Support Backend.

Measures and reports real observed backend metrics using Python stdlib only:
1. Sequential SOS ingestion throughput & latency (p50, p95, p99).
2. Concurrent SOS ingestion load under bounded worker concurrency (ASGITransport or live URL).
3. Authenticated ACK, incident creation, and dispatch assignment latency.
4. WebSocket alert fan-out latency across N active subscribers.
5. Sustained soak loop tracking error rate, latency drift, and process RSS memory delta.
"""

from __future__ import annotations

import argparse
import asyncio
import ctypes
import ctypes.wintypes
import json
import logging
import os
import platform
import sqlite3
import sys
import tempfile
import time
import tracemalloc
from typing import Any, Dict, List, Optional, Sequence

import httpx

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))


def percentile(values: Sequence[float], p: float) -> float:
    """Compute linear-interpolated percentile in pure stdlib (no NumPy required)."""
    if not values:
        return 0.0
    ordered = sorted(float(v) for v in values)
    if len(ordered) == 1:
        return ordered[0]
    rank = (max(0.0, min(100.0, float(p))) / 100.0) * (len(ordered) - 1)
    lo = int(rank)
    hi = min(lo + 1, len(ordered) - 1)
    frac = rank - lo
    return ordered[lo] + (ordered[hi] - ordered[lo]) * frac


def _summarize_latencies(latencies_ms: Sequence[float]) -> Dict[str, Any]:
    if not latencies_ms:
        return {"samples": 0, "p50_ms": 0.0, "p95_ms": 0.0, "p99_ms": 0.0, "min_ms": 0.0, "max_ms": 0.0, "mean_ms": 0.0}
    n = len(latencies_ms)
    return {
        "samples": n,
        "p50_ms": round(percentile(latencies_ms, 50), 2),
        "p95_ms": round(percentile(latencies_ms, 95), 2),
        "p99_ms": round(percentile(latencies_ms, 99), 2),
        "min_ms": round(min(latencies_ms), 2),
        "max_ms": round(max(latencies_ms), 2),
        "mean_ms": round(sum(latencies_ms) / n, 2),
    }


def get_process_rss_mb() -> float:
    """Measure real OS working set / RSS in MiB cross-platform."""
    if sys.platform == "win32":
        class _PROCESS_MEMORY_COUNTERS(ctypes.Structure):
            _fields_ = [
                ("cb", ctypes.wintypes.DWORD),
                ("PageFaultCount", ctypes.wintypes.DWORD),
                ("PeakWorkingSetSize", ctypes.c_size_t),
                ("WorkingSetSize", ctypes.c_size_t),
                ("QuotaPeakPagedPoolUsage", ctypes.c_size_t),
                ("QuotaPagedPoolUsage", ctypes.c_size_t),
                ("QuotaPeakNonPagedPoolUsage", ctypes.c_size_t),
                ("QuotaNonPagedPoolUsage", ctypes.c_size_t),
                ("PagefileUsage", ctypes.c_size_t),
                ("PeakPagefileUsage", ctypes.c_size_t),
            ]

        kernel32 = ctypes.windll.kernel32
        kernel32.GetCurrentProcess.restype = ctypes.wintypes.HANDLE
        kernel32.K32GetProcessMemoryInfo.argtypes = [
            ctypes.wintypes.HANDLE,
            ctypes.POINTER(_PROCESS_MEMORY_COUNTERS),
            ctypes.wintypes.DWORD,
        ]
        kernel32.K32GetProcessMemoryInfo.restype = ctypes.wintypes.BOOL
        counters = _PROCESS_MEMORY_COUNTERS()
        counters.cb = ctypes.sizeof(counters)
        handle = kernel32.GetCurrentProcess()
        if kernel32.K32GetProcessMemoryInfo(handle, ctypes.byref(counters), counters.cb):
            return round(counters.WorkingSetSize / (1024.0 * 1024.0), 2)

    statm = "/proc/self/statm"
    if os.path.exists(statm):
        try:
            parts = open(statm, encoding="utf-8").read().split()
            rss_pages = int(parts[1])
            page_bytes = os.sysconf("SC_PAGE_SIZE")
            return round((rss_pages * page_bytes) / (1024.0 * 1024.0), 2)
        except Exception:
            pass

    if not tracemalloc.is_tracing():
        tracemalloc.start()
    cur, _ = tracemalloc.get_traced_memory()
    return round(max(1.0, cur / (1024.0 * 1024.0)), 2)


def _ensure_sqlite_wal(engine) -> None:
    if getattr(engine, "dialect", None) and engine.dialect.name == "sqlite":
        with engine.connect() as conn:
            conn.exec_driver_sql("PRAGMA journal_mode=WAL;")
            conn.exec_driver_sql("PRAGMA busy_timeout=5000;")


def _seed_benchmark_commander(gw_headers: Dict[str, str], client) -> Dict[str, str]:
    from app.core.database import Base, SessionLocal, engine
    from app.core.rbac import create_access_token
    from app.core.security import hash_password
    from app.models.user import UserModel

    Base.metadata.create_all(bind=engine)
    _ensure_sqlite_wal(engine)
    ts = int(time.time() * 1000)
    db = SessionLocal()
    try:
        user = UserModel(
            username=f"bench_cmd_{ts}",
            email=f"bench_{ts}@rescuemesh.org",
            password_hash=hash_password("Pass123!Safe"),
            role="commander",
            organization_id="org-default",
            status="active",
            is_active=True,
            token_version=1,
            created_at=int(time.time()),
        )
        db.add(user)
        db.commit()
        token = create_access_token(user.id, user.username, user.role, user.token_version, "org-default")
    finally:
        db.close()

    auth_headers = {"Authorization": f"Bearer {token}"}
    warm_id = f"bench_warm_{ts}"
    assert client.post("/api/sync/sos", headers=gw_headers, json=[{
        "uuid": warm_id,
        "senderId": "node_warm",
        "senderName": "Warmup",
        "emergencyType": "MEDICAL",
        "severity": 1,
        "latitude": 13.0,
        "longitude": 76.1,
        "gpsFixAvailable": True,
        "message": "warmup",
        "timestamp": int(time.time()),
        "status": "ACTIVE",
    }]).status_code == 200
    assert client.post(
        f"/api/v1/sos/{warm_id}/ack",
        headers=auth_headers,
        json={"recipient": "warmup", "signature": "ecdsa_valid_bench_warmup_0123456789"},
    ).status_code == 200
    return auth_headers


async def _run_concurrent_sos_load(
    target_app: Any,
    gw_headers: Dict[str, str],
    total_requests: int,
    concurrency: int,
    base_url: Optional[str] = None,
) -> Dict[str, Any]:
    sem = asyncio.Semaphore(max(1, concurrency))
    latencies: List[float] = []
    errors = 0

    transport = None if base_url else httpx.ASGITransport(app=target_app)
    effective_base = base_url or "http://benchserver"

    async with httpx.AsyncClient(transport=transport, base_url=effective_base, timeout=30.0) as aclient:
        async def _send_one(idx: int) -> None:
            nonlocal errors
            async with sem:
                sid = f"bench_conc_{idx}_{time.time_ns()}"
                payload = [{
                    "uuid": sid,
                    "senderId": f"node_c_{idx % 20}",
                    "senderName": f"Concurrent Node {idx}",
                    "emergencyType": "MEDICAL" if idx % 2 == 0 else "RESCUE",
                    "severity": (idx % 5) + 1,
                    "latitude": 12.9716 + (idx * 0.0001),
                    "longitude": 77.5946 + (idx * 0.0001),
                    "gpsFixAvailable": True,
                    "message": f"Concurrent load test packet #{idx}",
                    "timestamp": int(time.time()),
                    "status": "ACTIVE",
                }]
                t0 = time.perf_counter()
                try:
                    resp = await aclient.post("/api/v1/sync/sos", headers=gw_headers, json=payload)
                    latencies.append((time.perf_counter() - t0) * 1000.0)
                    if resp.status_code != 200:
                        errors += 1
                except Exception:
                    latencies.append((time.perf_counter() - t0) * 1000.0)
                    errors += 1

        started = time.perf_counter()
        await asyncio.gather(*(_send_one(i) for i in range(total_requests)))
        wall_sec = max(1e-6, time.perf_counter() - started)

    summary = _summarize_latencies(latencies)
    summary["concurrency"] = concurrency
    summary["errors"] = errors
    summary["error_rate"] = round(errors / max(1, total_requests), 6)
    summary["throughput_req_sec"] = round((total_requests - errors) / wall_sec, 2)
    summary["wall_sec"] = round(wall_sec, 3)
    return summary


async def _run_soak_loop(
    target_app: Any,
    gw_headers: Dict[str, str],
    soak_seconds: float,
    concurrency: int,
    base_url: Optional[str] = None,
) -> Dict[str, Any]:
    from app.services.alert_manager import alert_manager

    start_rss = get_process_rss_mb()
    peak_rss = start_rss
    latencies: List[float] = []
    errors = 0
    iterations = 0
    total_requests = 0
    deadline = time.perf_counter() + max(0.2, float(soak_seconds))
    sem = asyncio.Semaphore(max(1, concurrency))
    transport = None if base_url else httpx.ASGITransport(app=target_app)
    effective_base = base_url or "http://benchserver"

    class _SoakWs:
        def __init__(self) -> None:
            self.count = 0

        async def send_text(self, _text: str) -> None:
            self.count += 1

    ws_sink = _SoakWs()
    await alert_manager.connect(ws_sink, organization_id="org-default")
    started = time.perf_counter()
    try:
        async with httpx.AsyncClient(transport=transport, base_url=effective_base, timeout=30.0) as aclient:
            async def _worker_cycle(idx: int) -> None:
                nonlocal errors, total_requests
                async with sem:
                    sid = f"bench_soak_{idx}_{time.time_ns()}"
                    t0 = time.perf_counter()
                    try:
                        r1 = await aclient.post("/api/v1/sync/sos", headers=gw_headers, json=[{
                            "uuid": sid,
                            "senderId": f"soak_node_{idx % 10}",
                            "senderName": "Soak Node",
                            "emergencyType": "FLOOD",
                            "severity": 4,
                            "latitude": 12.9716,
                            "longitude": 77.5946,
                            "gpsFixAvailable": True,
                            "message": f"Soak packet #{idx}",
                            "timestamp": int(time.time()),
                            "status": "ACTIVE",
                        }])
                        r2 = await aclient.get("/healthz")
                        total_requests += 2
                        latencies.append((time.perf_counter() - t0) * 1000.0)
                        if r1.status_code != 200 or r2.status_code != 200:
                            errors += 1
                    except Exception:
                        total_requests += 2
                        errors += 1
                        latencies.append((time.perf_counter() - t0) * 1000.0)

            while time.perf_counter() < deadline:
                batch_base = iterations * concurrency
                await asyncio.gather(*(_worker_cycle(batch_base + w) for w in range(concurrency)))
                iterations += 1
                rss_now = get_process_rss_mb()
                if rss_now > peak_rss:
                    peak_rss = rss_now
    finally:
        await alert_manager.disconnect(ws_sink)

    wall_sec = round(max(1e-6, time.perf_counter() - started), 3)
    end_rss = get_process_rss_mb()
    summary = _summarize_latencies(latencies)
    summary.update({
        "duration_sec": wall_sec,
        "total_iterations": iterations,
        "total_requests": total_requests,
        "ws_events_delivered": ws_sink.count,
        "errors": errors,
        "error_rate": round(errors / max(1, total_requests), 6),
        "throughput_req_sec": round(total_requests / wall_sec, 2),
        "start_rss_mb": start_rss,
        "peak_rss_mb": round(max(peak_rss, end_rss), 2),
        "end_rss_mb": end_rss,
        "rss_delta_mb": round(end_rss - start_rss, 2),
    })
    return summary


async def _run_ws_fanout_bench(ws_subscribers: int, ws_samples: int) -> Dict[str, Any]:
    from app.services.alert_manager import alert_manager

    class _MockWebSocket:
        def __init__(self, client_id: int) -> None:
            self.client_id = client_id
            self.received: List[str] = []

        async def send_text(self, text: str) -> None:
            self.received.append(text)

    subscribers = [_MockWebSocket(i) for i in range(ws_subscribers)]
    ws_latencies: List[float] = []
    for sub in subscribers:
        await alert_manager.connect(sub, organization_id="org-default")
    try:
        for i in range(ws_samples):
            t_ws = time.perf_counter()
            await alert_manager.broadcast_sos({
                "uuid": f"ws_bench_{i}",
                "organization_id": "org-default",
                "severity": 5,
                "message": "Evacuation alert",
            })
            ws_latencies.append((time.perf_counter() - t_ws) * 1000.0)
    finally:
        for sub in subscribers:
            await alert_manager.disconnect(sub)

    delivered_total = sum(len(s.received) for s in subscribers)
    return {
        "subscribers": ws_subscribers,
        "delivered_messages": delivered_total,
        "samples": len(ws_latencies),
        "p50_ms": round(percentile(ws_latencies, 50), 3),
        "p95_ms": round(percentile(ws_latencies, 95), 3),
        "p99_ms": round(percentile(ws_latencies, 99), 3),
        "max_ms": round(max(ws_latencies), 3) if ws_latencies else 0.0,
        "mean_ms": round(sum(ws_latencies) / len(ws_latencies), 3) if ws_latencies else 0.0,
    }


def run_benchmark(
    *,
    client: Any = None,
    num_sos: int = 200,
    num_acks: int = 100,
    num_incidents: int = 50,
    concurrent_sos_requests: int = 120,
    concurrency: int = 8,
    soak_seconds: float = 10.0,
    ws_subscribers: int = 25,
    ws_samples: int = 30,
    output_path: str = "cloud/backend/benchmark_results.json",
    base_url: Optional[str] = None,
) -> Dict[str, Any]:
    import main as main_mod
    from app.core.database import engine

    if client is None:
        from fastapi.testclient import TestClient
        with TestClient(main_mod.app) as managed_client:
            return run_benchmark(
                client=managed_client,
                num_sos=num_sos,
                num_acks=num_acks,
                num_incidents=num_incidents,
                concurrent_sos_requests=concurrent_sos_requests,
                concurrency=concurrency,
                soak_seconds=soak_seconds,
                ws_subscribers=ws_subscribers,
                ws_samples=ws_samples,
                output_path=output_path,
                base_url=base_url,
            )

    gw_key = next(iter(main_mod.GATEWAY_API_KEYS))
    gw_headers = {"Authorization": f"Bearer {gw_key}"}
    auth_headers = _seed_benchmark_commander(gw_headers, client)

    # 1. Sequential SOS ingestion
    sos_latencies: List[float] = []
    sos_ids: List[str] = []
    t0 = time.perf_counter()
    for i in range(num_sos):
        sid = f"bench_sos_{i}_{time.time_ns()}"
        sos_ids.append(sid)
        packet = [{
            "uuid": sid,
            "senderId": f"node_{i % 20}",
            "senderName": f"Responder {i}",
            "emergencyType": "MEDICAL" if i % 2 == 0 else "FIRE",
            "severity": (i % 5) + 1,
            "latitude": 12.9716 + (i * 0.0001),
            "longitude": 77.5946 + (i * 0.0001),
            "gpsFixAvailable": True,
            "message": f"Benchmark telemetry message sequence #{i}",
            "timestamp": int(time.time()),
            "status": "ACTIVE",
        }]
        req_start = time.perf_counter()
        res = client.post("/api/sync/sos", headers=gw_headers, json=packet)
        sos_latencies.append((time.perf_counter() - req_start) * 1000.0)
        assert res.status_code == 200, f"SOS sync failed: {res.status_code} {res.text}"
    seq_wall = max(1e-6, time.perf_counter() - t0)
    seq_summary = _summarize_latencies(sos_latencies)
    seq_summary["throughput_req_sec"] = round(num_sos / seq_wall, 2)

    # 2. Authenticated ACK processing
    ack_latencies: List[float] = []
    for i in range(min(num_acks, len(sos_ids))):
        sid = sos_ids[i]
        req_start = time.perf_counter()
        res = client.post(
            f"/api/v1/sos/{sid}/ack",
            headers=auth_headers,
            json={"recipient": f"dispatcher_{i % 5}", "signature": f"ecdsa_valid_bench_signature_proof_{i}_0123456789"},
        )
        ack_latencies.append((time.perf_counter() - req_start) * 1000.0)
        assert res.status_code == 200, f"ACK failed with {res.status_code}: {res.text}"

    # 3. Incident creation & responder dispatch
    inc_latencies: List[float] = []
    disp_latencies: List[float] = []
    for i in range(num_incidents):
        res_resp = client.post(
            "/api/v1/responders",
            headers=auth_headers,
            json={"callsign": f"SAR-BENCH-{i}-{time.time_ns() % 100000}", "responder_type": "SAR"},
        )
        assert res_resp.status_code == 201, f"Responder create failed: {res_resp.status_code} {res_resp.text}"
        resp_id = res_resp.json()["id"]

        t_inc = time.perf_counter()
        res_inc = client.post(
            "/api/v1/incidents",
            headers=auth_headers,
            json={"title": f"Benchmark Emergency Sector {i}", "category": "RESCUE", "priority": 2, "severity": 3, "description": "Load test"},
        )
        inc_latencies.append((time.perf_counter() - t_inc) * 1000.0)
        assert res_inc.status_code == 201
        inc_id = res_inc.json()["id"]

        t_disp = time.perf_counter()
        res_disp = client.post(
            f"/api/v1/incidents/{inc_id}/assignments",
            headers=auth_headers,
            json={"responder_id": resp_id},
        )
        disp_latencies.append((time.perf_counter() - t_disp) * 1000.0)
        assert res_disp.status_code == 201

    # 4. Concurrent SOS Load + WebSocket Fan-out + Sustained Soak
    async def _run_async_phases():
        conc = await _run_concurrent_sos_load(
            main_mod.app,
            gw_headers,
            total_requests=concurrent_sos_requests,
            concurrency=concurrency,
            base_url=base_url,
        )
        ws = await _run_ws_fanout_bench(ws_subscribers=ws_subscribers, ws_samples=ws_samples)
        soak = await _run_soak_loop(
            main_mod.app,
            gw_headers,
            soak_seconds=soak_seconds,
            concurrency=concurrency,
            base_url=base_url,
        )
        return conc, ws, soak

    conc_summary, ws_summary, soak_summary = asyncio.run(_run_async_phases())

    metrics = {
        "metadata": {
            "measured_at_utc": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
            "python_version": platform.python_version(),
            "platform": platform.platform(),
            "cpu_count": os.cpu_count() or 1,
            "db_dialect": engine.dialect.name,
            "mode": "live_http" if base_url else "in_process_asgi",
            "concurrency": concurrency,
        },
        "sos_ingestion": seq_summary,
        "concurrent_sos_load": conc_summary,
        "ack_processing": _summarize_latencies(ack_latencies),
        "incident_creation": _summarize_latencies(inc_latencies),
        "dispatch_assignment": _summarize_latencies(disp_latencies),
        "websocket_fanout": ws_summary,
        "soak_stability": soak_summary,
    }

    with open(output_path, "w", encoding="utf-8") as f:
        json.dump(metrics, f, indent=2)
    return metrics


def _parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Nexus Support Backend Load & Soak Suite")
    parser.add_argument("--num-sos", type=int, default=200)
    parser.add_argument("--num-acks", type=int, default=100)
    parser.add_argument("--num-incidents", type=int, default=50)
    parser.add_argument("--concurrent-sos", type=int, default=160)
    parser.add_argument("--concurrency", type=int, default=8)
    parser.add_argument("--soak-seconds", type=float, default=20.0)
    parser.add_argument("--ws-subscribers", type=int, default=25)
    parser.add_argument("--ws-samples", type=int, default=50)
    parser.add_argument("--database-url", default="", help="Optional PostgreSQL URL (defaults to isolated temp SQLite WAL DB)")
    parser.add_argument("--base-url", default="", help="Optional live backend URL instead of in-process ASGI")
    parser.add_argument("--output", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "benchmark_results.json"))
    return parser.parse_args()


if __name__ == "__main__":
    args = _parse_args()
    os.environ["RATE_LIMIT_REQUESTS"] = "100000"
    os.environ["AUTH_RATE_LIMIT_REQUESTS"] = "100000"
    logging.getLogger("httpx").setLevel(logging.WARNING)
    logging.getLogger("meshlink.backend").setLevel(logging.WARNING)

    if args.database_url:
        os.environ["DATABASE_URL"] = args.database_url
        results = run_benchmark(
            num_sos=args.num_sos,
            num_acks=args.num_acks,
            num_incidents=args.num_incidents,
            concurrent_sos_requests=args.concurrent_sos,
            concurrency=args.concurrency,
            soak_seconds=args.soak_seconds,
            ws_subscribers=args.ws_subscribers,
            ws_samples=args.ws_samples,
            output_path=args.output,
            base_url=args.base_url or None,
        )
        print(json.dumps(results, indent=2))
    else:
        with tempfile.TemporaryDirectory(prefix="nexus_bench_", ignore_cleanup_errors=True) as tmp_dir:
            db_file = os.path.join(tmp_dir, "bench_wal.db")
            os.environ["DATABASE_URL"] = f"sqlite:///{db_file}"
            os.environ["DATABASE_PATH"] = db_file
            conn = sqlite3.connect(db_file)
            conn.execute("PRAGMA journal_mode=WAL;")
            conn.close()
            try:
                results = run_benchmark(
                    num_sos=args.num_sos,
                    num_acks=args.num_acks,
                    num_incidents=args.num_incidents,
                    concurrent_sos_requests=args.concurrent_sos,
                    concurrency=args.concurrency,
                    soak_seconds=args.soak_seconds,
                    ws_subscribers=args.ws_subscribers,
                    ws_samples=args.ws_samples,
                    output_path=args.output,
                    base_url=args.base_url or None,
                )
            finally:
                try:
                    from app.core.database import engine
                    engine.dispose()
                except Exception:
                    pass
            print(json.dumps(results, indent=2))
