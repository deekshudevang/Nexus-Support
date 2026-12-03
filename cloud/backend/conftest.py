"""Shared pytest environment setup ensuring consistent test keys regardless of collection order."""

import os

os.environ.setdefault("ENVIRONMENT", "development")
os.environ.setdefault("CORS_ORIGINS", "http://localhost:5173,http://localhost:3000,http://127.0.0.1:5173")
os.environ.setdefault("GATEWAY_API_KEYS", "gw_key_valid_1,gw_key_valid_2,meshlink_gw_dev_secret")
os.environ.setdefault("OPERATOR_TOKENS", "op_token_valid_1,op_token_valid_2,meshlink_op_dev_secret")
os.environ.setdefault("REVOKED_CREDENTIALS", "gw_revoked_key,op_revoked_token")

import pytest


@pytest.fixture(autouse=True)
def _reset_in_process_rate_limiters():
    """Keep tests isolated from shared in-process and local Redis rate limit buckets."""
    yield
    try:
        import main
        from app.core.redis_state import clear_rate_limit_prefix
        from app.core.security import clear_login_lockouts
        main._ip_request_history.clear()
        main._auth_request_history.clear()
        clear_rate_limit_prefix()
        clear_login_lockouts()
    except Exception:
        pass
