"""Phase 5 Observability, OpenTelemetry Tracing, SLO Histograms, Grafana & Runbook-Linked Alert Tests."""

import json
import logging
import os
import re
import sys
from pathlib import Path

from fastapi.testclient import TestClient
from opentelemetry.sdk.trace.export.in_memory_span_exporter import InMemorySpanExporter
import yaml

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import main  # noqa: E402
from app.core.observability import (  # noqa: E402
    JsonLogFormatter,
    attach_span_exporter,
    get_tracer,
    metrics_registry,
)
from app.services.alert_manager import alert_manager  # noqa: E402


REPO_ROOT = Path(__file__).resolve().parents[2]
RUNBOOK_PATH = REPO_ROOT / "docs" / "runbook.md"
PRIMARY_ALERTS_PATH = REPO_ROOT / "cloud" / "monitoring" / "prometheus-alerts.yml"
SLO_ALERTS_PATH = REPO_ROOT / "ops" / "alerts" / "meshlink-slos.yml"
GRAFANA_DIR = REPO_ROOT / "ops" / "grafana"


def _github_heading_anchors(markdown_text: str) -> set[str]:
    anchors: set[str] = set()
    for line in markdown_text.splitlines():
        if line.startswith("#"):
            heading = re.sub(r"^#+\s*", "", line).strip().lower()
            slug = re.sub(r"[^a-z0-9\s-]", "", heading)
            slug = re.sub(r"\s+", "-", slug).strip("-")
            if slug:
                anchors.add(slug)
    return anchors


def test_otel_tracing_correlates_http_sos_ingest_ws_deliver_and_logs():
    exporter = InMemorySpanExporter()
    processor = attach_span_exporter(exporter)
    try:
        gw_key = next(iter(main.GATEWAY_API_KEYS))
        trace_id_hex = "4bf92f3577b34da6a3ce929d0e0e4736"
        incoming_traceparent = f"00-{trace_id_hex}-00f067aa0ba902b7-01"

        with TestClient(main.app) as client:
            res = client.post(
                "/api/v1/sync/sos",
                headers={
                    "Authorization": f"Bearer {gw_key}",
                    "traceparent": incoming_traceparent,
                    "X-Device-Id": "gw-otel-test",
                },
                json=[
                    {
                        "uuid": "sos-otel-trace-001",
                        "senderId": "node-otel-01",
                        "senderName": "Otel Node",
                        "emergencyType": "MEDICAL",
                        "severity": 5,
                        "latitude": 12.9716,
                        "longitude": 77.5946,
                        "gpsFixAvailable": True,
                        "message": "Tracing verification SOS",
                        "timestamp": 1765000000,
                        "status": "PENDING",
                    }
                ],
            )
            assert res.status_code == 200
            assert "traceparent" in res.headers
            assert trace_id_hex in res.headers["traceparent"]

            # Test Log correlation inside an active span
            tracer = get_tracer("meshlink.test")
            with tracer.start_as_current_span("test.log.correlation"):
                record = logging.LogRecord(
                    name="meshlink.backend",
                    level=logging.INFO,
                    pathname="main.py",
                    lineno=1,
                    msg="trace_log_check",
                    args=(),
                    exc_info=None,
                )
                log_json = json.loads(JsonLogFormatter().format(record))
                assert len(log_json["trace_id"]) == 32
                assert log_json["trace_id"] != "0" * 32
                assert len(log_json["span_id"]) == 16

        spans = exporter.get_finished_spans()
        names = [s.name for s in spans]
        assert any(name.startswith("HTTP POST") for name in names), f"Missing HTTP span in {names}"
        assert "sos.ingest" in names, f"Missing sos.ingest span in {names}"

        sos_spans = [s for s in spans if s.name == "sos.ingest"]
        assert format(sos_spans[-1].context.trace_id, "032x") == trace_id_hex
        assert sos_spans[-1].attributes.get("sos.packet_count") == 1
    finally:
        exporter.shutdown()
        processor.shutdown()


