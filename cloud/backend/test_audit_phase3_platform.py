"""Phase 3 TDD tests: N7/3.6 (metrics/OpenAPI/CORS), 3.1 (trusted proxies), 3.2 (WS per-org & live revoke), 3.3-3.4 (compose), 3.7 (CSP), 3.10 (actor/org logs)."""

import io
import json
import logging
from pathlib import Path
import time
import uuid

from fastapi.testclient import TestClient
import pytest
from starlette.websockets import WebSocketDisconnect

from app.core import config as core_config
from app.core.database import Base, SessionLocal, engine
from app.core.observability import JsonLogFormatter
from app.core.rbac import create_access_token
from app.core.security import hash_password
from app.models.user import UserModel
import main


REPO_ROOT = Path(__file__).resolve().parents[2]


def _make_user(role: str, org_id: str) -> tuple[int, str, str]:
    Base.metadata.create_all(bind=engine)
    with SessionLocal() as db:
        uname = f"p3_{org_id}_{uuid.uuid4().hex[:6]}"
        u = UserModel(
            username=uname,
            password_hash=hash_password("Phase3StrongPass123!"),
            role=role,
            status="active",
            is_active=True,
            organization_id=org_id,
            token_version=1,
            created_at=int(time.time()),
        )
        db.add(u)
        db.commit()
        db.refresh(u)
        tok = create_access_token(u.id, u.username, u.role, u.token_version, org_id)
        return u.id, uname, tok


def test_n7_openapi_disabled_in_prod_cors_explicit_and_metrics_guarded(monkeypatch):
    # 1. CORS middleware must not configure wildcard allow_headers alongside allow_credentials=True
    cors_mw = next((m for m in main.app.user_middleware if "CORSMiddleware" in str(m.cls)), None)
    assert cors_mw is not None
    allow_headers = cors_mw.kwargs.get("allow_headers", [])
    assert "*" not in allow_headers, f"Wildcard CORS allow_headers must be replaced with explicit allowlist: {allow_headers}"

    # 2. create_app / main must disable openapi_url when ENVIRONMENT=production
    assert callable(getattr(main, "create_app", None)), "main.py must expose create_app(environment) for deterministic prod settings"
    prod_app = main.create_app("production")
    assert prod_app.openapi_url is None
    assert prod_app.docs_url is None

    # 3. /metrics must enforce bearer token when METRICS_BEARER_TOKEN is configured or require auth in production
    monkeypatch.setenv("METRICS_BEARER_TOKEN", "prom-scrape-secret-xyz")
    with TestClient(main.app) as client:
        unauth = client.get("/metrics")
        assert unauth.status_code in (401, 403), f"Expected /metrics unauthenticated rejection, got {unauth.status_code}"
        wrong = client.get("/metrics", headers={"Authorization": "Bearer wrong-token"})
        assert wrong.status_code in (401, 403)
        ok = client.get("/metrics", headers={"Authorization": "Bearer prom-scrape-secret-xyz"})
        assert ok.status_code == 200
        assert "meshlink_http_requests_total" in ok.text


def test_3_1_trusted_proxy_headers_prevent_xff_spoofing(monkeypatch):
    resolve_ip = getattr(main, "_resolve_client_ip", None)
    assert callable(resolve_ip), "main.py must define _resolve_client_ip(request)"

    class _Client:
        def __init__(self, host: str):
            self.host = host

    class _Req:
        def __init__(self, host: str, headers: dict[str, str]):
            self.client = _Client(host)
            self.headers = {k.lower(): v for k, v in headers.items()}

    # Untrusted peer spoofing X-Forwarded-For must be ignored
    monkeypatch.setattr(main, "TRUSTED_PROXY_IPS", {"127.0.0.1"}, raising=False)
    req_untrusted = _Req("198.51.100.77", {"X-Forwarded-For": "203.0.113.1"})
    assert resolve_ip(req_untrusted) == "198.51.100.77"

    # Trusted proxy forwarding X-Forwarded-For must resolve rightmost untrusted client IP
    req_trusted = _Req("127.0.0.1", {"X-Forwarded-For": "198.51.100.42, 127.0.0.1"})
    assert resolve_ip(req_trusted) == "198.51.100.42"


