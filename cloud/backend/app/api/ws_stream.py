"""WebSocket live alert & event stream endpoints."""

import asyncio
import json
import logging
import os
import secrets
import sys
import time
from typing import Optional

from fastapi import APIRouter, Query, WebSocket, WebSocketDisconnect, status

from app.core import config as core_config
from app.core.config import CORS_ORIGINS, ENVIRONMENT, OPERATOR_TOKENS, REVOKED_CREDENTIALS
from app.core.legacy_db import get_db
from app.core.rbac import Permission, resolve_jwt_actor
from app.core.security import consume_ws_ticket_with_org
from app.models.user import UserModel
from app.services.alert_manager import alert_manager

logger = logging.getLogger("meshlink.backend")
router = APIRouter(tags=["WebSocket Stream"])

MAX_WS_CONNECTIONS_TOTAL = int(os.getenv("MAX_WS_CONNECTIONS_TOTAL", "500"))
MAX_WS_CONNECTIONS_PER_ORG = int(os.getenv("MAX_WS_CONNECTIONS_PER_ORG", "25"))
WS_REVOCATION_CHECK_SEC = float(os.getenv("WS_REVOCATION_CHECK_SEC", "5.0"))


def _effective_environment() -> str:
    main_mod = sys.modules.get("main")
    if main_mod is not None and hasattr(main_mod, "ENVIRONMENT"):
        return main_mod.ENVIRONMENT
    return ENVIRONMENT


def _is_jwt_session_still_valid(user_id: Optional[int], token_version: Optional[int]) -> bool:
    if user_id is None:
        return True
    with get_db() as db:
        user = db.query(UserModel).filter(UserModel.id == user_id).first()
        if not user or not user.is_active or user.status != "active":
            return False
        if token_version is not None and user.token_version != token_version:
            return False
        return True


