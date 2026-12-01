"""Tests for B3: PostGIS ST_DWithin/ST_Distance vs SQLite Haversine equivalence and GiST EXPLAIN plan check."""

import os
import subprocess
import sys
import time
import uuid

import pytest
from sqlalchemy import create_engine, text
from sqlalchemy.orm import sessionmaker

from app.core.database import Base
from app.models.incident import IncidentModel
from app.services.incident_service import create_incident, find_nearby_duplicate_candidates

PG_TEST_URL = os.getenv(
    "TEST_POSTGRES_URL",
    "postgresql+psycopg2://rescuemesh:rescuemesh_dev_secret@127.0.0.1:5432/rescuemesh",
)


def _pg_available() -> bool:
    try:
        eng = create_engine(PG_TEST_URL)
        with eng.connect() as conn:
            res = conn.execute(text("SELECT PostGIS_Version()")).scalar()
            return bool(res)
    except Exception:
        return False


def test_sqlite_and_postgis_spatial_equivalence_and_gist_explain():
    if not _pg_available():
        pytest.skip(f"Live PostgreSQL+PostGIS not reachable at {PG_TEST_URL}")

    backend_dir = os.path.dirname(os.path.abspath(__file__))
    env = os.environ.copy()
    env["DATABASE_URL"] = PG_TEST_URL
    subprocess.run(
        [sys.executable, "-m", "alembic", "upgrade", "head"],
        cwd=backend_dir,
        env=env,
        check=True,
    )

    pg_engine = create_engine(PG_TEST_URL)
    PgSession = sessionmaker(bind=pg_engine)

    sqlite_engine = create_engine("sqlite:///:memory:")
    Base.metadata.create_all(bind=sqlite_engine)
    SqliteSession = sessionmaker(bind=sqlite_engine)

    now = int(time.time())
    org_id = f"org-b3-{uuid.uuid4().hex[:8]}"
    near_id = f"inc_near_{uuid.uuid4().hex[:8]}"
    far_id = f"inc_far_{uuid.uuid4().hex[:8]}"
    target_id = f"inc_tgt_{uuid.uuid4().hex[:8]}"

    # Seed identical rows into SQLite and PostgreSQL
    rows_spec = [
        (near_id, 12.9735, 77.5946),  # ~211m north -> within 500m
        (far_id, 12.9816, 77.5946),   # ~1112m north -> outside 500m
    ]

    with SqliteSession() as sq_db, PgSession() as pg_db:
        try:
            for inc_id, lat, lon in rows_spec:
                for sess in (sq_db, pg_db):
                    sess.add(
                        IncidentModel(
                            id=inc_id,
                            title=f"Incident {inc_id}",
                            description="Spatial test",
                            category="MEDICAL",
                            priority=2,
                            severity=7,
                            status="REPORTED",
                            organization_id=org_id,
                            source="FIELD",
                            latitude=lat,
                            longitude=lon,
                            version=1,
                            created_at=now,
                            updated_at=now,
                        )
                    )
            sq_db.commit()
            pg_db.commit()

            sq_matches = find_nearby_duplicate_candidates(
                db=sq_db,
                latitude=12.9716,
                longitude=77.5946,
                category="MEDICAL",
                organization_id=org_id,
                recent_threshold=now - 3600,
                exclude_incident_id=target_id,
                radius_m=500.0,
            )
            pg_matches = find_nearby_duplicate_candidates(
                db=pg_db,
                latitude=12.9716,
                longitude=77.5946,
                category="MEDICAL",
                organization_id=org_id,
                recent_threshold=now - 3600,
                exclude_incident_id=target_id,
                radius_m=500.0,
            )

            assert [m[0] for m in sq_matches] == [near_id]
            assert [m[0] for m in pg_matches] == [near_id]
            assert abs(sq_matches[0][1] - pg_matches[0][1]) < 3.0, (
                f"Distance divergence too high: sqlite={sq_matches[0][1]}m vs postgis={pg_matches[0][1]}m"
            )

            # Verify PostgreSQL planner uses GiST spatial index on ST_DWithin query
            pg_db.execute(text("SET LOCAL enable_seqscan = off"))
            plan_rows = pg_db.execute(
                text(
                    """
                    EXPLAIN
                    SELECT id
                      FROM incidents
                     WHERE geom IS NOT NULL
                       AND ST_DWithin(
                               geom::geography,
                               ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326)::geography,
                               500.0
                           )
                    """
                )
            ).fetchall()
            plan_text = "\n".join(str(r[0]) for r in plan_rows)
            assert "ix_incidents_spatial_geog" in plan_text, f"Expected GiST index scan in EXPLAIN:\n{plan_text}"

            # End-to-end create_incident on PostgreSQL creates duplicate link using PostGIS branch
            created = create_incident(
                db=pg_db,
                title="Target Incident",
                category="MEDICAL",
                priority=1,
                severity=8,
                description="Trigger PostGIS dedup",
                source="FIELD",
                actor_id="op:b3",
                organization_id=org_id,
                latitude=12.9716,
                longitude=77.5946,
                client_incident_id=target_id,
            )
            assert created.id == target_id
            link_cnt = pg_db.execute(
                text("SELECT COUNT(*) FROM incident_links WHERE incident_id = :id AND target_incident_id = :t"),
                {"id": target_id, "t": near_id},
            ).scalar()
            assert link_cnt == 1
        finally:
            pg_db.execute(text("DELETE FROM incident_links WHERE incident_id = :t OR target_incident_id = :t OR target_incident_id = :n"), {"t": target_id, "n": near_id})
            pg_db.execute(text("DELETE FROM incident_events WHERE incident_id IN (:t, :n, :f)"), {"t": target_id, "n": near_id, "f": far_id})
            pg_db.execute(text("DELETE FROM outbox_events WHERE aggregate_id = :t"), {"t": target_id})
            pg_db.execute(text("DELETE FROM incidents WHERE organization_id = :o"), {"o": org_id})
            pg_db.commit()
