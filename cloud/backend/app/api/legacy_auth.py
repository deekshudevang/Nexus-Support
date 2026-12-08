"""Deprecated legacy authentication endpoints routed through unified RBAC & JWT helpers."""

import time
from typing import Optional

from fastapi import APIRouter, Depends, Header, HTTPException, Request, Response, status
from pydantic import BaseModel, Field
from sqlalchemy.orm import Session

from app.api.v1.admin import VALID_USER_ROLES
from app.api.v1.auth import authenticate_user_credentials
from app.core.database import get_db_session
from app.core.rbac import (
    ROLE_HIERARCHY,
    AuthenticatedActor,
    Permission,
    clear_auth_cookies,
    decode_access_token,
    extract_actor_token,
    require_permission,
    set_auth_cookies,
)
from app.core.security import generate_ws_ticket, hash_password, validate_password_policy
from app.models.user import UserModel

router = APIRouter(tags=["Legacy Auth"])


class UserCreateRequest(BaseModel):
    username: str = Field(..., min_length=3, max_length=64)
    password: str = Field(..., min_length=6, max_length=128)
    role: str = Field("operator", max_length=32)


class OperatorLoginRequest(BaseModel):
    username: str = Field(..., min_length=1, max_length=64)
    password: str = Field(..., min_length=1, max_length=128)


@router.post("/api/auth/register", deprecated=True)
def register_user(
    req: UserCreateRequest,
    actor: AuthenticatedActor = Depends(require_permission(Permission.USER_MANAGE)),
    db: Session = Depends(get_db_session),
):
    """Deprecated alias for /api/v1/admin/users; requires USER_MANAGE, org scoping, and role ceiling."""
    target_role = (req.role or "").strip().lower()
    if target_role not in VALID_USER_ROLES:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=f"Invalid role '{req.role}'")

    caller_rank = ROLE_HIERARCHY.get(actor.role, 0)
    target_rank = ROLE_HIERARCHY.get(target_role, 999)
    if target_rank > caller_rank:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail="Cannot create user with higher privilege rank than caller",
        )

    validate_password_policy(req.password, req.username)

    existing = db.query(UserModel).filter(UserModel.username == req.username.strip()).first()
    if existing:
        raise HTTPException(status_code=400, detail="Username already exists")

    hashed = hash_password(req.password)
    user = UserModel(
        username=req.username.strip(),
        password_hash=hashed,
        role=target_role,
        status="active",
        is_active=True,
        token_version=1,
        created_at=int(time.time()),
        organization_id=actor.organization_id,
    )
    db.add(user)
    db.commit()
    return {"status": "success", "username": user.username, "role": user.role, "organization_id": user.organization_id}


@router.post("/api/auth/token")
def operator_token_login(
    req: OperatorLoginRequest,
    request: Request,
    response: Response,
    db: Session = Depends(get_db_session),
):
    """Issue a signed per-user JWT matching DB role & organization (dev bootstrap token allowed only when IS_DEV)."""
    auth_result = authenticate_user_credentials(req.username, req.password, db)
    token = auth_result["token"]
    csrf_token = set_auth_cookies(response, request, token, max_age=86400)
    return {
        "access_token": token,
        "token_type": "bearer",
        "role": auth_result["role"],
        "username": auth_result["username"],
        "csrf_token": csrf_token,
    }


@router.post("/api/auth/logout")
def operator_logout(
    request: Request,
    response: Response,
    authorization: Optional[str] = Header(None),
    x_operator_token: Optional[str] = Header(None),
    db: Session = Depends(get_db_session),
):
    """Invalidate active JWT session (bump token_version) when present and clear auth cookies."""
    token, _ = extract_actor_token(request, authorization, x_operator_token)
    if token and token.count(".") == 2:
        try:
            payload = decode_access_token(token)
            user_id = int(payload["sub"])
            token_ver = int(payload.get("ver", 1))
            user = db.query(UserModel).filter(UserModel.id == user_id).first()
            if user and user.is_active and user.token_version == token_ver:
                user.token_version += 1
                db.commit()
                from app.services.alert_manager import alert_manager

                alert_manager.schedule_disconnect_user(user.id)
        except Exception:
            pass
    clear_auth_cookies(response, request)
    return {"status": "SUCCESS", "message": "Session cookies cleared"}


@router.post("/api/auth/ws-ticket")
def issue_ws_ticket(
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_READ)),
):
    """Issue WebSocket ticket through unified RBAC and tenant binding."""
    ticket = generate_ws_ticket(organization_id=actor.organization_id)
    return {"ticket": ticket, "expires_in": 30}
