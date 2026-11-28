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

    def _ensure_loop_primitives(self) -> asyncio.Lock:
        loop = asyncio.get_running_loop()
        if self._loop is not loop or self._lock is None:
            self._loop = loop
            self._lock = asyncio.Lock()
        return self._lock

    async def connect(self, websocket: WebSocket):
        lock = self._ensure_loop_primitives()
        async with lock:
            self.active_connections.add(websocket)

    async def disconnect(self, websocket: WebSocket):
        lock = self._ensure_loop_primitives()
        async with lock:
            self.active_connections.discard(websocket)

    async def broadcast_sos(self, packet: dict):
        if not self.active_connections:
            return
        lock = self._ensure_loop_primitives()
        dead_connections = []
        payload = json.dumps({"type": "sos_alert", "packet": packet})
        async with lock:
            for connection in list(self.active_connections):
                try:
                    await connection.send_text(payload)
                except Exception:
                    dead_connections.append(connection)
            for dead in dead_connections:
                self.active_connections.discard(dead)

    async def broadcast_event(self, event_data: dict):
        """Broadcast arbitrary structured domain event to all live command dashboard subscribers."""
        if not self.active_connections:
            return
        lock = self._ensure_loop_primitives()
        dead_connections = []
        msg = json.dumps(event_data)
        async with lock:
            for connection in list(self.active_connections):
                try:
                    await connection.send_text(msg)
                except Exception:
                    dead_connections.append(connection)
            for dead in dead_connections:
                self.active_connections.discard(dead)

    def schedule_broadcast_event(self, event_data: dict) -> None:
        """Thread-safe dispatch helper for sync worker threads and async FastAPI handlers."""
        if not self.active_connections:
            return
        try:
            running = asyncio.get_running_loop()
            if self._loop is None or running is self._loop:
                running.create_task(self.broadcast_event(event_data))
                return
        except RuntimeError:
            pass

        if self._loop is not None and self._loop.is_running():
            asyncio.run_coroutine_threadsafe(self.broadcast_event(event_data), self._loop)
            return

        # Synchronous TestClient / unit-test fallback when no server event loop is active
        try:
            asyncio.run(self.broadcast_event(event_data))
        except Exception as exc:
            logger.warning(f"Synchronous broadcast_event fallback skipped: {exc}")


alert_manager = AlertConnectionManager()
