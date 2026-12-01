"""add PostGIS geography GiST index and geom sync trigger on incidents

Revision ID: f1b3d5e7a9c0
Revises: e8b2c4d6f8a0
Create Date: 2026-12-01 20:10:00.000000

"""
from typing import Sequence, Union

from alembic import op


revision: str = "f1b3d5e7a9c0"
down_revision: Union[str, Sequence[str], None] = "e8b2c4d6f8a0"
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


def upgrade() -> None:
    bind = op.get_bind()
    if bind.dialect.name != "postgresql":
        return

    op.execute("""
        DO $$
        BEGIN
            IF EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'postgis') THEN
                ALTER TABLE incidents ADD COLUMN IF NOT EXISTS geom geometry(Point, 4326);
                UPDATE incidents
                   SET geom = ST_SetSRID(ST_MakePoint(longitude, latitude), 4326)
                 WHERE latitude IS NOT NULL AND longitude IS NOT NULL AND geom IS NULL;

                CREATE INDEX IF NOT EXISTS ix_incidents_spatial_geom
                    ON incidents USING GIST (geom);
                CREATE INDEX IF NOT EXISTS ix_incidents_spatial_geog
                    ON incidents USING GIST ((geom::geography));

                CREATE OR REPLACE FUNCTION sync_incidents_geom() RETURNS trigger AS $fn$
                BEGIN
                    IF NEW.latitude IS NOT NULL AND NEW.longitude IS NOT NULL THEN
                        NEW.geom := ST_SetSRID(ST_MakePoint(NEW.longitude, NEW.latitude), 4326);
                    ELSE
                        NEW.geom := NULL;
                    END IF;
                    RETURN NEW;
                END;
                $fn$ LANGUAGE plpgsql;

                DROP TRIGGER IF EXISTS trg_incidents_sync_geom ON incidents;
                CREATE TRIGGER trg_incidents_sync_geom
                    BEFORE INSERT OR UPDATE OF latitude, longitude ON incidents
                    FOR EACH ROW EXECUTE FUNCTION sync_incidents_geom();
            END IF;
        END $$;
    """)


def downgrade() -> None:
    bind = op.get_bind()
    if bind.dialect.name != "postgresql":
        return

    op.execute("""
        DO $$
        BEGIN
            DROP TRIGGER IF EXISTS trg_incidents_sync_geom ON incidents;
            DROP FUNCTION IF EXISTS sync_incidents_geom();
            DROP INDEX IF EXISTS ix_incidents_spatial_geog;
        END $$;
    """)
