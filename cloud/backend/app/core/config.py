"""Unified Runtime Configuration for Nexus Support Gateway Backend (Single Source of Truth)."""

import os
import sys
from typing import List, Optional, Set
from urllib.parse import urlparse

ALLOWED_ENVIRONMENTS = frozenset({"development", "test", "staging", "production"})
DEV_TEST_ENVIRONMENTS = frozenset({"development", "test"})
STRICT_ENVIRONMENTS = frozenset({"staging", "production"})


def _resolve_environment(raw: Optional[str] = None) -> str:
    env = (
        raw
        if raw is not None
        else (os.getenv("ENVIRONMENT") or os.getenv("ENV") or "development")
    ).strip().lower()
    if env not in ALLOWED_ENVIRONMENTS:
        raise RuntimeError(
            f"Invalid ENVIRONMENT '{env}'. Allowed values: {', '.join(sorted(ALLOWED_ENVIRONMENTS))}."
        )
    return env


ENVIRONMENT = _resolve_environment()
_INITIAL_ENVIRONMENT = ENVIRONMENT
IS_DEV = ENVIRONMENT == "development"
IS_DEV_OR_TEST = ENVIRONMENT in DEV_TEST_ENVIRONMENTS
IS_STRICT = ENVIRONMENT in STRICT_ENVIRONMENTS


def effective_environment() -> str:
    main_mod = sys.modules.get("main")
    env_cfg = (ENVIRONMENT or "").strip().lower()
    env_main = (getattr(main_mod, "ENVIRONMENT", "") or "").strip().lower() if main_mod is not None else ""
    env_os = (os.getenv("ENVIRONMENT") or os.getenv("ENV") or "").strip().lower()
    if env_cfg and env_cfg != _INITIAL_ENVIRONMENT:
        raw = env_cfg
    elif env_main and env_main != _INITIAL_ENVIRONMENT:
        raw = env_main
    else:
        raw = env_os or env_cfg or "development"
    return _resolve_environment(raw)


def is_strict_environment(environment: Optional[str] = None) -> bool:
    if environment is None:
        return effective_environment() in STRICT_ENVIRONMENTS
    return _resolve_environment(environment) in STRICT_ENVIRONMENTS


DATABASE_PATH = os.getenv("DATABASE_PATH", "meshlink_sync.db")


def _resolve_database_url() -> str:
    raw_url = os.getenv("DATABASE_URL", "").strip()
    if ENVIRONMENT in STRICT_ENVIRONMENTS:
        if not raw_url or raw_url.startswith("sqlite") or ":memory:" in raw_url:
            raise RuntimeError(
                f"CRITICAL SAFETY INVARIANT 9 VIOLATION: {ENVIRONMENT} environment must never run on SQLite. "
                "A valid PostgreSQL connection URL is mandatory."
            )
        if not (
            raw_url.startswith("postgresql://")
            or raw_url.startswith("postgresql+psycopg2://")
            or raw_url.startswith("postgresql+asyncpg://")
        ):
            raise RuntimeError(
                f"CRITICAL SAFETY INVARIANT 9 VIOLATION: Invalid PostgreSQL database URL scheme for {ENVIRONMENT}: '{raw_url}'"
            )
        if raw_url.startswith("postgresql://"):
            return "postgresql+psycopg2://" + raw_url[len("postgresql://"):]
        return raw_url
    if raw_url.startswith("postgresql://"):
        return "postgresql+psycopg2://" + raw_url[len("postgresql://"):]
    db_path = os.getenv("DATABASE_PATH", "meshlink_sync.db")
    return raw_url or f"sqlite:///{db_path}"


DATABASE_URL = _resolve_database_url()

_raw_origins = os.getenv(
    "CORS_ORIGINS",
    "http://localhost:5173,http://localhost:3000,http://127.0.0.1:5173" if IS_DEV_OR_TEST else "",
)
CORS_ORIGINS: List[str] = [orig.strip() for orig in _raw_origins.split(",") if orig.strip()]

_DEV_DEFAULT_GW_KEY = "meshlink_gw_dev_secret"
_DEV_DEFAULT_OP_TOKEN = "meshlink_op_dev_secret"
_DEV_DEFAULT_JWT_SECRET = "meshlink_jwt_dev_secret_do_not_use_in_prod"

