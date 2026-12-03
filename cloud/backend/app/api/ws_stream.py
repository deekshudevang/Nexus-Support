"""WebSocket live alert & event stream endpoints."""

import asyncio
import json
import logging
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
from app.services.alert_manager import alert_manager

logger = logging.getLogger("meshlink.backend")
router = APIRouter(tags=["WebSocket Stream"])


def _effective_environment() -> str:
    main_mod = sys.modules.get("main")
    if main_mod is not None and hasattr(main_mod, "ENVIRONMENT"):
        return main_mod.ENVIRONMENT
    return ENVIRONMENT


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

    if len(alert_manager.active_connections) >= 50:
        logger.warning("Rejected WebSocket connection: active connection limit reached")
        await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
        return

    authenticated = False
    ws_org_id = "org-default"
    if ticket:
        ticket_org = consume_ws_ticket_with_org(ticket)
        if ticket_org is None:
            logger.warning("WebSocket rejected: invalid or expired ticket in query param")
            await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            return
        ws_org_id = ticket_org
        authenticated = True

    if not authenticated:
        sec_protocol = websocket.headers.get("sec-websocket-protocol", "")
        if "ticket-" in sec_protocol:
            sub_ticket = None
            for part in sec_protocol.split(","):
                p = part.strip()
                if p.startswith("ticket-"):
                    sub_ticket = p[7:]
                    break
            if sub_ticket:
                ticket_org = consume_ws_ticket_with_org(sub_ticket)
                if ticket_org is None:
                    logger.warning("WebSocket rejected: invalid or expired subprotocol ticket")
                    await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
                    return
                ws_org_id = ticket_org
                authenticated = True

    await websocket.accept()

    if not authenticated:
        try:
            auth_msg_raw = await asyncio.wait_for(websocket.receive_text(), timeout=5.0)
            auth_msg = json.loads(auth_msg_raw)
            if auth_msg.get("type") == "auth":
                provided_ticket = auth_msg.get("ticket")
                provided_token = auth_msg.get("token")
                if provided_ticket:
                    ticket_org = consume_ws_ticket_with_org(provided_ticket)
                    if ticket_org is not None:
                        ws_org_id = ticket_org
                        authenticated = True
                elif provided_token:
                    if provided_token not in REVOKED_CREDENTIALS:
                        if provided_token.count(".") == 2:
                            with get_db() as db:
                                actor = resolve_jwt_actor(provided_token, db)
                            if actor.has_permission(Permission.INCIDENT_READ):
                                ws_org_id = actor.organization_id
                                authenticated = True
                        elif any(secrets.compare_digest(provided_token, op) for op in OPERATOR_TOKENS):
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

    await alert_manager.connect(websocket, organization_id=ws_org_id)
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