def test_3_2_ws_per_org_cap_live_revocation_and_prod_static_token_block(monkeypatch):
    from app.api import ws_stream

    uid_a, _, tok_a = _make_user("commander", f"org-ws3a-{uuid.uuid4().hex[:5]}")
    uid_b, _, tok_b = _make_user("commander", f"org-ws3b-{uuid.uuid4().hex[:5]}")

    monkeypatch.setattr(ws_stream, "MAX_WS_CONNECTIONS_PER_ORG", 1, raising=False)
    monkeypatch.setattr(ws_stream, "WS_REVOCATION_CHECK_SEC", 0.1, raising=False)

    with TestClient(main.app) as client:
        # 1. Per-org limit allows 1 connection for Org B, rejects 2nd for Org B, while still allowing Org A!
        t_b1 = client.post("/api/v1/auth/ws-ticket", headers={"Authorization": f"Bearer {tok_b}"}).json()["ticket"]
        t_b2 = client.post("/api/v1/auth/ws-ticket", headers={"Authorization": f"Bearer {tok_b}"}).json()["ticket"]
        t_a1 = client.post("/api/v1/auth/ws-ticket", headers={"Authorization": f"Bearer {tok_a}"}).json()["ticket"]

        with client.websocket_connect(f"/ws/alerts?ticket={t_b1}") as ws_b1:
            assert ws_b1.receive_json()["type"] == "authenticated"
            with pytest.raises(WebSocketDisconnect):
                with client.websocket_connect(f"/ws/alerts?ticket={t_b2}") as ws_b2:
                    ws_b2.receive_json()

            # Org A is unaffected by Org B hitting its cap
            with client.websocket_connect(f"/ws/alerts?ticket={t_a1}") as ws_a1:
                assert ws_a1.receive_json()["type"] == "authenticated"

        # 2. Live mid-session revocation: active WS connected with JWT terminates after /api/v1/auth/logout
        t_live = tok_a
        with client.websocket_connect("/ws/alerts") as ws_live:
            ws_live.send_json({"type": "auth", "token": t_live})
            assert ws_live.receive_json()["type"] == "authenticated"
            assert client.post("/api/v1/auth/logout", headers={"Authorization": f"Bearer {t_live}"}).status_code == 200
            # Next ping or frame must close / fail with revocation
            with pytest.raises((WebSocketDisconnect, Exception)):
                msg = ws_live.receive_json()
                assert msg.get("type") == "error"
                ws_live.receive_json()

        # 3. Outside IS_DEV, static OPERATOR_TOKENS over WS JSON auth must be rejected
        op_tok = next(iter(core_config.OPERATOR_TOKENS))
        monkeypatch.setattr(core_config, "IS_DEV", False)
        monkeypatch.setattr(main, "ENVIRONMENT", "production", raising=False)
        monkeypatch.setattr(core_config, "ENVIRONMENT", "production")
        with client.websocket_connect("/ws/alerts", headers={"x-forwarded-proto": "https"}) as ws_prod:
            ws_prod.send_json({"type": "auth", "token": op_tok})
            err = ws_prod.receive_json()
            assert err["type"] == "error"


def test_3_7_csp_single_source_parity_across_backend_nginx_and_caddy():
    build_csp = getattr(core_config, "build_csp_policy", None)
    assert callable(build_csp), "app.core.config must export build_csp_policy(is_dev: bool)"
    prod_csp = build_csp(is_dev=False)

    nginx_text = (REPO_ROOT / "cloud" / "frontend" / "nginx.conf").read_text(encoding="utf-8")
    caddy_text = (REPO_ROOT / "cloud" / "Caddyfile").read_text(encoding="utf-8")
    assert f'Content-Security-Policy "{prod_csp}"' in nginx_text
    assert f'Content-Security-Policy "{prod_csp}"' in caddy_text
    assert main.CSP_POLICY == build_csp(is_dev=core_config.IS_DEV)


def test_3_10_structured_json_logs_include_actor_and_org():
    org_id = f"org-log-{uuid.uuid4().hex[:5]}"
    _, uname, tok = _make_user("dispatcher", org_id)

    buf = io.StringIO()
    handler = logging.StreamHandler(buf)
    handler.setFormatter(JsonLogFormatter())
    backend_logger = logging.getLogger("meshlink.backend")
    backend_logger.addHandler(handler)
    old_level = backend_logger.level
    backend_logger.setLevel(logging.INFO)
    try:
        with TestClient(main.app) as client:
            r = client.get("/api/v1/auth/me", headers={"Authorization": f"Bearer {tok}"})
            assert r.status_code == 200
    finally:
        backend_logger.removeHandler(handler)
        backend_logger.setLevel(old_level)

    lines = [json.loads(line) for line in buf.getvalue().splitlines() if line.strip().startswith("{")]
    req_logs = [entry for entry in lines if entry.get("message") == "http_request" and entry.get("path") == "/api/v1/auth/me"]
    assert req_logs, f"No http_request JSON log found for /api/v1/auth/me in: {lines}"
    last = req_logs[-1]
    assert last.get("organization_id") == org_id
    assert last.get("actor_id") and last.get("actor_id") != "-"


def test_3_3_and_3_4_compose_hardening():
    dev_compose = (REPO_ROOT / "docker-compose.yml").read_text(encoding="utf-8")
    assert '127.0.0.1:${POSTGRES_PORT:-5432}:5432' in dev_compose
    assert '127.0.0.1:${REDIS_PORT:-6379}:6379' in dev_compose
    assert "--requirepass" in dev_compose

    prod_compose = (REPO_ROOT / "docker-compose.prod.yml").read_text(encoding="utf-8")
    assert "egress:" in prod_compose
    assert "--requirepass" in prod_compose
    # backend & map-generator need outbound egress for FCM / Geofabrik while db & redis remain internal-only
    assert "- egress" in prod_compose
    assert "  map-generator:" in prod_compose and "  frontend:" in prod_compose
