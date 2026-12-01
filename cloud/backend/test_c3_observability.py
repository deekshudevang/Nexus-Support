"""Tests for C3 observability: JSON logging w/ request IDs, /healthz, /readyz, /metrics, alert rules."""

import json
import logging
import os
import sys
from pathlib import Path

from fastapi.testclient import TestClient

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import main  # noqa: E402
from app.core.observability import JsonLogFormatter, normalize_metrics_path  # noqa: E402


def test_healthz_readyz_and_request_id_correlation():
    with TestClient(main.app) as client:
        r_h = client.get("/healthz")
        assert r_h.status_code == 200
        assert r_h.json()["database_connected"] is True
        assert r_h.headers.get("X-Request-ID")

        r_r = client.get("/readyz", headers={"X-Request-ID": "req-ops-check-42"})
        assert r_r.status_code == 200
        assert r_r.json()["status"] == "READY"
        assert r_r.headers["X-Request-ID"] == "req-ops-check-42"

        # Sanitization rejects unsafe characters in X-Request-ID
        r_bad = client.get("/healthz", headers={"X-Request-ID": "bad\r\nid<script>"})
        assert "<" not in r_bad.headers["X-Request-ID"]


def test_json_log_formatter_emits_valid_single_line_json():
    formatter = JsonLogFormatter()
    record = logging.LogRecord(
        name="meshlink.backend",
        level=logging.INFO,
        pathname="main.py",
        lineno=1,
        msg="http_request",
        args=(),
        exc_info=None,
    )
    record.request_id = "abc123def456"
    record.method = "GET"
    record.path = "/healthz"
    record.status_code = 200
    record.duration_ms = 1.42

    formatted = formatter.format(record)
    assert "\n" not in formatted
    parsed = json.loads(formatted)
    assert parsed["level"] == "INFO"
    assert parsed["request_id"] == "abc123def456"
    assert parsed["path"] == "/healthz"
    assert parsed["status_code"] == 200


def test_metrics_endpoint_bounded_cardinality_and_prometheus_format():
    assert normalize_metrics_path("/api/v1/maps/regions/cell_162_969_r10/download") == "/api/v1/maps/regions/:id/download"

    with TestClient(main.app) as client:
        client.get("/api/v1/maps/regions/cell_162_969_r10")
        m = client.get("/metrics")
        assert m.status_code == 200
        assert "text/plain" in m.headers["content-type"]
        body = m.text
        assert "# TYPE meshlink_http_requests_total counter" in body
        assert "meshlink_dependency_up{component=\"postgres\"}" in body
        assert "meshlink_push_dlq_pending" in body
        assert "cell_162_969_r10" not in body


def test_prometheus_alert_rules_file_present_and_well_formed():
    alerts_path = Path(__file__).resolve().parent.parent / "monitoring" / "prometheus-alerts.yml"
    assert alerts_path.exists()
    text = alerts_path.read_text(encoding="utf-8")
    for required in (
        "MeshLinkBackendDown",
        "MeshLinkDependencyDown",
        "MeshLinkHighHttp5xxRate",
        "meshlink_http_requests_total",
        "meshlink_push_dlq_pending",
        "meshlink_outbox_unpublished",
    ):
        assert required in text
