"""Audit logging and sanitized runtime system error tracking helpers."""

import threading
import time
from typing import Optional
from sqlalchemy.orm import Session

from app.models.audit_log import AuditLogModel

_error_lock = threading.Lock()
_last_error: Optional[dict] = None


def record_system_error(source: str, message: str) -> None:
    """Store most recent non-secret backend error summary for admin health diagnostics."""
    global _last_error
    safe_msg = (message or "Unknown error").strip()[:240]
    with _error_lock:
        _last_error = {
            "source": source,
            "message": safe_msg,
            "timestamp": int(time.time()),
        }


def get_last_system_error() -> Optional[dict]:
    with _error_lock:
        return dict(_last_error) if _last_error else None


def record_audit_log(
    db: Session,
    event_type: str,
    actor_id: Optional[str],
    organization_id: str = "org-default",
    target_type: Optional[str] = None,
    target_id: Optional[str] = None,
    details: Optional[dict] = None,
    ip_address: Optional[str] = None,
    commit: bool = False,
) -> AuditLogModel:
    """Append an immutable tenant-scoped entry into audit_logs."""
    entry = AuditLogModel(
        event_type=event_type,
        actor_id=actor_id,
        organization_id=organization_id or "org-default",
        target_type=target_type,
        target_id=target_id,
        details=details or {},
        ip_address=ip_address,
        created_at=int(time.time()),
    )
    db.add(entry)
    if commit:
        db.commit()
    return entry
