#!/usr/bin/env python3
"""Prepare local backend database schema and Alembic stamp/upgrade idempotently."""

import os
import sys

repo_root = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
backend_dir = os.path.join(repo_root, "cloud", "backend")
if backend_dir not in sys.path:
    sys.path.insert(0, backend_dir)

os.chdir(backend_dir)

from alembic import command
from alembic.config import Config
from sqlalchemy import inspect, text
import time

from app.core import config as core_config
from app.core.database import SessionLocal, engine
from app.core.legacy_db import init_db
from app.core.security import clear_login_lockouts, hash_password
from app.models.user import UserModel


def _ensure_dev_admin_user() -> None:
    if not core_config.IS_DEV:
        return
    with SessionLocal() as db:
        admin = db.query(UserModel).filter(UserModel.username == "admin").first()
        if admin is None:
            db.add(
                UserModel(
                    username="admin",
                    email="admin@rescuemesh.org",
                    password_hash=hash_password("op_token_valid_1"),
                    role="operator",
                    status="active",
                    is_active=True,
                    token_version=1,
                    created_at=int(time.time()),
                    organization_id="org-default",
                )
            )
            db.commit()
        elif not admin.is_active or admin.status != "active":
            admin.is_active = True
            admin.status = "active"
            db.commit()
    clear_login_lockouts()


def main() -> int:
    insp = inspect(engine)
    cfg = Config(os.path.join(backend_dir, "alembic.ini"))

    has_revision = False
    if insp.has_table("alembic_version"):
        with engine.connect() as conn:
            has_revision = (
                conn.execute(text("SELECT version_num FROM alembic_version LIMIT 1")).first()
                is not None
            )

    if engine.dialect.name == "sqlite" and insp.has_table("node_status") and not has_revision:
        init_db()
        command.stamp(cfg, "head")
    else:
        command.upgrade(cfg, "head")
    _ensure_dev_admin_user()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
