"""Structured JSON logging, OpenTelemetry tracing, and Prometheus SLO histograms/metrics."""

from contextvars import ContextVar
import json
import logging
import os
import re
import threading
import time
import urllib.error
import urllib.request
from typing import Any, Dict, Iterable, Mapping, Optional, Sequence, Tuple

from opentelemetry import trace
from opentelemetry.context import Context
from opentelemetry.sdk.resources import Resource
from opentelemetry.sdk.trace import TracerProvider
from opentelemetry.sdk.trace.export import (
    BatchSpanProcessor,
    SimpleSpanProcessor,
    SpanExportResult,
    SpanExporter,
)
from opentelemetry.trace import SpanKind, Status, StatusCode
from opentelemetry.trace.propagation.tracecontext import TraceContextTextMapPropagator

request_id_var: ContextVar[str] = ContextVar("request_id", default="-")
actor_id_var: ContextVar[str] = ContextVar("actor_id", default="-")
organization_id_var: ContextVar[str] = ContextVar("organization_id", default="-")

_DYNAMIC_SEGMENT_RE = re.compile(
    r"^(cell_-?\d+_-?\d+_r\d+|[0-9a-fA-F]{8}-[0-9a-fA-F-]{27}|[0-9]+|[A-Za-z0-9_-]{20,})$"
)

_HTTP_LATENCY_BUCKETS: Tuple[float, ...] = (
    0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0, float("inf")
)
_SLO_LATENCY_BUCKETS: Tuple[float, ...] = (
    0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, float("inf")
)

_PROPAGATOR = TraceContextTextMapPropagator()
_TRACING_LOCK = threading.Lock()
_TRACER_PROVIDER: Optional[TracerProvider] = None


class _OtlpHttpJsonSpanExporter(SpanExporter):
    """Minimal OTLP/HTTP JSON exporter using Python stdlib when OTEL_EXPORTER_OTLP_ENDPOINT is set."""

    def __init__(self, endpoint: str, timeout_sec: float = 2.0) -> None:
        base = endpoint.rstrip("/")
        self._url = base if base.endswith("/v1/traces") else f"{base}/v1/traces"
        self._timeout_sec = timeout_sec

    def export(self, spans: Sequence[Any]) -> SpanExportResult:
        if not spans:
            return SpanExportResult.SUCCESS
        resource_attrs = [
            {"key": k, "value": {"stringValue": str(v)}}
            for k, v in (spans[0].resource.attributes or {}).items()
        ]
        otel_spans = []
        for sp in spans:
            ctx = sp.get_span_context()
            parent = sp.parent
            attrs = [
                {"key": str(k), "value": {"stringValue": str(v)}}
                for k, v in (sp.attributes or {}).items()
            ]
            item: Dict[str, Any] = {
                "traceId": format(ctx.trace_id, "032x"),
                "spanId": format(ctx.span_id, "016x"),
                "name": sp.name,
                "kind": int(sp.kind.value) if hasattr(sp.kind, "value") else 1,
                "startTimeUnixNano": str(sp.start_time or 0),
                "endTimeUnixNano": str(sp.end_time or 0),
                "attributes": attrs,
                "status": {"code": int(sp.status.status_code.value) if sp.status else 0},
            }
            if parent is not None and parent.span_id:
                item["parentSpanId"] = format(parent.span_id, "016x")
            otel_spans.append(item)

        payload = json.dumps({
            "resourceSpans": [{
                "resource": {"attributes": resource_attrs},
                "scopeSpans": [{"scope": {"name": "meshlink.backend"}, "spans": otel_spans}],
            }]
        }).encode("utf-8")
        req = urllib.request.Request(
            self._url,
            data=payload,
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=self._timeout_sec) as resp:
                if 200 <= resp.status < 300:
                    return SpanExportResult.SUCCESS
                return SpanExportResult.FAILURE
        except (urllib.error.URLError, OSError):
            return SpanExportResult.FAILURE

    def shutdown(self) -> None:
        return None


