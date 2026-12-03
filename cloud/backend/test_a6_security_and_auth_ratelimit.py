"""Tests for A6: strict auth endpoint rate limiting and credential input validation."""

from fastapi.testclient import TestClient
import main


def test_auth_login_rejects_empty_and_oversized_inputs():
    with TestClient(main.app) as client:
        r_empty = client.post("/api/v1/auth/login", json={"username": "   ", "password": "secret"})
        assert r_empty.status_code == 422

        r_over = client.post("/api/v1/auth/login", json={"username": "u" * 65, "password": "p"})
        assert r_over.status_code == 422

        r_pw_over = client.post("/api/v1/auth/login", json={"username": "admin", "password": "p" * 257})
        assert r_pw_over.status_code == 422


def test_auth_login_rate_limits_brute_force_with_429_and_retry_after():
    from app.core.redis_state import clear_rate_limit_prefix
    from app.core.security import clear_login_lockouts

    main._auth_request_history.clear()
    clear_rate_limit_prefix()
    clear_login_lockouts()
    with TestClient(main.app) as client:
        for idx in range(main.AUTH_RATE_LIMIT_REQUESTS):
            r = client.post(
                "/api/v1/auth/login",
                json={"username": f"spray-user-{idx}", "password": f"wrong-pass-{idx}"},
            )
            assert r.status_code == 401

        blocked = client.post(
            "/api/v1/auth/login",
            json={"username": "operator", "password": "op_token_valid_1"},
        )
        assert blocked.status_code == 429
        assert "retry-after" in {k.lower() for k in blocked.headers.keys()}
        assert "too many authentication attempts" in blocked.json()["detail"].lower()
