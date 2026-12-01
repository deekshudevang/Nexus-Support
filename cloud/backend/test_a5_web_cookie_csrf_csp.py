"""Tests for A5: HttpOnly + Secure + SameSite=Strict cookies, CSRF protection, and CSP/security headers."""

from fastapi.testclient import TestClient
from main import app


def test_login_sets_httponly_secure_samesite_strict_cookies_and_security_headers():
    with TestClient(app, base_url="https://testserver") as client:
        resp = client.post(
            "/api/v1/auth/login",
            json={"username": "operator", "password": "op_token_valid_1"},
        )
        assert resp.status_code == 200
        body = resp.json()
        assert body.get("csrf_token")

        set_cookies = resp.headers.get_list("set-cookie")
        session_headers = [c for c in set_cookies if c.startswith("meshlink_session=")]
        csrf_headers = [c for c in set_cookies if c.startswith("meshlink_csrf=")]
        assert len(session_headers) == 1
        assert len(csrf_headers) == 1

        session_cookie = session_headers[0].lower()
        assert "httponly" in session_cookie
        assert "secure" in session_cookie
        assert "samesite=strict" in session_cookie

        csrf_cookie = csrf_headers[0].lower()
        assert "httponly" not in csrf_cookie
        assert "secure" in csrf_cookie
        assert "samesite=strict" in csrf_cookie

        # Verify CSP & hardening headers
        assert "default-src 'self'" in resp.headers.get("content-security-policy", "")
        assert "frame-ancestors 'none'" in resp.headers.get("content-security-policy", "")
        assert resp.headers.get("x-content-type-options") == "nosniff"
        assert resp.headers.get("x-frame-options") == "DENY"
        assert resp.headers.get("referrer-policy") == "strict-origin-when-cross-origin"
        assert resp.headers.get("cross-origin-opener-policy") == "same-origin"
        assert "max-age=31536000" in resp.headers.get("strict-transport-security", "")


def test_cookie_session_requires_csrf_for_mutations_and_clears_on_logout():
    with TestClient(app, base_url="https://testserver") as client:
        login_resp = client.post(
            "/api/auth/token",
            json={"username": "operator", "password": "op_token_valid_1"},
        )
        assert login_resp.status_code == 200
        csrf_token = login_resp.json()["csrf_token"]

        # GET with HttpOnly cookie works without Authorization header
        me_resp = client.get("/api/v1/auth/me")
        assert me_resp.status_code == 200
        assert me_resp.json()["username"] == "operator"

        sos_resp = client.get("/api/sos")
        assert sos_resp.status_code == 200

        # State-changing POST with cookie but missing CSRF header is rejected (403)
        no_csrf_ticket = client.post("/api/v1/auth/ws-ticket")
        assert no_csrf_ticket.status_code == 403
        assert "csrf" in no_csrf_ticket.json()["detail"].lower()

        # Wrong CSRF header is rejected (403)
        bad_csrf_ticket = client.post(
            "/api/v1/auth/ws-ticket",
            headers={"X-CSRF-Token": "wrong-csrf-value"},
        )
        assert bad_csrf_ticket.status_code == 403

        # Matching CSRF header succeeds (200)
        ok_ticket = client.post(
            "/api/v1/auth/ws-ticket",
            headers={"X-CSRF-Token": csrf_token},
        )
        assert ok_ticket.status_code == 200
        assert ok_ticket.json().get("ticket")

        # Legacy ws-ticket also works with cookie + CSRF
        legacy_ticket = client.post(
            "/api/auth/ws-ticket",
            headers={"X-CSRF-Token": csrf_token},
        )
        assert legacy_ticket.status_code == 200

        # Logout with CSRF succeeds and invalidates cookie session
        logout_resp = client.post(
            "/api/v1/auth/logout",
            headers={"X-CSRF-Token": csrf_token},
        )
        assert logout_resp.status_code == 200

        after_logout = client.get("/api/v1/auth/me")
        assert after_logout.status_code == 401