PROD_INSECURE_VALUES = {
    "",
    _DEV_DEFAULT_GW_KEY,
    "meshlink_gateway_dev_secret",
    _DEV_DEFAULT_OP_TOKEN,
    _DEV_DEFAULT_JWT_SECRET,
    "*",
}

_raw_gw_keys = os.getenv("GATEWAY_API_KEYS", _DEV_DEFAULT_GW_KEY if IS_DEV else "")
GATEWAY_API_KEYS: Set[str] = {k.strip() for k in _raw_gw_keys.split(",") if k.strip()}
if IS_DEV:
    GATEWAY_API_KEYS.add(_DEV_DEFAULT_GW_KEY)

_raw_op_tokens = os.getenv("OPERATOR_TOKENS", f"{_DEV_DEFAULT_OP_TOKEN},op_token_valid_1,demo" if IS_DEV else "")
OPERATOR_TOKENS: Set[str] = {k.strip() for k in _raw_op_tokens.split(",") if k.strip()}
if IS_DEV:
    OPERATOR_TOKENS.add(_DEV_DEFAULT_OP_TOKEN)
    OPERATOR_TOKENS.add("op_token_valid_1")
OPERATOR_TOKEN_ORG = os.getenv("OPERATOR_TOKEN_ORG", "org-default").strip() or "org-default"

_raw_revoked = os.getenv("REVOKED_CREDENTIALS", "")
REVOKED_CREDENTIALS: Set[str] = {k.strip() for k in _raw_revoked.split(",") if k.strip()}

JWT_SECRET = os.getenv("JWT_SECRET", _DEV_DEFAULT_JWT_SECRET if IS_DEV_OR_TEST else "").strip()
JWT_SECRET_PREVIOUS = os.getenv("JWT_SECRET_PREVIOUS", "").strip()
REDIS_URL = os.getenv("REDIS_URL", "redis://localhost:6379/0" if IS_DEV else "").strip()

AUTH_LOCKOUT_THRESHOLD = int(os.getenv("AUTH_LOCKOUT_THRESHOLD", "5"))
AUTH_LOCKOUT_WINDOW_SEC = int(os.getenv("AUTH_LOCKOUT_WINDOW_SEC", "60"))
AUTH_LOCKOUT_MAX_SEC = int(os.getenv("AUTH_LOCKOUT_MAX_SEC", "900"))

RATE_LIMIT_REQUESTS = int(os.getenv("RATE_LIMIT_REQUESTS", "10000" if ENVIRONMENT not in STRICT_ENVIRONMENTS else "120"))
RATE_LIMIT_WINDOW_SEC = int(os.getenv("RATE_LIMIT_WINDOW_SEC", "60"))
_raw_trusted_proxies = os.getenv("TRUSTED_PROXY_IPS", "")
TRUSTED_PROXY_IPS: Set[str] = {p.strip() for p in _raw_trusted_proxies.split(",") if p.strip()}
METRICS_BEARER_TOKEN = os.getenv("METRICS_BEARER_TOKEN", "").strip()


def build_csp_policy(is_dev: bool = False) -> str:
    """Single source of truth for Content-Security-Policy aligned with Nginx and Caddy."""
    connect_src = (
        "'self' https: wss: http://localhost:8000 ws://localhost:8000 http://127.0.0.1:8000 ws://127.0.0.1:8000"
        if is_dev
        else "'self' https: wss:"
    )
    return (
        "default-src 'self'; "
        "script-src 'self'; "
        "style-src 'self' 'unsafe-inline'; "
        "img-src 'self' data: blob: https://*.tile.openstreetmap.org https://*.tile.opentopomap.org https://server.arcgisonline.com; "
        f"connect-src {connect_src}; "
        "font-src 'self' data:; "
        "object-src 'none'; "
        "base-uri 'self'; "
        "frame-ancestors 'none'"
    )

