"""Android client version metadata endpoint for in-app update checks."""

import os
from typing import Optional

from fastapi import APIRouter
from pydantic import BaseModel

DEFAULT_VERSION_CODE = 2
DEFAULT_VERSION_NAME = "1.0.1"
DEFAULT_UPDATE_URL = "https://play.google.com/store/apps/details?id=com.nexussupport.app"

router = APIRouter(prefix="/app", tags=["App Version"])


class AppVersionResponse(BaseModel):
    """Non-sensitive Android release version metadata."""

    latest_version_code: int
    latest_version_name: str
    min_supported_version_code: int
    update_url: Optional[str] = None
    release_notes: str = ""


def _parse_positive_int(env_name: str, default: int) -> int:
    raw = os.getenv(env_name, "").strip()
    if not raw:
        return default
    try:
        parsed = int(raw)
        return parsed if parsed >= 1 else default
    except ValueError:
        return default


def _sanitize_update_url(raw: str) -> Optional[str]:
    clean = raw.strip()
    if not clean:
        return None
    if clean.startswith("https://"):
        return clean
    return None


@router.get("/version", response_model=AppVersionResponse)
def get_android_app_version() -> AppVersionResponse:
    """Return latest and minimum supported Android version codes configured via env."""
    latest_code = _parse_positive_int("ANDROID_LATEST_VERSION_CODE", DEFAULT_VERSION_CODE)
    min_code = _parse_positive_int("ANDROID_MIN_SUPPORTED_VERSION_CODE", DEFAULT_VERSION_CODE)
    if min_code > latest_code:
        min_code = latest_code

    latest_name = os.getenv("ANDROID_LATEST_VERSION_NAME", "").strip() or DEFAULT_VERSION_NAME
    update_url = _sanitize_update_url(
        os.getenv("ANDROID_UPDATE_URL", DEFAULT_UPDATE_URL)
    )
    release_notes = os.getenv("ANDROID_RELEASE_NOTES", "").strip()

    return AppVersionResponse(
        latest_version_code=latest_code,
        latest_version_name=latest_name,
        min_supported_version_code=min_code,
        update_url=update_url,
        release_notes=release_notes,
    )
