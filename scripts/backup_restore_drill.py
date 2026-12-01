"""Executable non-destructive PostgreSQL backup and restore drill against live Docker Postgres."""

import hashlib
import subprocess
import sys
import tempfile
from pathlib import Path


def run_drill(container: str = "rescuemesh-postgres", pg_user: str = "rescuemesh", pg_db: str = "rescuemesh") -> None:
    drill_db = f"{pg_db}_restore_drill"
    remote_dump = "/tmp/c4_drill.dump"

    with tempfile.TemporaryDirectory() as tmp:
        local_dump = Path(tmp) / "c4_drill.dump"
        try:
            subprocess.run(
                [
                    "docker", "exec", container,
                    "pg_dump", "-U", pg_user, "-d", pg_db,
                    "--format=custom", "--no-owner", "--no-acl",
                    "-f", remote_dump,
                ],
                check=True,
            )
            subprocess.run(["docker", "cp", f"{container}:{remote_dump}", str(local_dump)], check=True)
            data = local_dump.read_bytes()
            if not data:
                raise RuntimeError("pg_dump produced empty archive")
            sha = hashlib.sha256(data).hexdigest()

            for sql in (
                f"DROP DATABASE IF EXISTS {drill_db} WITH (FORCE);",
                f"CREATE DATABASE {drill_db};",
            ):
                subprocess.run(
                    ["docker", "exec", container, "psql", "-U", pg_user, "-d", pg_db, "-v", "ON_ERROR_STOP=1", "-c", sql],
                    check=True,
                )

            subprocess.run(
                ["docker", "exec", container, "psql", "-U", pg_user, "-d", drill_db, "-v", "ON_ERROR_STOP=1", "-c", "CREATE EXTENSION IF NOT EXISTS postgis;"],
                check=True,
            )
            subprocess.run(
                [
                    "docker", "exec", container,
                    "pg_restore", "-U", pg_user, "-d", drill_db,
                    "--no-owner", "--no-acl", "--exit-on-error",
                    remote_dump,
                ],
                check=True,
            )
            table_res = subprocess.run(
                [
                    "docker", "exec", container,
                    "psql", "-U", pg_user, "-d", drill_db,
                    "-t", "-A", "-c",
                    "SELECT COUNT(*) FROM pg_tables WHERE schemaname='public';",
                ],
                check=True,
                capture_output=True,
                text=True,
            )
            alembic_res = subprocess.run(
                [
                    "docker", "exec", container,
                    "psql", "-U", pg_user, "-d", drill_db,
                    "-t", "-A", "-c",
                    "SELECT version_num FROM alembic_version LIMIT 1;",
                ],
                check=True,
                capture_output=True,
                text=True,
            )
            print(
                f"DRILL_OK dump_bytes={len(data)} sha256={sha} "
                f"public_tables={table_res.stdout.strip()} alembic_rev={alembic_res.stdout.strip()}"
            )
        finally:
            subprocess.run(
                ["docker", "exec", container, "psql", "-U", pg_user, "-d", pg_db, "-c", f"DROP DATABASE IF EXISTS {drill_db} WITH (FORCE);"],
                check=False,
            )
            subprocess.run(["docker", "exec", container, "rm", "-f", remote_dump], check=False)


if __name__ == "__main__":
    run_drill()
    sys.exit(0)
