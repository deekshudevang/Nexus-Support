"""Characterization tests pinning main.py surface, route inventory, and contracts prior to modular split (B4)."""

from fastapi.testclient import TestClient
import main


def test_main_exports_and_route_inventory_preserved():
    assert hasattr(main, "app")
    assert callable(main.init_db)
    assert callable(main.get_db)
    assert callable(main.generate_ws_ticket)
    assert callable(main.validate_production_configuration)
    assert hasattr(main, "_ws_tickets")
    assert hasattr(main, "_ip_request_history")
    assert hasattr(main, "_auth_request_history")

    registered_paths = {getattr(route, "path", None) for route in main.app.routes}
    registered_paths.discard(None)
    expected_paths = {
        "/health",
        "/health/ready",
        "/api/auth/register",
        "/api/auth/token",
        "/api/auth/logout",
        "/api/auth/ws-ticket",
        "/api/sync/sos",
        "/api/v1/sync/sos",
        "/api/sync/nodes",
        "/api/sync/location",
        "/api/v1/sync/location",
        "/api/sos",
        "/api/nodes",
        "/api/v1/sos/{sos_id}/ack",
        "/api/v1/sos/{sos_id}/delivery-status",
        "/api/v1/push/subscribe",
        "/api/v1/push/web-subscribe",
        "/ws/alerts",
        "/ws/events",
    }
    missing = expected_paths - registered_paths
    assert not missing, f"Missing expected routes: {missing}"


def test_ws_ping_pong_and_health_contract():
    op_headers = {"Authorization": "Bearer op_token_valid_1"}
    with TestClient(main.app) as client:
        h = client.get("/health")
        assert h.status_code == 200
        assert h.json()["database_connected"] is True

        r = client.get("/health/ready")
        assert r.status_code == 200
        assert r.json()["status"] == "READY"

        t = client.post("/api/auth/ws-ticket", headers=op_headers).json()["ticket"]
        with client.websocket_connect(f"/ws/alerts?ticket={t}") as ws:
            welcome = ws.receive_json()
            assert welcome["type"] == "authenticated"
            ws.send_json({"type": "ping"})
            pong = ws.receive_json()
            assert pong["type"] == "pong"
