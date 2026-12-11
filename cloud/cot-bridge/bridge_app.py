"""Isolated Cursor-on-Target (CoT) bridge service (disabled by default via COT_BRIDGE_ENABLED)."""

from __future__ import annotations

from contextlib import asynccontextmanager
import os
import secrets
from typing import Any, Dict, Optional

from fastapi import FastAPI, HTTPException, Request, Response

from cot_codec import incident_to_cot_xml, parse_and_validate_cot_xml


def _is_enabled() -> bool:
    return os.getenv("COT_BRIDGE_ENABLED", "false").strip().lower() in {"1", "true", "yes"}


def _get_environment() -> str:
    return os.getenv("ENVIRONMENT", "development").strip().lower()


def _get_secret() -> str:
    return os.getenv("COT_BRIDGE_SECRET", "").strip()


def _verify_secret_if_configured(request: Request) -> None:
    expected = _get_secret()
    if not expected:
        if _get_environment() in {"staging", "production"}:
            raise HTTPException(status_code=503, detail="COT_BRIDGE_SECRET is not configured")
        return
    provided = (request.headers.get("X-Bridge-Secret") or "").strip()
    if not provided or not secrets.compare_digest(provided, expected):
        raise HTTPException(status_code=401, detail="Invalid bridge secret")


@asynccontextmanager
async def lifespan(_app: FastAPI):
    if _get_environment() in {"staging", "production"} and _is_enabled() and not _get_secret():
        raise RuntimeError("COT_BRIDGE_SECRET must be set when COT_BRIDGE_ENABLED=true in staging/production")
    yield


app = FastAPI(title="Nexus Support CoT Bridge", version="1.0.0", lifespan=lifespan)


@app.get("/healthz")
def healthz() -> Dict[str, Any]:
    return {
        "status": "ok",
        "bridge_enabled": _is_enabled(),
        "schema": "cot-2.0",
    }


@app.post("/translate/incident-to-cot")
def translate_incident_to_cot(incident: Dict[str, Any], request: Request) -> Response:
    _verify_secret_if_configured(request)
    try:
        xml_text = incident_to_cot_xml(incident)
    except (ValueError, TypeError) as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc
    return Response(content=xml_text, media_type="application/xml; charset=utf-8")


@app.post("/translate/cot-to-incident")
async def translate_cot_to_incident(request: Request) -> Dict[str, Any]:
    _verify_secret_if_configured(request)
    raw = await request.body()
    try:
        return parse_and_validate_cot_xml(raw)
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc


@app.post("/relay")
async def relay_cot_event(request: Request) -> Dict[str, Any]:
    if not _is_enabled():
        raise HTTPException(
            status_code=503,
            detail="CoT bridge is disabled by default; set COT_BRIDGE_ENABLED=true under interop profile",
        )
    _verify_secret_if_configured(request)
    content_type = (request.headers.get("content-type") or "").lower()
    raw = await request.body()
    if "xml" in content_type or raw.lstrip().startswith(b"<"):
        try:
            parsed = parse_and_validate_cot_xml(raw)
        except ValueError as exc:
            raise HTTPException(status_code=422, detail=str(exc)) from exc
        return {"status": "validated", "direction": "cot-to-incident", "incident": parsed}

    try:
        payload: Optional[Dict[str, Any]] = await request.json()
    except Exception as exc:
        raise HTTPException(status_code=400, detail="Invalid JSON or CoT XML payload") from exc
    if not isinstance(payload, dict):
        raise HTTPException(status_code=422, detail="Payload must be a JSON object")
    try:
        xml_text = incident_to_cot_xml(payload)
    except (ValueError, TypeError) as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc
    return {"status": "validated", "direction": "incident-to-cot", "cot_xml": xml_text}
