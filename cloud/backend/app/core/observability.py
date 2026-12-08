"""Structured JSON logging with request-ID correlation and bounded-cardinality Prometheus metrics."""

from contextvars import ContextVar
import json
import logging
import os
import re
import threading
import time
from typing import Dict, Tuple

request_id_var: ContextVar[str] = ContextVar("request_id", default="-")
actor_id_var: ContextVar[str] = ContextVar("actor_id", default="-")
organization_id_var: ContextVar[str] = ContextVar("organization_id", default="-")

_DYNAMIC_SEGMENT_RE = re.compile(
    r"^(cell_-?\d+_-?\d+_r\d+|[0-9a-fA-F]{8}-[0-9a-fA-F-]{27}|[0-9]+|[A-Za-z0-9_-]{20,})$"
)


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
    """Emits single-line JSON log records including correlation request_id without leaking secrets."""

    def format(self, record: logging.LogRecord) -> str:
        payload = {
            "ts": self.formatTime(record, "%Y-%m-%dT%H:%M:%S") + f".{int(record.msecs):03d}Z",
            "level": record.levelname,
            "logger": record.name,
            "request_id": getattr(record, "request_id", None) or request_id_var.get("-"),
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


class MetricsRegistry:
    """Thread-safe in-process HTTP and domain telemetry exported as Prometheus text."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._req_counts: Dict[Tuple[str, str, int], int] = {}
        self._req_duration_sum: Dict[Tuple[str, str], float] = {}
        self._req_duration_count: Dict[Tuple[str, str], int] = {}

    def record_request(self, method: str, path: str, status_code: int, duration_seconds: float) -> None:
        norm_path = normalize_metrics_path(path)
        m = method.upper()
        with self._lock:
            key = (m, norm_path, int(status_code))
            self._req_counts[key] = self._req_counts.get(key, 0) + 1
            dkey = (m, norm_path)
            self._req_duration_sum[dkey] = self._req_duration_sum.get(dkey, 0.0) + max(0.0, float(duration_seconds))
            self._req_duration_count[dkey] = self._req_duration_count.get(dkey, 0) + 1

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
                "# HELP meshlink_http_request_duration_seconds_sum Cumulative HTTP request duration in seconds.",
                "# TYPE meshlink_http_request_duration_seconds_sum counter",
            ])
            for (method, path), total_sec in sorted(self._req_duration_sum.items()):
                lines.append(f'meshlink_http_request_duration_seconds_sum{{method="{method}",path="{path}"}} {total_sec:.6f}')
            lines.extend([
                "# HELP meshlink_http_request_duration_seconds_count Count of observed HTTP requests.",
                "# TYPE meshlink_http_request_duration_seconds_count counter",
            ])
            for (method, path), count in sorted(self._req_duration_count.items()):
                lines.append(f'meshlink_http_request_duration_seconds_count{{method="{method}",path="{path}"}} {count}')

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
            "# HELP meshlink_map_regions Offline map region count grouped by status.",
            "# TYPE meshlink_map_regions gauge",
        ])
        for st, val in sorted(map_counts.items()):
            lines.append(f'meshlink_map_regions{{status="{st}"}} {int(val)}')
        return "\n".join(lines) + "\n"


metrics_registry = MetricsRegistry()