# ── Offline Map Extract & Per-Cell Generator Configuration ────────────────────
MAPS_DATA_DIR = os.getenv("MAPS_DATA_DIR", "/app/maps_data")
MAPS_CACHE_DIR = os.getenv("MAPS_CACHE_DIR", os.path.join(MAPS_DATA_DIR, "cache"))
MAPS_EXTRACT_DIR = os.getenv("MAPS_EXTRACT_DIR", os.path.join(MAPS_DATA_DIR, "extracts"))
MAPS_COUNTRY = os.getenv("MAPS_COUNTRY", "india").strip().lower()
MAPS_PBF_SOURCE_URL = os.getenv(
    "MAPS_PBF_SOURCE_URL",
    "https://download.geofabrik.de/asia/india-latest.osm.pbf",
).strip()
MAPS_CACHE_MAX_BYTES = int(os.getenv("MAPS_CACHE_MAX_BYTES", str(5 * 1024 * 1024 * 1024)))
MAPS_DEVICE_DAILY_QUOTA = int(os.getenv("MAPS_DEVICE_DAILY_QUOTA", "20"))
MAPS_GENERATOR_URL = os.getenv("MAPS_GENERATOR_URL", "").strip()
MAPS_BUILD_TIMEOUT_SEC = int(os.getenv("MAPS_BUILD_TIMEOUT_SEC", "600"))
MAPS_TTL_SEC = int(os.getenv("MAPS_TTL_SEC", str(30 * 24 * 3600)))

# ── Push Delivery Configuration (FCM HTTP v1 & WebPush VAPID) ───────────────
PUSH_DELIVERY_ENABLED = os.getenv("PUSH_DELIVERY_ENABLED", "false").strip().lower() in ("1", "true", "yes")
FCM_PROJECT_ID = os.getenv("FCM_PROJECT_ID", "").strip()
FCM_SERVICE_ACCOUNT_JSON = os.getenv("FCM_SERVICE_ACCOUNT_JSON", "").strip()
FCM_SERVICE_ACCOUNT_FILE = os.getenv("FCM_SERVICE_ACCOUNT_FILE", "").strip()
FCM_ENDPOINT_URL = os.getenv("FCM_ENDPOINT_URL", "").strip()
FCM_TOKEN_URI = os.getenv("FCM_TOKEN_URI", "").strip()
WEBPUSH_VAPID_PUBLIC_KEY = os.getenv("WEBPUSH_VAPID_PUBLIC_KEY", "").strip()
WEBPUSH_VAPID_PRIVATE_KEY = os.getenv("WEBPUSH_VAPID_PRIVATE_KEY", "").strip()
WEBPUSH_VAPID_SUBJECT = os.getenv("WEBPUSH_VAPID_SUBJECT", "").strip()


def validate_production_configuration(
    environment: str,
    gateway_keys: Set[str],
    operator_tokens: Set[str],
    allowed_origins: List[str],
    database_url: Optional[str] = None,
    jwt_secret: Optional[str] = None,
    redis_url: Optional[str] = None,
) -> None:
    """Fail closed when staging/production would start with invalid env, dev credentials, insecure origins, SQLite, or missing Redis."""
    env_norm = _resolve_environment(environment)
    if env_norm not in STRICT_ENVIRONMENTS:
        return

    insecure_creds = {_DEV_DEFAULT_GW_KEY, "meshlink_gateway_dev_secret", _DEV_DEFAULT_OP_TOKEN, "op_token_valid_1", "demo", "*"}
    if (
        not gateway_keys
        or not operator_tokens
        or set(gateway_keys).intersection(insecure_creds)
        or set(operator_tokens).intersection(insecure_creds)
    ):
        raise RuntimeError(
            f"Unsafe {env_norm} configuration: set explicit non-development gateway and operator credentials."
        )

    if jwt_secret is not None:
        if not jwt_secret.strip() or jwt_secret.strip() in PROD_INSECURE_VALUES or len(jwt_secret.strip()) < 32:
            raise RuntimeError(
                f"Unsafe {env_norm} configuration: set a strong JWT_SECRET (>= 32 chars, non-default) in {env_norm}."
            )

    normalized_origins = {origin.strip().rstrip("/") for origin in allowed_origins if origin.strip()}
    unsafe_origin = any(
        urlparse(origin).scheme != "https"
        or urlparse(origin).hostname in {"localhost", "127.0.0.1", "::1"}
        for origin in normalized_origins
    )
    if not normalized_origins or "*" in normalized_origins or unsafe_origin:
        raise RuntimeError(
            f"Unsafe {env_norm} configuration: set an explicit HTTPS CORS origin allow-list without localhost or wildcard origins."
        )

    if database_url is not None:
        db_target = database_url.strip().lower()
        if not db_target or db_target.startswith("sqlite") or ":memory:" in db_target:
            raise RuntimeError(
                f"CRITICAL SAFETY INVARIANT 9 VIOLATION: {env_norm} environment must never run on SQLite. "
                "A valid PostgreSQL connection URL is mandatory."
            )
        if not (
            db_target.startswith("postgresql://")
            or db_target.startswith("postgresql+psycopg2://")
            or db_target.startswith("postgresql+asyncpg://")
        ):
            raise RuntimeError(
                f"CRITICAL SAFETY INVARIANT 9 VIOLATION: Invalid PostgreSQL database URL scheme for {env_norm}: {db_target}"
            )

    if redis_url is not None:
        r_target = redis_url.strip().lower()
        if not r_target or not (r_target.startswith("redis://") or r_target.startswith("rediss://")):
            raise RuntimeError(
                f"Unsafe {env_norm} configuration: valid REDIS_URL (redis:// or rediss://) is mandatory in {env_norm}, got '{redis_url}'."
            )


