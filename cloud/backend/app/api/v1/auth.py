"""Authentication and session management endpoints."""

import secrets
import time
from typing import Optional

from fastapi import APIRouter, Depends, HTTPException, Request, Response, status
from pydantic import BaseModel, Field, field_validator
from sqlalchemy.orm import Session

from app.core import config as core_config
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
from app.core.security import (
    check_login_lockout,
    clear_login_failures,
    generate_ws_ticket,
    hash_password,
    needs_password_rehash,
    record_login_failure,
    verify_dummy_password,
    verify_password,
)
from app.models.user import UserModel

router = APIRouter(prefix="/auth", tags=["Authentication"])

_INVALID_CREDENTIALS_MSG = "Invalid username or password"


def authenticate_user_credentials(username: str, password: str, db: Session) -> Optional[dict]:
    """Authenticate username/password with timing equalization, lockout, and dev-only bootstrap fallback."""
    clean_user = (username or "").strip()
    check_login_lockout(clean_user)

    user = db.query(UserModel).filter(UserModel.username == clean_user).first()
    if user:
        valid_pw = verify_password(password, user.password_hash)
        is_enabled = bool(user.is_active and user.status == "active")
        if not valid_pw or not is_enabled:
            if not valid_pw:
                record_login_failure(clean_user)
            else:
                # Equalize timing even on inactive accounts
                verify_dummy_password(password)
            raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail=_INVALID_CREDENTIALS_MSG)

        clear_login_failures(clean_user)
        user.last_login = int(time.time())
        if needs_password_rehash(user.password_hash):
            user.password_hash = hash_password(password)
        db.commit()

        token = create_access_token(
            user_id=user.id,
            username=user.username,
            role=user.role,
            organization_id=getattr(user, "organization_id", "org-default") or "org-default",
            token_version=user.token_version,
            expires_in_sec=86400,
        )
        return {
            "token": token,
            "role": user.role,
            "username": user.username,
            "user_id": user.id,
            "organization_id": getattr(user, "organization_id", "org-default") or "org-default",
        }

    # Bootstrap static operator token path is development-only for unseeded operator/admin accounts
    verify_dummy_password(password)
    if core_config.IS_DEV and clean_user in ("operator", "admin"):
        for valid_op in core_config.OPERATOR_TOKENS:
            if secrets.compare_digest(password, valid_op):
                clear_login_failures(clean_user)
                return {
                    "token": valid_op,
                    "role": "commander",
                    "username": clean_user,
                    "user_id": 0,
                    "organization_id": getattr(core_config, "OPERATOR_TOKEN_ORG", "org-default") or "org-default",
                }

    record_login_failure(clean_user)
    raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail=_INVALID_CREDENTIALS_MSG)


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
    """Authenticate user with username/password or dev-only bootstrap operator credentials."""
    auth_result = authenticate_user_credentials(req.username, req.password, db)
    token = auth_result["token"]
    csrf_token = set_auth_cookies(response, request, token, max_age=86400)
    return LoginResponse(
        token=token,
        token_type="Bearer",
        role=auth_result["role"],
        username=auth_result["username"],
        user_id=auth_result["user_id"],
        expires_in=86400,
        csrf_token=csrf_token,
    )


@router.post("/logout")
def logout(
    request: Request,
    response: Response,
    actor: AuthenticatedActor = Depends(get_current_actor),
    db: Session = Depends(get_db_session),
):
    """Invalidate session by bumping user token version, closing active WebSockets, and clearing auth cookies."""
    if actor.user_id and actor.user_id > 0:
        user = db.query(UserModel).filter(UserModel.id == actor.user_id).first()
        if user:
            user.token_version += 1
            db.commit()
            from app.services.alert_manager import alert_manager

            alert_manager.schedule_disconnect_user(user.id)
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
    """Generate single-use, 30-second ticket bound to caller organization and user session."""
    from app.core.security import generate_ws_ticket

    ticket = generate_ws_ticket(
        organization_id=actor.organization_id,
        user_id=actor.user_id,
        token_version=actor.token_version,
    )
    return WsTicketResponse(ticket=ticket, expires_in=30)