def configure_tracing() -> TracerProvider:
    """Initialize global OpenTelemetry TracerProvider once (with optional OTLP HTTP exporter)."""
    global _TRACER_PROVIDER
    with _TRACING_LOCK:
        if _TRACER_PROVIDER is not None:
            return _TRACER_PROVIDER
        env = (os.getenv("ENVIRONMENT") or os.getenv("ENV") or "development").strip().lower()
        service_name = os.getenv("OTEL_SERVICE_NAME", "meshlink-gateway-backend").strip() or "meshlink-gateway-backend"
        provider = TracerProvider(
            resource=Resource.create({
                "service.name": service_name,
                "deployment.environment": env,
            })
        )
        otlp_endpoint = os.getenv("OTEL_EXPORTER_OTLP_ENDPOINT", "").strip()
        if otlp_endpoint:
            provider.add_span_processor(BatchSpanProcessor(_OtlpHttpJsonSpanExporter(otlp_endpoint)))
        trace.set_tracer_provider(provider)
        _TRACER_PROVIDER = provider
        return provider


def attach_span_exporter(exporter: SpanExporter) -> SimpleSpanProcessor:
    """Attach an additional span processor (e.g., InMemorySpanExporter in tests)."""
    provider = configure_tracing()
    processor = SimpleSpanProcessor(exporter)
    provider.add_span_processor(processor)
    return processor


def get_tracer(name: str = "meshlink.backend"):
    configure_tracing()
    return trace.get_tracer(name)


def extract_trace_context(carrier: Mapping[str, Any]) -> Context:
    normalized = {str(k).lower(): str(v) for k, v in carrier.items() if v is not None}
    return _PROPAGATOR.extract(normalized)


def inject_trace_context(carrier: Dict[str, Any]) -> None:
    _PROPAGATOR.inject(carrier)


def current_trace_span_ids() -> Tuple[str, str]:
    span = trace.get_current_span()
    ctx = span.get_span_context() if span is not None else None
    if ctx is not None and ctx.is_valid:
        return format(ctx.trace_id, "032x"), format(ctx.span_id, "016x")
    return "0" * 32, "0" * 16


def sanitize_request_id(raw: str | None) -> str | None:
    if not raw:
        return None
    cleaned = re.sub(r"[^A-Za-z0-9._-]", "", raw.strip())[:64]
    return cleaned or None


def normalize_metrics_path(path: str) -> str:
    """Collapse high-cardinality ID path segments so Prometheus series remain bounded."""
    if not path:
        return "/"
    parts = [p for p in path.split("/") if p]
    normalized = []
    for part in parts:
        if _DYNAMIC_SEGMENT_RE.match(part):
            normalized.append(":id")
        else:
            normalized.append(part)
    return "/" + "/".join(normalized)


class JsonLogFormatter(logging.Formatter):
    """Emits single-line JSON log records with request_id and OpenTelemetry trace/span correlation."""

    def format(self, record: logging.LogRecord) -> str:
        trace_id, span_id = current_trace_span_ids()
        payload = {
            "ts": self.formatTime(record, "%Y-%m-%dT%H:%M:%S") + f".{int(record.msecs):03d}Z",
            "level": record.levelname,
            "logger": record.name,
            "request_id": getattr(record, "request_id", None) or request_id_var.get("-"),
            "trace_id": getattr(record, "trace_id", None) or trace_id,
            "span_id": getattr(record, "span_id", None) or span_id,
            "actor_id": getattr(record, "actor_id", None) or actor_id_var.get("-"),
            "organization_id": getattr(record, "organization_id", None) or organization_id_var.get("-"),
            "message": record.getMessage(),
        }
        for extra_key in ("method", "path", "status_code", "duration_ms"):
            val = getattr(record, extra_key, None)
            if val is not None:
                payload[extra_key] = val
        if record.exc_info:
            payload["exception"] = self.formatException(record.exc_info)
        return json.dumps(payload, ensure_ascii=False)


def configure_structured_logging() -> None:
    """Apply JsonLogFormatter to console stream handlers when LOG_FORMAT=json or in production."""
    log_format = os.getenv("LOG_FORMAT", "").strip().lower()
    env = (os.getenv("ENVIRONMENT") or os.getenv("ENV") or "development").strip().lower()
    if log_format not in ("json", "text"):
        log_format = "json" if env in ("staging", "production") else "text"

    root = logging.getLogger("meshlink")
    if log_format == "json":
        formatter: logging.Formatter = JsonLogFormatter()
        for handler in logging.getLogger().handlers + root.handlers:
            if type(handler) is logging.StreamHandler:
                handler.setFormatter(formatter)


