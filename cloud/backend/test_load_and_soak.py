"""Phase 5.3 load & sustained soak test suite for Nexus Support backend."""

import json
import os
from pathlib import Path
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))


def test_benchmark_module_pure_stdlib_no_numpy_or_fabricated_battery():
    bench_src = (Path(__file__).resolve().parent / "benchmark_load_capacity.py").read_text(encoding="utf-8")
    assert "import numpy" not in bench_src
    assert "estimated_drain_rate_pct_per_hour" not in bench_src
    assert "android_battery_profile" not in bench_src


def test_percentile_and_rss_helpers():
    import benchmark_load_capacity as bench

    assert bench.percentile([10.0, 20.0, 30.0, 40.0, 50.0], 50) == 30.0
    assert bench.percentile([], 95) == 0.0
    p95 = bench.percentile([float(x) for x in range(1, 101)], 95)
    assert 94.0 <= p95 <= 96.0

    rss = bench.get_process_rss_mb()
    assert rss > 5.0


def test_bounded_load_and_soak_execution_zero_errors(tmp_path, monkeypatch):
    from fastapi.testclient import TestClient
    import main
    import benchmark_load_capacity as bench

    # Run inside existing pytest FastAPI app with rate limit temporarily lifted
    monkeypatch.setattr(main, "RATE_LIMIT_REQUESTS", 100000)
    monkeypatch.setattr(main, "AUTH_RATE_LIMIT_REQUESTS", 100000)
    main._ip_request_history.clear()
    main._auth_request_history.clear()

    out_json = tmp_path / "bench_out.json"
    with TestClient(main.app) as client:
        report = bench.run_benchmark(
            client=client,
            num_sos=20,
            num_acks=10,
            num_incidents=5,
            concurrent_sos_requests=24,
            concurrency=4,
            soak_seconds=2.0,
            ws_subscribers=10,
            ws_samples=15,
            output_path=str(out_json),
        )

    assert out_json.exists()
    loaded = json.loads(out_json.read_text(encoding="utf-8"))
    assert loaded["metadata"]["concurrency"] == 4
    assert loaded["sos_ingestion"]["samples"] == 20
    assert loaded["sos_ingestion"]["p95_ms"] > 0.0
    assert loaded["concurrent_sos_load"]["samples"] == 24
    assert loaded["concurrent_sos_load"]["errors"] == 0
    assert loaded["soak_stability"]["duration_sec"] >= 1.5
    assert loaded["soak_stability"]["total_requests"] > 0
    assert loaded["soak_stability"]["errors"] == 0
    assert loaded["soak_stability"]["error_rate"] == 0.0
    assert loaded["websocket_fanout"]["subscribers"] == 10
    assert report["soak_stability"]["peak_rss_mb"] >= report["soak_stability"]["start_rss_mb"] * 0.5