@router.websocket("/ws/alerts")
@router.websocket("/ws/events")
async def websocket_alerts(
    websocket: WebSocket,
    ticket: Optional[str] = Query(None),
    since_seq: Optional[int] = Query(None),
):
    origin = websocket.headers.get("origin")
    if origin and CORS_ORIGINS != ["*"]:
        normalized_origin = origin.rstrip("/")
        if not any(normalized_origin == o.rstrip("/") for o in CORS_ORIGINS):
            logger.warning("Rejected WebSocket connection from unauthorized origin: %s", origin)
            await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            return

    if _effective_environment() == "production":
        forwarded_proto = websocket.headers.get("x-forwarded-proto", "")
        if websocket.url.scheme != "wss" and forwarded_proto != "https":
            logger.warning("Rejected non-TLS WebSocket connection in production environment")
            await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            return

    if len(alert_manager.active_connections) >= MAX_WS_CONNECTIONS_TOTAL:
        logger.warning("Rejected WebSocket connection: global active connection limit reached")
        await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
        return

    authenticated = False
    ws_org_id = "org-default"
    auth_user_id: Optional[int] = None
    auth_token_version: Optional[int] = None
    accepted_subprotocol: Optional[str] = None
    if ticket:
        from app.core.security import consume_ws_ticket_context

        ticket_ctx = consume_ws_ticket_context(ticket)
        if ticket_ctx is None:
            logger.warning("WebSocket rejected: invalid or expired ticket in query param")
            await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            return
        ws_org_id = ticket_ctx["organization_id"]
        auth_user_id = ticket_ctx["user_id"]
        auth_token_version = ticket_ctx["token_version"]
        authenticated = True

    if not authenticated:
        sec_protocol = websocket.headers.get("sec-websocket-protocol", "")
        if "ticket-" in sec_protocol:
            sub_ticket = None
            for part in sec_protocol.split(","):
                p = part.strip()
                if p.startswith("ticket-"):
                    sub_ticket = p[7:]
                    accepted_subprotocol = p
                    break
            if sub_ticket:
                from app.core.security import consume_ws_ticket_context

                ticket_ctx = consume_ws_ticket_context(sub_ticket)
                if ticket_ctx is None:
                    logger.warning("WebSocket rejected: invalid or expired subprotocol ticket")
                    await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
                    return
                ws_org_id = ticket_ctx["organization_id"]
                auth_user_id = ticket_ctx["user_id"]
                auth_token_version = ticket_ctx["token_version"]
                authenticated = True

    if authenticated and alert_manager.count_for_org(ws_org_id) >= MAX_WS_CONNECTIONS_PER_ORG:
        logger.warning("Rejected WebSocket connection: per-org limit reached for %s", ws_org_id)
        await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
        return

    if accepted_subprotocol:
        await websocket.accept(subprotocol=accepted_subprotocol)
    else:
        await websocket.accept()

    if not authenticated:
        try:
            auth_msg_raw = await asyncio.wait_for(websocket.receive_text(), timeout=5.0)
            auth_msg = json.loads(auth_msg_raw)
            if auth_msg.get("type") == "auth":
                provided_ticket = auth_msg.get("ticket")
                provided_token = auth_msg.get("token")
                if provided_ticket:
                    from app.core.security import consume_ws_ticket_context

                    ticket_ctx = consume_ws_ticket_context(provided_ticket)
                    if ticket_ctx is not None:
                        ws_org_id = ticket_ctx["organization_id"]
                        auth_user_id = ticket_ctx["user_id"]
                        auth_token_version = ticket_ctx["token_version"]
                        authenticated = True
                elif provided_token:
                    if provided_token not in REVOKED_CREDENTIALS:
                        if provided_token.count(".") == 2:
                            with get_db() as db:
                                actor = resolve_jwt_actor(provided_token, db)
                            if actor.has_permission(Permission.INCIDENT_READ):
                                ws_org_id = actor.organization_id
                                auth_user_id = actor.user_id
                                auth_token_version = actor.token_version
                                authenticated = True
                        elif _effective_environment() == "development" and core_config.IS_DEV and any(
                            secrets.compare_digest(provided_token, op) for op in OPERATOR_TOKENS
                        ):
                            ws_org_id = getattr(core_config, "OPERATOR_TOKEN_ORG", "org-default") or "org-default"
                            authenticated = True
        except (asyncio.TimeoutError, json.JSONDecodeError, Exception):
            authenticated = False

        if not authenticated:
            logger.warning("WebSocket client failed timed authentication message or timed out")
            try:
                await websocket.send_text(json.dumps({"type": "error", "message": "Authentication required"}))
                await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            except Exception:
                pass
            return

        if alert_manager.count_for_org(ws_org_id) >= MAX_WS_CONNECTIONS_PER_ORG:
            logger.warning("Rejected WebSocket connection after auth: per-org limit reached for %s", ws_org_id)
            try:
                await websocket.send_text(json.dumps({"type": "error", "message": "Organization connection limit reached"}))
                await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            except Exception:
                pass
            return

    await alert_manager.connect(websocket, organization_id=ws_org_id, user_id=auth_user_id)
    try:
        await websocket.send_text(
            json.dumps({"type": "authenticated", "message": "Connected to authenticated live SOS alert stream"})
        )

        if since_seq is not None and since_seq >= 0:
            from app.models.stream_event import StreamEventModel

            with get_db() as db:
                historical = (
                    db.query(StreamEventModel)
                    .filter(
                        StreamEventModel.stream_seq > since_seq,
                        StreamEventModel.organization_id == ws_org_id,
                    )
                    .order_by(StreamEventModel.stream_seq.asc())
                    .limit(5000)
                    .all()
                )
                max_s = since_seq
                for he in historical:
                    max_s = he.stream_seq
                    await websocket.send_text(
                        json.dumps({
                            "type": "replay_event",
                            "stream_seq": he.stream_seq,
                            "event_id": he.event_id,
                            "event_type": he.event_type,
                            "aggregate_type": he.aggregate_type,
                            "aggregate_id": he.aggregate_id,
                            "payload": he.payload,
                            "occurred_at": he.occurred_at,
                        })
                    )
                await websocket.send_text(
                    json.dumps({"type": "replay_complete", "last_seq": max_s, "count": len(historical)})
                )

        while True:
            if auth_user_id is not None:
                try:
                    data = await asyncio.wait_for(websocket.receive_text(), timeout=WS_REVOCATION_CHECK_SEC)
                except asyncio.TimeoutError:
                    if not _is_jwt_session_still_valid(auth_user_id, auth_token_version):
                        await websocket.send_text(json.dumps({"type": "error", "message": "Session revoked"}))
                        await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
                        break
                    continue
                if not _is_jwt_session_still_valid(auth_user_id, auth_token_version):
                    await websocket.send_text(json.dumps({"type": "error", "message": "Session revoked"}))
                    await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
                    break
            else:
                data = await websocket.receive_text()

            try:
                parsed = json.loads(data)
                if parsed.get("type") == "ping":
                    await websocket.send_text(json.dumps({"type": "pong", "timestamp": int(time.time())}))
            except Exception:
                pass
    except (WebSocketDisconnect, Exception):
        pass
    finally:
        await alert_manager.disconnect(websocket)
