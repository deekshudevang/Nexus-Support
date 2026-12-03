"""Alembic migration discipline tests: single head + clean upgrade/downgrade/upgrade round-trips on SQLite and Postgres."""

import os
import tempfile

import pytest
from alembic import command
from alembic.config import Config
from alembic.script import ScriptDirectory
from sqlalchemy import create_engine, inspect, text


BACKEND_DIR = os.path.dirname(os.path.abspath(__file__))
ALEMBIC_INI = os.path.join(BACKEND_DIR, "alembic.ini")


def _make_config(db_url: str) -> Config:
    cfg = Config(ALEMBIC_INI)
    cfg.set_main_option("script_location", os.path.join(BACKEND_DIR, "alembic"))
    cfg.set_main_option("sqlalchemy.url", db_url)
    return cfg


def test_single_alembic_head_revision():
    cfg = _make_config("sqlite:///:memory:")
    script = ScriptDirectory.from_config(cfg)
    heads = script.get_heads()
    assert len(heads) == 1, f"Multiple Alembic heads detected: {heads}"


def test_sqlite_upgrade_downgrade_upgrade_roundtrip():
    with tempfile.TemporaryDirectory() as tmp:
        db_file = os.path.join(tmp, "b5_roundtrip.db")
        url = f"sqlite:///{db_file}"
        cfg = _make_config(url)
        prev = os.environ.get("DATABASE_URL")
        os.environ["DATABASE_URL"] = url
        try:
            command.upgrade(cfg, "head")
            eng = create_engine(url)
            try:
                tables_up = set(inspect(eng).get_table_names())
                assert {
                    "users",
                    "organizations",
                    "sos_packets",
                    "node_status",
                    "incidents",
                    "location_events",
                    "map_regions",
                    "push_subscriptions",
                    "push_delivery_records",
                    "push_dead_letter_queue",
                    "shift_handovers",
                }.issubset(tables_up)
            finally:
                eng.dispose()

            command.downgrade(cfg, "base")
            eng_down = create_engine(url)
            try:
                tables_down = set(inspect(eng_down).get_table_names())
                assert tables_down <= {"alembic_version"}
            finally:
                eng_down.dispose()

            command.upgrade(cfg, "head")
            eng_reup = create_engine(url)
            try:
                tables_reup = set(inspect(eng_reup).get_table_names())
                assert {"users", "organizations", "incidents", "push_dead_letter_queue", "shift_handovers"}.issubset(tables_reup)
            finally:
                eng_reup.dispose()
        finally:
            if prev is None:
                os.environ.pop("DATABASE_URL", None)
            else:
                os.environ["DATABASE_URL"] = prev


def test_postgres_clean_upgrade_downgrade_upgrade_roundtrip():
    base_url = os.getenv(
        "TEST_POSTGRES_URL",
        "postgresql://rescuemesh:rescuemesh_dev_secret@127.0.0.1:5432/rescuemesh",
    )
    if base_url.startswith("sqlite"):
        pytest.skip("Postgres not configured")

    scratch_db = "rescuemesh_b5_roundtrip"
    admin_url = base_url
    scratch_url = base_url.rsplit("/", 1)[0] + f"/{scratch_db}"

    admin_engine = create_engine(admin_url, isolation_level="AUTOCOMMIT")
    try:
        with admin_engine.connect() as conn:
            conn.execute(text("SELECT 1"))
    except Exception as exc:
        admin_engine.dispose()
        pytest.skip(f"Local PostgreSQL server unavailable: {exc}")

    try:
        with admin_engine.connect() as conn:
            conn.execute(text(f"DROP DATABASE IF EXISTS {scratch_db} WITH (FORCE)"))
            conn.execute(text(f"CREATE DATABASE {scratch_db}"))

        scratch_engine = create_engine(scratch_url, isolation_level="AUTOCOMMIT")
        try:
            with scratch_engine.connect() as conn:
                conn.execute(text("CREATE EXTENSION IF NOT EXISTS postgis"))
        finally:
            scratch_engine.dispose()

        cfg = _make_config(scratch_url)
        prev = os.environ.get("DATABASE_URL")
        os.environ["DATABASE_URL"] = scratch_url
        try:
            command.upgrade(cfg, "head")
            eng = create_engine(scratch_url)
            try:
                with eng.connect() as conn:
                    idx_count = conn.execute(
                        text("SELECT COUNT(*) FROM pg_indexes WHERE indexname = 'ix_incidents_spatial_geog'")
                    ).scalar()
                    trg_count = conn.execute(
                        text("SELECT COUNT(*) FROM pg_trigger WHERE tgname = 'trg_incidents_sync_geom'")
                    ).scalar()
                    assert idx_count == 1
                    assert trg_count == 1
            finally:
                eng.dispose()

            command.downgrade(cfg, "base")
            eng_down = create_engine(scratch_url)
            try:
                tables_down = set(inspect(eng_down).get_table_names())
                assert "incidents" not in tables_down
                assert "push_dead_letter_queue" not in tables_down
            finally:
                eng_down.dispose()

            command.upgrade(cfg, "head")
            eng_reup = create_engine(scratch_url)
            try:
                tables_reup = set(inspect(eng_reup).get_table_names())
                assert {
                    "users",
                    "incidents",
                    "map_regions",
                    "push_delivery_records",
                    "push_dead_letter_queue",
                }.issubset(tables_reup)
            finally:
                eng_reup.dispose()
        finally:
            if prev is None:
                os.environ.pop("DATABASE_URL", None)
            else:
                os.environ["DATABASE_URL"] = prev
    finally:
        with admin_engine.connect() as conn:
            conn.execute(text(f"DROP DATABASE IF EXISTS {scratch_db} WITH (FORCE)"))
        admin_engine.dispose()