def load_fcm_service_account() -> Optional[dict]:
    """Load and parse FCM service account JSON from env string or file path."""
    import json

    raw_json = (os.getenv("FCM_SERVICE_ACCOUNT_JSON") or FCM_SERVICE_ACCOUNT_JSON).strip()
    raw_file = (os.getenv("FCM_SERVICE_ACCOUNT_FILE") or FCM_SERVICE_ACCOUNT_FILE).strip()
    if raw_json:
        return json.loads(raw_json)
    if raw_file:
        with open(raw_file, "r", encoding="utf-8") as fh:
            return json.load(fh)
    return None


def validate_push_configuration() -> None:
    """Fail closed when PUSH_DELIVERY_ENABLED=true without valid FCM or WebPush credentials."""
    enabled = os.getenv("PUSH_DELIVERY_ENABLED", str(PUSH_DELIVERY_ENABLED)).strip().lower() in ("1", "true", "yes")
    if not enabled:
        return

    fcm_project = (os.getenv("FCM_PROJECT_ID") or FCM_PROJECT_ID).strip()
    sa = None
    sa_error = None
    if (os.getenv("FCM_SERVICE_ACCOUNT_JSON") or FCM_SERVICE_ACCOUNT_JSON or os.getenv("FCM_SERVICE_ACCOUNT_FILE") or FCM_SERVICE_ACCOUNT_FILE):
        try:
            sa = load_fcm_service_account()
        except Exception as exc:
            sa_error = str(exc)

    fcm_ok = bool(
        fcm_project
        and isinstance(sa, dict)
        and sa.get("client_email")
        and sa.get("private_key")
    )
    vapid_pub = (os.getenv("WEBPUSH_VAPID_PUBLIC_KEY") or WEBPUSH_VAPID_PUBLIC_KEY).strip()
    vapid_priv = (os.getenv("WEBPUSH_VAPID_PRIVATE_KEY") or WEBPUSH_VAPID_PRIVATE_KEY).strip()
    vapid_sub = (os.getenv("WEBPUSH_VAPID_SUBJECT") or WEBPUSH_VAPID_SUBJECT).strip()
    webpush_ok = bool(vapid_pub and vapid_priv and vapid_sub)

    if not fcm_ok and not webpush_ok:
        detail = f" (service account parse error: {sa_error})" if sa_error else ""
        raise RuntimeError(
            "PUSH_DELIVERY_ENABLED=true requires valid FCM credentials "
            "(FCM_PROJECT_ID + FCM_SERVICE_ACCOUNT_JSON/FILE) or WebPush VAPID credentials "
            "(WEBPUSH_VAPID_PUBLIC_KEY + WEBPUSH_VAPID_PRIVATE_KEY + WEBPUSH_VAPID_SUBJECT)" + detail
        )


validate_production_configuration(
    ENVIRONMENT,
    GATEWAY_API_KEYS,
    OPERATOR_TOKENS,
    CORS_ORIGINS,
    DATABASE_URL,
    JWT_SECRET,
    REDIS_URL,
)