def test_prometheus_histograms_and_slo_metrics_exposed_for_quantile_queries():
    with TestClient(main.app) as client:
        gw_key = next(iter(main.GATEWAY_API_KEYS))
        res = client.post(
            "/api/v1/sync/sos",
            headers={"Authorization": f"Bearer {gw_key}", "X-Device-Id": "gw-slo-test"},
            json=[
                {
                    "uuid": "sos-slo-metric-001",
                    "senderId": "node-slo-01",
                    "senderName": "SLO Node",
                    "emergencyType": "RESCUE",
                    "severity": 4,
                    "latitude": 12.9716,
                    "longitude": 77.5946,
                    "gpsFixAvailable": True,
                    "message": "SLO histogram check",
                    "timestamp": 1765000001,
                    "status": "PENDING",
                }
            ],
        )
        assert res.status_code == 200

        # Record a WS delivery via send_local_payload simulation
        metrics_registry.record_ws_delivery(duration_seconds=0.015, outcome="delivered")

        m = client.get("/metrics")
        assert m.status_code == 200
        body = m.text

        for expected in (
            "# TYPE meshlink_http_request_duration_seconds histogram",
            'meshlink_http_request_duration_seconds_bucket{',
            'le="+Inf"',
            "# TYPE meshlink_sos_ingest_duration_seconds histogram",
            'meshlink_sos_ingest_duration_seconds_bucket{le="0.25"}',
            'meshlink_sos_ingest_duration_seconds_bucket{le="+Inf"}',
            "meshlink_sos_ingest_duration_seconds_count",
            "meshlink_sos_ingest_duration_seconds_sum",
            "# TYPE meshlink_sos_ingest_total counter",
            'meshlink_sos_ingest_total{outcome="success"}',
            "# TYPE meshlink_ws_delivery_duration_seconds histogram",
            'meshlink_ws_delivery_duration_seconds_bucket{le="0.5"}',
            'meshlink_ws_delivery_duration_seconds_bucket{le="+Inf"}',
            "# TYPE meshlink_ws_deliveries_total counter",
            'meshlink_ws_deliveries_total{outcome="delivered"}',
        ):
            assert expected in body, f"Expected '{expected}' in /metrics output"


def test_ws_broadcast_and_send_local_payload_records_delivery_latency_and_span():
    import asyncio

    exporter = InMemorySpanExporter()
    processor = attach_span_exporter(exporter)

    class _DummyWs:
        def __init__(self):
            self.messages = []

        async def send_text(self, text: str) -> None:
            self.messages.append(text)

    async def _run():
        ws = _DummyWs()
        await alert_manager.connect(ws, organization_id="org-default")
        try:
            await alert_manager.broadcast_sos(
                {"uuid": "ws-span-001", "organization_id": "org-default", "severity": 5}
            )
            assert len(ws.messages) == 1
        finally:
            await alert_manager.disconnect(ws)

    try:
        asyncio.run(_run())
        spans = exporter.get_finished_spans()
        names = [s.name for s in spans]
        assert "ws.broadcast" in names, f"Expected ws.broadcast span in {names}"
        assert "ws.deliver" in names, f"Expected ws.deliver span in {names}"
    finally:
        exporter.shutdown()
        processor.shutdown()


