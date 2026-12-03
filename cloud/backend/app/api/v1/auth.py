"""Authentication and session management endpoints."""

import secrets
import time
from typing import Optional

from fastapi import APIRouter, Depends, HTTPException, Request, Response, status
from pydantic import BaseModel, Field, field_validator
from sqlalchemy.orm import Session

from app.core.config import OPERATOR_TOKENS
from app.core.database import get_db_session
from app.core.rbac import (
    AuthenticatedActor,
    clear_auth_cookies,
    create_access_token,
    get_current_actor,
    require_permission,
    set_auth_cookies,
    Permission,
)
from app.core.security import generate_ws_ticket, verify_password
from app.models.user import UserModel

router = APIRouter(prefix="/auth", tags=["Authentication"])


class LoginRequest(BaseModel):
    username: str = Field(..., min_length=1, max_length=64)
    password: str = Field(..., min_length=1, max_length=256)

    @field_validator("username")
    @classmethod
    def validate_username_non_blank(cls, v: str) -> str:
        cleaned = v.strip()
        if not cleaned or any(ord(ch) < 32 for ch in cleaned):
            raise ValueError("Invalid username")
        return cleaned


class LoginResponse(BaseModel):
    token: str
    token_type: str = "Bearer"
    role: str
    username: str
    user_id: Optional[int] = None
    expires_in: int = 86400
    csrf_token: Optional[str] = None


class MeResponse(BaseModel):
    actor_id: str
    username: str
    role: str
    permissions: list[str]
    user_id: Optional[int] = None
    device_id: Optional[str] = None


class WsTicketResponse(BaseModel):
    ticket: str
    expires_in: int = 30


@router.post("/login", response_model=LoginResponse)
def login(req: LoginRequest, request: Request, response: Response, db: Session = Depends(get_db_session)):
    """Authenticate user with username/password or bootstrap operator credentials."""
    user = db.query(UserModel).filter(UserModel.username == req.username).first()

    if user:
        if not user.is_active or user.status != "active":
            raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="User account is inactive")
        if not verify_password(req.password, user.password_hash):
            raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid username or password")

        # Update last login
        user.last_login = int(time.time())
        db.commit()

        token = create_access_token(
            user_id=user.id,
            username=user.username,
            role=user.role,
            organization_id=getattr(user, "organization_id", "org-default"),
            token_version=user.token_version,
            expires_in_sec=86400,
        )
        csrf_token = set_auth_cookies(response, request, token, max_age=86400)
        return LoginResponse(
            token=token,
            token_type="Bearer",
            role=user.role,
            username=user.username,
            user_id=user.id,
            expires_in=86400,
            csrf_token=csrf_token,
        )

    # Check for legacy bootstrap operator token when logging in as operator/admin
    if req.username in ("operator", "admin"):
        for valid_op in OPERATOR_TOKENS:
            if secrets.compare_digest(req.password, valid_op):
                csrf_token = set_auth_cookies(response, request, valid_op, max_age=86400)
                return LoginResponse(
                    token=valid_op,
                    token_type="Bearer",
                    role="commander",
                    username=req.username,
                    user_id=0,
                    expires_in=86400,
                    csrf_token=csrf_token,
                )

    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid username or password")


@router.post("/logout")
def logout(
    request: Request,
    response: Response,
    actor: AuthenticatedActor = Depends(get_current_actor),
    db: Session = Depends(get_db_session),
):
    """Invalidate session by bumping user token version and clearing auth cookies."""
    if actor.user_id and actor.user_id > 0:
        user = db.query(UserModel).filter(UserModel.id == actor.user_id).first()
        if user:
            user.token_version += 1
            db.commit()
    clear_auth_cookies(response, request)
    return {"status": "SUCCESS", "message": "Logged out and tokens invalidated"}


@router.get("/me", response_model=MeResponse)
def get_current_user_profile(actor: AuthenticatedActor = Depends(get_current_actor)):
    """Return identity and granted capabilities of the current actor."""
    return MeResponse(
        actor_id=actor.actor_id,
        username=actor.username,
        role=actor.role,
        permissions=[p.value for p in actor.permissions],
        user_id=actor.user_id,
        device_id=actor.device_id,
    )


@router.post("/ws-ticket", response_model=WsTicketResponse)
def issue_ws_ticket(
    actor: AuthenticatedActor = Depends(require_permission(Permission.INCIDENT_READ)),
):
    """Generate single-use, 30-second ticket bound to caller organization for WebSocket connections."""
    ticket = generate_ws_ticket(organization_id=actor.organization_id)
    return WsTicketResponse(ticket=ticket, expires_in=30)