def _format_le(bound: float) -> str:
    return "+Inf" if bound == float("inf") else f"{bound:g}"


class _HistogramAccumulator:
    """Thread-safe Prometheus cumulative histogram helper."""

    def __init__(self, buckets: Tuple[float, ...]) -> None:
        self.buckets = buckets
        self.counts = [0 for _ in buckets]
        self.total_sum = 0.0
        self.total_count = 0

    def observe(self, value: float) -> None:
        v = max(0.0, float(value))
        self.total_sum += v
        self.total_count += 1
        for idx, bound in enumerate(self.buckets):
            if v <= bound:
                self.counts[idx] += 1


class MetricsRegistry:
    """Thread-safe in-process HTTP and domain SLO telemetry exported as Prometheus text."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._req_counts: Dict[Tuple[str, str, int], int] = {}
        self._http_histograms: Dict[Tuple[str, str], _HistogramAccumulator] = {}

        self._sos_hist = _HistogramAccumulator(_SLO_LATENCY_BUCKETS)
        self._sos_ingest_total: Dict[str, int] = {"success": 0, "error": 0}
        self._sos_packets_total: Dict[str, int] = {"accepted": 0, "rejected": 0}

        self._ws_hist = _HistogramAccumulator(_SLO_LATENCY_BUCKETS)
        self._ws_deliveries_total: Dict[str, int] = {"delivered": 0, "failed": 0}

    def record_request(self, method: str, path: str, status_code: int, duration_seconds: float) -> None:
        norm_path = normalize_metrics_path(path)
        m = method.upper()
        with self._lock:
            key = (m, norm_path, int(status_code))
            self._req_counts[key] = self._req_counts.get(key, 0) + 1
            dkey = (m, norm_path)
            hist = self._http_histograms.get(dkey)
            if hist is None:
                hist = _HistogramAccumulator(_HTTP_LATENCY_BUCKETS)
                self._http_histograms[dkey] = hist
            hist.observe(duration_seconds)

    def record_sos_ingest(
        self,
        duration_seconds: float,
        outcome: str = "success",
        *,
        accepted: int = 0,
        rejected: int = 0,
    ) -> None:
        clean_outcome = "success" if outcome == "success" else "error"
        with self._lock:
            self._sos_hist.observe(duration_seconds)
            self._sos_ingest_total[clean_outcome] = self._sos_ingest_total.get(clean_outcome, 0) + 1
            if accepted > 0:
                self._sos_packets_total["accepted"] += int(accepted)
            if rejected > 0:
                self._sos_packets_total["rejected"] += int(rejected)

    def record_ws_delivery(self, duration_seconds: float, outcome: str = "delivered") -> None:
        clean_outcome = "delivered" if outcome == "delivered" else "failed"
        with self._lock:
            self._ws_hist.observe(duration_seconds)
            self._ws_deliveries_total[clean_outcome] = self._ws_deliveries_total.get(clean_outcome, 0) + 1

    @staticmethod
    def _last_backup_timestamp() -> float:
        raw = os.getenv("MESHLINK_LAST_BACKUP_TIMESTAMP", "").strip()
        if raw:
            try:
                return max(0.0, float(raw))
            except ValueError:
                return 0.0
        return 0.0

    def render_prometheus(
        self,
        *,
        db_up: bool,
        redis_up: bool,
        ws_connections: int,
        dlq_pending: int,
        outbox_unpublished: int,
        map_counts: Dict[str, int],
    ) -> str:
        lines = [
            "# HELP meshlink_http_requests_total Total HTTP requests handled by backend.",
            "# TYPE meshlink_http_requests_total counter",
        ]
        with self._lock:
            for (method, path, code), count in sorted(self._req_counts.items()):
                lines.append(f'meshlink_http_requests_total{{method="{method}",path="{path}",status="{code}"}} {count}')

            lines.extend([
                "# HELP meshlink_http_request_duration_seconds HTTP request duration histogram in seconds.",
                "# TYPE meshlink_http_request_duration_seconds histogram",
            ])
            for (method, path), hist in sorted(self._http_histograms.items()):
                for bound, count in zip(hist.buckets, hist.counts):
                    lines.append(
                        f'meshlink_http_request_duration_seconds_bucket{{method="{method}",path="{path}",le="{_format_le(bound)}"}} {count}'
                    )
                lines.append(f'meshlink_http_request_duration_seconds_sum{{method="{method}",path="{path}"}} {hist.total_sum:.6f}')
                lines.append(f'meshlink_http_request_duration_seconds_count{{method="{method}",path="{path}"}} {hist.total_count}')

            lines.extend([
                "# HELP meshlink_sos_ingest_duration_seconds SOS ingestion handler duration histogram in seconds.",
                "# TYPE meshlink_sos_ingest_duration_seconds histogram",
            ])
            for bound, count in zip(self._sos_hist.buckets, self._sos_hist.counts):
                lines.append(f'meshlink_sos_ingest_duration_seconds_bucket{{le="{_format_le(bound)}"}} {count}')
            lines.append(f"meshlink_sos_ingest_duration_seconds_sum {self._sos_hist.total_sum:.6f}")
            lines.append(f"meshlink_sos_ingest_duration_seconds_count {self._sos_hist.total_count}")

            lines.extend([
                "# HELP meshlink_sos_ingest_total Total SOS ingest batch requests by outcome.",
                "# TYPE meshlink_sos_ingest_total counter",
            ])
            for outcome, count in sorted(self._sos_ingest_total.items()):
                lines.append(f'meshlink_sos_ingest_total{{outcome="{outcome}"}} {count}')

            lines.extend([
                "# HELP meshlink_sos_packets_ingested_total Total SOS packets processed by validation outcome.",
                "# TYPE meshlink_sos_packets_ingested_total counter",
            ])
            for outcome, count in sorted(self._sos_packets_total.items()):
                lines.append(f'meshlink_sos_packets_ingested_total{{outcome="{outcome}"}} {count}')

            lines.extend([
                "# HELP meshlink_ws_delivery_duration_seconds WebSocket alert fan-out delivery latency in seconds.",
                "# TYPE meshlink_ws_delivery_duration_seconds histogram",
            ])
            for bound, count in zip(self._ws_hist.buckets, self._ws_hist.counts):
                lines.append(f'meshlink_ws_delivery_duration_seconds_bucket{{le="{_format_le(bound)}"}} {count}')
            lines.append(f"meshlink_ws_delivery_duration_seconds_sum {self._ws_hist.total_sum:.6f}")
            lines.append(f"meshlink_ws_delivery_duration_seconds_count {self._ws_hist.total_count}")

            lines.extend([
                "# HELP meshlink_ws_deliveries_total Total WebSocket alert deliveries by outcome.",
                "# TYPE meshlink_ws_deliveries_total counter",
            ])
            for outcome, count in sorted(self._ws_deliveries_total.items()):
                lines.append(f'meshlink_ws_deliveries_total{{outcome="{outcome}"}} {count}')

        lines.extend([
            "# HELP meshlink_dependency_up Dependency readiness gauge (1=up, 0=down).",
            "# TYPE meshlink_dependency_up gauge",
            f'meshlink_dependency_up{{component="postgres"}} {1 if db_up else 0}',
            f'meshlink_dependency_up{{component="redis"}} {1 if redis_up else 0}',
            "# HELP meshlink_ws_active_connections Active WebSocket connections on this worker.",
            "# TYPE meshlink_ws_active_connections gauge",
            f"meshlink_ws_active_connections {int(ws_connections)}",
            "# HELP meshlink_push_dlq_pending Unreplayed entries in push dead-letter queue.",
            "# TYPE meshlink_push_dlq_pending gauge",
            f"meshlink_push_dlq_pending {int(dlq_pending)}",
            "# HELP meshlink_outbox_unpublished Unpublished domain outbox events.",
            "# TYPE meshlink_outbox_unpublished gauge",
            f"meshlink_outbox_unpublished {int(outbox_unpublished)}",
            "# HELP meshlink_backup_last_success_timestamp_seconds Unix timestamp of last verified PostgreSQL backup.",
            "# TYPE meshlink_backup_last_success_timestamp_seconds gauge",
            f"meshlink_backup_last_success_timestamp_seconds {self._last_backup_timestamp():.0f}",
            "# HELP meshlink_map_regions Offline map region count grouped by status.",
            "# TYPE meshlink_map_regions gauge",
        ])
        for st, val in sorted(map_counts.items()):
            lines.append(f'meshlink_map_regions{{status="{st}"}} {int(val)}')
        return "\n".join(lines) + "\n"


metrics_registry = MetricsRegistry()