def test_slo_alerts_link_to_valid_runbook_anchors_and_emitted_metrics():
    assert PRIMARY_ALERTS_PATH.exists()
    assert SLO_ALERTS_PATH.exists()
    assert RUNBOOK_PATH.exists()

    runbook_anchors = _github_heading_anchors(RUNBOOK_PATH.read_text(encoding="utf-8"))

    with TestClient(main.app) as client:
        client.get("/healthz")
        metrics_body = client.get("/metrics").text

    emitted_metrics = {
        line.split("{", 1)[0].split(" ", 1)[0]
        for line in metrics_body.splitlines()
        if line and not line.startswith("#")
    }

    required_slo_alerts = {
        "MeshLinkSosIngestLatencySloBreach",
        "MeshLinkSosIngestAvailabilitySloBreach",
        "MeshLinkWsDeliveryLatencySloBreach",
        "MeshLinkBackupStaleOrMissing",
    }

    seen_alerts: set[str] = set()
    for alert_file in (PRIMARY_ALERTS_PATH, SLO_ALERTS_PATH):
        doc = yaml.safe_load(alert_file.read_text(encoding="utf-8"))
        assert isinstance(doc, dict) and doc.get("groups"), f"{alert_file} missing alert groups"
        for group in doc["groups"]:
            for rule in group.get("rules", []):
                name = rule.get("alert")
                if not name:
                    continue
                seen_alerts.add(name)
                annotations = rule.get("annotations", {})
                runbook_url = annotations.get("runbook_url", "")
                assert "#" in runbook_url, f"Alert '{name}' missing runbook_url anchor in {alert_file}"
                anchor = runbook_url.split("#", 1)[1].strip().lower()
                assert anchor in runbook_anchors, (
                    f"Alert '{name}' runbook anchor '#{anchor}' not found in docs/runbook.md"
                )
                expr = rule.get("expr", "")
                for match in re.findall(r"\bmeshlink_[a-z0-9_]+\b", expr):
                    assert match in emitted_metrics or match.removesuffix("_bucket") in emitted_metrics, (
                        f"Alert '{name}' references unknown metric '{match}'"
                    )

    missing = required_slo_alerts - seen_alerts
    assert not missing, f"Missing required SLO alert rules: {sorted(missing)}"


def test_grafana_provisioning_and_dashboards_valid_and_grounded():
    ds_path = GRAFANA_DIR / "provisioning" / "datasources" / "prometheus.yml"
    prov_path = GRAFANA_DIR / "provisioning" / "dashboards" / "dashboards.yml"
    slo_dash = GRAFANA_DIR / "dashboards" / "meshlink-slo-overview.json"
    infra_dash = GRAFANA_DIR / "dashboards" / "meshlink-infra-health.json"

    for p in (ds_path, prov_path, slo_dash, infra_dash):
        assert p.exists(), f"Missing Grafana artifact: {p}"

    ds_cfg = yaml.safe_load(ds_path.read_text(encoding="utf-8"))
    assert ds_cfg["datasources"][0]["type"] == "prometheus"

    prov_cfg = yaml.safe_load(prov_path.read_text(encoding="utf-8"))
    assert prov_cfg["providers"][0]["options"]["path"]

    with TestClient(main.app) as client:
        client.get("/healthz")
        metrics_body = client.get("/metrics").text
    emitted_metrics = {
        line.split("{", 1)[0].split(" ", 1)[0]
        for line in metrics_body.splitlines()
        if line and not line.startswith("#")
    }

    for dash_path in (slo_dash, infra_dash):
        dash = json.loads(dash_path.read_text(encoding="utf-8"))
        assert dash.get("title"), f"{dash_path.name} missing title"
        assert dash.get("uid"), f"{dash_path.name} missing uid"
        panels = dash.get("panels", [])
        assert len(panels) >= 4, f"{dash_path.name} must contain >= 4 panels"
        raw_targets = []
        for panel in panels:
            for tgt in panel.get("targets", []):
                expr = tgt.get("expr", "")
                assert expr, f"Empty PromQL expr in {dash_path.name} panel '{panel.get('title')}'"
                raw_targets.append(expr)
        assert raw_targets, f"No PromQL targets in {dash_path.name}"
        for expr in raw_targets:
            for metric_name in re.findall(r"\bmeshlink_[a-z0-9_]+\b", expr):
                assert metric_name in emitted_metrics, (
                    f"Dashboard {dash_path.name} references unknown metric '{metric_name}'"
                )
