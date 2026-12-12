"""Database initialization, schema checks, and SQLite multi-path helper for Nexus Support Backend."""

from contextlib import contextmanager
import sys
import time
from typing import Optional

from sqlalchemy import create_engine, inspect, text
from sqlalchemy.orm import sessionmaker
from sqlalchemy.pool import NullPool

from app.core.config import DATABASE_PATH, DATABASE_URL, IS_DEV
from app.core.database import Base, engine
from app.core.security import hash_password
from app.models.assignment import AssignmentModel  # noqa: F401
from app.models.incident import IncidentModel  # noqa: F401
from app.models.incident_event import IncidentEventModel  # noqa: F401
from app.models.location_event import LocationEventModel  # noqa: F401
from app.models.node import NodeStatusModel  # noqa: F401
from app.models.outbox_event import OutboxEventModel  # noqa: F401
from app.models.organization import OrganizationModel  # noqa: F401
from app.models.push_delivery import (  # noqa: F401
    PushDeadLetterModel,
    PushDeliveryRecordModel,
    PushSubscriptionModel,
)
from app.models.responder import ResponderModel  # noqa: F401
from app.models.sos import SosPacketModel  # noqa: F401
from app.models.user import UserModel

_cached_migration_head: Optional[str] = None


def _ensure_additive_columns_sqlite(target_engine) -> None:
    if target_engine.dialect.name != "sqlite":
        return
    inspector = inspect(target_engine)
    additions = {
        "sos_packets": {
            "originChannel": "VARCHAR(32)",
            "gatewayDeviceId": "VARCHAR(128)",
            "relayDeviceId": "VARCHAR(128)",
            "meshAckAt": "BIGINT",
            "organization_id": "VARCHAR(64) NOT NULL DEFAULT 'org-default'",
        },
        "incidents": {
            "origin_channel": "VARCHAR(32)",
            "gateway_device_id": "VARCHAR(128)",
            "relay_device_id": "VARCHAR(128)",
            "mesh_ack_at": "BIGINT",
        },
        "audit_logs": {
            "organization_id": "VARCHAR(64) DEFAULT 'org-default'",
        },
        "stream_events": {
            "organization_id": "VARCHAR(64) NOT NULL DEFAULT 'org-default'",
        },
        "outbox_events": {
            "organization_id": "VARCHAR(64) NOT NULL DEFAULT 'org-default'",
        },
        "node_status": {
            "organization_id": "VARCHAR(64) NOT NULL DEFAULT 'org-default'",
        },
    }
    with target_engine.begin() as conn:
        for table_name, cols in additions.items():
            if not inspector.has_table(table_name):
                continue
            existing = {c["name"] for c in inspector.get_columns(table_name)}
            for col_name, col_type in cols.items():
                if col_name not in existing:
                    conn.execute(text(f"ALTER TABLE {table_name} ADD COLUMN {col_name} {col_type}"))

        if inspector.has_table("node_status"):
            node_cols = {c["name"]: c for c in inspector.get_columns("node_status")}
            lat_not_null = node_cols.get("latitude", {}).get("nullable") is False
            lon_not_null = node_cols.get("longitude", {}).get("nullable") is False
            if lat_not_null or lon_not_null:
                conn.execute(text(
                    """
                    CREATE TABLE node_status_new (
                        "deviceId" VARCHAR(128) PRIMARY KEY,
                        "displayName" VARCHAR(128) NOT NULL,
                        role VARCHAR(64) NOT NULL,
                        "batteryLevel" INTEGER NOT NULL,
                        "needsHelp" BOOLEAN NOT NULL DEFAULT 0,
                        latitude FLOAT NULL,
                        longitude FLOAT NULL,
                        timestamp INTEGER NOT NULL,
                        organization_id VARCHAR(64) NOT NULL DEFAULT 'org-default'
                    )
                    """
                ))
                conn.execute(text(
                    """
                    INSERT INTO node_status_new (
                        "deviceId", "displayName", role, "batteryLevel", "needsHelp",
                        latitude, longitude, timestamp, organization_id
                    )
                    SELECT "deviceId", "displayName", role, "batteryLevel", "needsHelp",
                           latitude, longitude, timestamp, COALESCE(organization_id, 'org-default')
                    FROM node_status
                    """
                ))
                conn.execute(text("DROP TABLE node_status"))
                conn.execute(text("ALTER TABLE node_status_new RENAME TO node_status"))
                conn.execute(text('CREATE INDEX IF NOT EXISTS ix_node_status_deviceId ON node_status ("deviceId")'))
                conn.execute(text("CREATE INDEX IF NOT EXISTS idx_node_status_timestamp_desc ON node_status (timestamp DESC)"))
                conn.execute(text("CREATE INDEX IF NOT EXISTS ix_node_status_organization_id ON node_status (organization_id)"))


def _effective_database_path(target: Optional[str] = None) -> str:
    if target:
        return target
    main_mod = sys.modules.get("main")
    if main_mod is not None and hasattr(main_mod, "DATABASE_PATH"):
        return main_mod.DATABASE_PATH
    return DATABASE_PATH


def _effective_is_dev() -> bool:
    main_mod = sys.modules.get("main")
    if main_mod is not None and hasattr(main_mod, "IS_DEV"):
        return bool(main_mod.IS_DEV)
    return IS_DEV


def _get_target_engine(target: Optional[str] = None):
    if DATABASE_URL.startswith("postgresql"):
        return engine
    target_path = _effective_database_path(target)
    if target_path and target_path != "meshlink_sync.db":
        return create_engine(
            f"sqlite:///{target_path}",
            connect_args={"check_same_thread": False},
            poolclass=NullPool,
        )
    return engine


def init_db(db_path: Optional[str] = None) -> None:
    target_engine = _get_target_engine(db_path)
    Base.metadata.create_all(bind=target_engine)
    _ensure_additive_columns_sqlite(target_engine)
    if _effective_is_dev():
        Session = sessionmaker(bind=target_engine)
        with Session() as s:
            if s.query(UserModel).count() == 0:
                seed_hash = hash_password("op_token_valid_1")
                s.add(
                    UserModel(
                        username="admin",
                        email="admin@rescuemesh.org",
                        password_hash=seed_hash,
                        role="operator",
                        status="active",
                        is_active=True,
                        token_version=1,
                        created_at=int(time.time()),
                        organization_id="org-default",
                    )
                )
                s.commit()


@contextmanager
def get_db(db_path: Optional[str] = None):
    target_engine = _get_target_engine(db_path)
    if target_engine is engine:
        from app.core.database import SessionLocal

        session = SessionLocal()
        try:
            yield session
        finally:
            session.close()
    else:
        Session = sessionmaker(autocommit=False, autoflush=False, bind=target_engine)
        session = Session()
        try:
            yield session
        finally:
            session.close()


def get_migration_head() -> str:
    global _cached_migration_head
    if _cached_migration_head is None:
        try:
            from alembic.config import Config
            from alembic.script import ScriptDirectory

            alembic_cfg = Config("alembic.ini")
            script = ScriptDirectory.from_config(alembic_cfg)
            _cached_migration_head = script.get_current_head()
        except Exception:
            _cached_migration_head = "unknown"
    return _cached_migration_head or "unknown"
