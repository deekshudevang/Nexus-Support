"""Legacy authentication endpoints and operator read verifier."""

import secrets
import time
from typing import Optional

from fastapi import APIRouter, Depends, Header, HTTPException, Request, Response, status
from pydantic import BaseModel, Field

from app.core.config import GATEWAY_API_KEYS, OPERATOR_TOKENS, REVOKED_CREDENTIALS
from app.core.legacy_db import get_db
from app.core.rbac import (
    clear_auth_cookies,
    decode_access_token,
    extract_actor_token,
    set_auth_cookies,
    validate_cookie_csrf,
)
from app.core.security import generate_ws_ticket, hash_password, verify_password
from app.models.user import UserModel

router = APIRouter(tags=["Legacy Auth"])


class UserCreateRequest(BaseModel):
    username: str = Field(..., min_length=3, max_length=64)
    password: str = Field(..., min_length=6, max_length=128)
    role: str = Field("operator", max_length=32)


class OperatorLoginRequest(BaseModel):
    username: str = Field(..., min_length=1, max_length=64)
    password: str = Field(..., min_length=1, max_length=128)


def _extract_credential(auth_header: Optional[str], custom_header: Optional[str]) -> Optional[str]:
    if custom_header:
        return custom_header.strip()
    if auth_header:
        parts = auth_header.split()
        if len(parts) == 2 and parts[0].lower() == "bearer":
            return parts[1].strip()
        return auth_header.strip()
    return None


def verify_gateway_write(
    authorization: Optional[str] = Header(None),
    x_gateway_key: Optional[str] = Header(None),
) -> str:
    cred = _extract_credential(authorization, x_gateway_key)
    if not cred:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Gateway credentials required")
    if cred in REVOKED_CREDENTIALS:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Gateway credential has been revoked")
    for valid_key in GATEWAY_API_KEYS:
        if secrets.compare_digest(cred, valid_key):
            return cred
    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid gateway credentials")


def verify_sync_write(
    authorization: Optional[str] = Header(None),
    x_gateway_key: Optional[str] = Header(None),
    x_operator_token: Optional[str] = Header(None),
) -> str:
    cred = _extract_credential(authorization, x_gateway_key or x_operator_token)
    if not cred:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Credentials required")
    if cred in REVOKED_CREDENTIALS:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Credential has been revoked")
    for valid_key in GATEWAY_API_KEYS:
        if secrets.compare_digest(cred, valid_key):
            return cred
    for valid_token in OPERATOR_TOKENS:
        if secrets.compare_digest(cred, valid_token):
            return cred
    if cred and cred.count(".") == 2:
        try:
            payload = decode_access_token(cred)
            return payload.get("username", "jwt_user")
        except Exception:
            pass
    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid credentials")


def get_operator_read_org(
    request: Request,
    authorization: Optional[str] = Header(None),
    x_operator_token: Optional[str] = Header(None),
) -> tuple[str, str]:
    cred, used_cookie = extract_actor_token(request, authorization, x_operator_token)
    if not cred:
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Operator authentication required")
    if used_cookie:
        validate_cookie_csrf(request)
    if cred in REVOKED_CREDENTIALS:
        raise HTTPException(status_code=status.HTTP_403_FORBIDDEN, detail="Operator token has been revoked")
    for valid_token in OPERATOR_TOKENS:
        if secrets.compare_digest(cred, valid_token):
            return cred, "org-default"
    if cred and cred.count(".") == 2:
        try:
            payload = decode_access_token(cred)
            org_id = (payload.get("org_id") or "org-default").strip() or "org-default"
            return payload.get("username", "jwt_operator"), org_id
        except Exception:
            pass
    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid operator token")


def verify_operator_read(
    request: Request,
    authorization: Optional[str] = Header(None),
    x_operator_token: Optional[str] = Header(None),
) -> str:
    actor_label, _ = get_operator_read_org(request, authorization, x_operator_token)
    return actor_label


@router.post("/api/auth/register")
def register_user(req: UserCreateRequest, _: str = Depends(verify_operator_read)):
    with get_db() as db:
        existing = db.query(UserModel).filter(UserModel.username == req.username).first()
        if existing:
            raise HTTPException(status_code=400, detail="Username already exists")
        hashed = hash_password(req.password)
        user = UserModel(
            username=req.username,
            password_hash=hashed,
            role=req.role,
            is_active=True,
            created_at=int(time.time()),
            organization_id="org-default",
        )
        db.add(user)
        db.commit()
    return {"status": "success", "username": req.username, "role": req.role}


@router.post("/api/auth/token")
def operator_token_login(req: OperatorLoginRequest, request: Request, response: Response):
    with get_db() as db:
        user = db.query(UserModel).filter(UserModel.username == req.username, UserModel.is_active == True).first()
        if user and verify_password(req.password, user.password_hash):
            token = next(iter(OPERATOR_TOKENS))
            csrf_token = set_auth_cookies(response, request, token, max_age=86400)
            return {
                "access_token": token,
                "token_type": "bearer",
                "role": user.role,
                "username": user.username,
                "csrf_token": csrf_token,
            }
    if any(secrets.compare_digest(req.password, op_token) for op_token in OPERATOR_TOKENS):
        token = next(iter(OPERATOR_TOKENS))
        csrf_token = set_auth_cookies(response, request, token, max_age=86400)
        return {
            "access_token": token,
            "token_type": "bearer",
            "role": "operator",
            "username": req.username or "operator",
            "csrf_token": csrf_token,
        }
    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid username or password")


@router.post("/api/auth/logout")
def operator_logout(request: Request, response: Response):
    clear_auth_cookies(response, request)
    return {"status": "SUCCESS", "message": "Session cookies cleared"}


@router.post("/api/auth/ws-ticket")
def issue_ws_ticket(op_info: tuple[str, str] = Depends(get_operator_read_org)):
    _, org_id = op_info
    ticket = generate_ws_ticket(organization_id=org_id)
    return {"ticket": ticket, "expires_in": 30}
