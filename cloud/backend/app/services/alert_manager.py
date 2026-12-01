import asyncio
import json
import logging
from typing import Optional, Set
from fastapi import WebSocket

logger = logging.getLogger("rescuemesh.alert_manager")


class AlertConnectionManager:
    def __init__(self):
        self.active_connections: Set[WebSocket] = set()
        self._lock: Optional[asyncio.Lock] = None
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self._pubsub_task: Optional[asyncio.Task] = None

    def _ensure_loop_primitives(self) -> asyncio.Lock:
        loop = asyncio.get_running_loop()
        if self._loop is not loop or self._lock is None:
            self._loop = loop
            self._lock = asyncio.Lock()
        return self._lock

    def start_pubsub(self) -> None:
        from app.core.redis_state import run_ws_pubsub_listener

        loop = asyncio.get_running_loop()
        self._loop = loop
        if self._pubsub_task is None or self._pubsub_task.done():
            self._pubsub_task = loop.create_task(run_ws_pubsub_listener(self.send_local_payload))

    async def stop_pubsub(self) -> None:
        task = self._pubsub_task
        self._pubsub_task = None
        if task is not None and not task.done():
            task.cancel()
            try:
                await task
            except asyncio.CancelledError:
                pass
            except Exception:
                pass

    async def connect(self, websocket: WebSocket):
        lock = self._ensure_loop_primitives()
        async with lock:
            self.active_connections.add(websocket)

    async def disconnect(self, websocket: WebSocket):
        lock = self._ensure_loop_primitives()
        async with lock:
            self.active_connections.discard(websocket)

    async def send_local_payload(self, payload: str) -> None:
        if not self.active_connections:
            return
        lock = self._ensure_loop_primitives()
        dead_connections = []
        async with lock:
            for connection in list(self.active_connections):
                try:
                    await connection.send_text(payload)
                except Exception:
                    dead_connections.append(connection)
            for dead in dead_connections:
                self.active_connections.discard(dead)

    async def broadcast_sos(self, packet: dict):
        from app.core.redis_state import publish_ws_broadcast

        payload = json.dumps({"type": "sos_alert", "packet": packet})
        published = publish_ws_broadcast(payload)
        if not published or self._pubsub_task is None or self._pubsub_task.done():
            await self.send_local_payload(payload)

    async def broadcast_event(self, event_data: dict):
        """Broadcast arbitrary structured domain event to all live command dashboard subscribers."""
        from app.core.redis_state import publish_ws_broadcast

        msg = json.dumps(event_data)
        published = publish_ws_broadcast(msg)
        if not published or self._pubsub_task is None or self._pubsub_task.done():
            await self.send_local_payload(msg)

    def schedule_broadcast_event(self, event_data: dict) -> None:
        """Thread-safe dispatch helper for sync worker threads and async FastAPI handlers."""
        from app.core.redis_state import publish_ws_broadcast

        msg = json.dumps(event_data)
        published = publish_ws_broadcast(msg)
        if published and self._pubsub_task is not None and not self._pubsub_task.done():
            return
        if not self.active_connections:
            return
        try:
            running = asyncio.get_running_loop()
            if self._loop is None or running is self._loop:
                running.create_task(self.send_local_payload(msg))
                return
        except RuntimeError:
            pass

        if self._loop is not None and self._loop.is_running():
            asyncio.run_coroutine_threadsafe(self.send_local_payload(msg), self._loop)
            return

        # Synchronous TestClient / unit-test fallback when no server event loop is active
        try:
            asyncio.run(self.send_local_payload(msg))
        except Exception as exc:
            logger.warning(f"Synchronous broadcast_event fallback skipped: {exc}")


alert_manager = AlertConnectionManager()
