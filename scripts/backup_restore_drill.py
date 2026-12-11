"""Executable non-destructive PostgreSQL + PostGIS + Redis backup and restore drill."""

from __future__ import annotations

import argparse
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
from typing import Any, Dict, List, Optional, Tuple
from urllib.parse import unquote, urlparse
import uuid


@dataclass(frozen=True)
class PgTarget:
    mode: str  # "compose" | "tcp" | "docker"
    compose_file: str = "docker-compose.yml"
    service: str = "db"
    container: str = "rescuemesh-postgres"
    host: str = "127.0.0.1"
    port: int = 5432
    user: str = "rescuemesh"
    password: str = ""
    dbname: str = "rescuemesh"

    @classmethod
    def from_database_url(cls, url: str) -> "PgTarget":
        clean_url = url.strip()
        if clean_url.startswith("postgresql+psycopg2://"):
            clean_url = "postgresql://" + clean_url[len("postgresql+psycopg2://"):]
        parsed = urlparse(clean_url)
        if not parsed.scheme.startswith("postgres"):
            raise ValueError(f"Unsupported PostgreSQL URL scheme: {parsed.scheme}")
        return cls(
            mode="tcp",
            host=parsed.hostname or "127.0.0.1",
            port=int(parsed.port or 5432),
            user=unquote(parsed.username or "rescuemesh"),
            password=unquote(parsed.password or ""),
            dbname=parsed.path.lstrip("/") or "rescuemesh",
        )

    def _tcp_env(self) -> Dict[str, str]:
        env = os.environ.copy()
        if self.password:
            env["PGPASSWORD"] = self.password
        return env

    def pg_dump_cmd(self, output_file: Optional[str] = None) -> Tuple[List[str], Dict[str, str]]:
        if self.mode == "compose":
            return (
                [
                    "docker", "compose", "-f", self.compose_file,
                    "exec", "-T", self.service,
                    "pg_dump", "-U", self.user, "-d", self.dbname,
                    "--format=custom", "--no-owner", "--no-acl",
                    "--exclude-schema=tiger", "--exclude-schema=tiger_data", "--exclude-schema=topology",
                    "--extension=postgis",
                ],
                os.environ.copy(),
            )
        if self.mode == "tcp":
            if not output_file:
                raise ValueError("output_file required for tcp pg_dump")
            return (
                [
                    "pg_dump",
                    "-h", self.host,
                    "-p", str(self.port),
                    "-U", self.user,
                    "-d", self.dbname,
                    "--format=custom",
                    "--no-owner",
                    "--no-acl",
                    "--exclude-schema=tiger",
                    "--exclude-schema=tiger_data",
                    "--exclude-schema=topology",
                    "--extension=postgis",
                    "-f", output_file,
                ],
                self._tcp_env(),
            )
        if not output_file:
            raise ValueError("output_file required for docker pg_dump")
        return (
            [
                "docker", "exec", self.container,
                "pg_dump", "-U", self.user, "-d", self.dbname,
                "--format=custom", "--no-owner", "--no-acl",
                "--exclude-schema=tiger", "--exclude-schema=tiger_data", "--exclude-schema=topology",
                "--extension=postgis",
                "-f", output_file,
            ],
            os.environ.copy(),
        )

    def pg_restore_cmd(self, dump_file: Optional[str], target_db: str) -> Tuple[List[str], Dict[str, str]]:
        if self.mode == "compose":
            return (
                [
                    "docker", "compose", "-f", self.compose_file,
                    "exec", "-T", self.service,
                    "pg_restore", "-U", self.user, "-d", target_db,
                    "--no-owner", "--no-acl", "--exit-on-error",
                ],
                os.environ.copy(),
            )
        if self.mode == "tcp":
            if not dump_file:
                raise ValueError("dump_file required for tcp pg_restore")
            return (
                [
                    "pg_restore",
                    "-h", self.host,
                    "-p", str(self.port),
                    "-U", self.user,
                    "-d", target_db,
                    "--no-owner",
                    "--no-acl",
                    "--exit-on-error",
                    dump_file,
                ],
                self._tcp_env(),
            )
        if not dump_file:
            raise ValueError("dump_file required for docker pg_restore")
        return (
            [
                "docker", "exec", self.container,
                "pg_restore", "-U", self.user, "-d", target_db,
                "--no-owner", "--no-acl", "--exit-on-error",
                dump_file,
            ],
            os.environ.copy(),
        )

    def psql_cmd(self, sql: str, *, target_db: Optional[str] = None, tuples_only: bool = False) -> Tuple[List[str], Dict[str, str]]:
        db_name = target_db or self.dbname
        flags = ["-t", "-A"] if tuples_only else ["-v", "ON_ERROR_STOP=1"]
        if self.mode == "compose":
            return (
                [
                    "docker", "compose", "-f", self.compose_file,
                    "exec", "-T", self.service,
                    "psql", "-U", self.user, "-d", db_name,
                    *flags,
                    "-c", sql,
                ],
                os.environ.copy(),
            )
        if self.mode == "tcp":
            return (
                [
                    "psql",
                    "-h", self.host,
                    "-p", str(self.port),
                    "-U", self.user,
                    "-d", db_name,
                    *flags,
                    "-c", sql,
                ],
                self._tcp_env(),
            )
        return (
            [
                "docker", "exec", self.container,
                "psql", "-U", self.user, "-d", db_name,
                *flags,
                "-c", sql,
            ],
            os.environ.copy(),
        )


def verify_sha256_file(dump_path: Path, sha_path: Path) -> str:
    """Compute SHA-256 of dump_path and fail closed if sha_path does not match."""
    if not dump_path.exists():
        raise RuntimeError(f"Dump file does not exist: {dump_path}")
    data = dump_path.read_bytes()
    if not data:
        raise RuntimeError(f"Backup archive is empty: {dump_path}")
    actual = hashlib.sha256(data).hexdigest()
    expected_line = sha_path.read_text(encoding="utf-8").strip().split()
    expected = expected_line[0].lower() if expected_line else ""
    if actual.lower() != expected:
        raise RuntimeError(f"SHA-256 mismatch for {dump_path.name}: expected={expected} actual={actual}")
    return actual


def _connect_redis(redis_url: str):
    import redis

    return redis.Redis.from_url(redis_url, decode_responses=True, socket_connect_timeout=2.0, socket_timeout=2.0)


def _verify_redis_roundtrip(redis_url: str) -> bool:
    client = _connect_redis(redis_url)
    if not client.ping():
        raise RuntimeError(f"Redis ping failed at {redis_url}")
    canary_key = f"meshlink:dr_drill:{uuid.uuid4().hex[:12]}"
    client.set(canary_key, "dr_ok", ex=60)
    val = client.get(canary_key)
    client.delete(canary_key)
    if val != "dr_ok":
        raise RuntimeError("Redis canary read/write verification failed")
    return True


def _run_psql(target: PgTarget, sql: str, *, target_db: Optional[str] = None, tuples_only: bool = False, check: bool = True) -> str:
    cmd, env = target.psql_cmd(sql, target_db=target_db, tuples_only=tuples_only)
    res = subprocess.run(cmd, check=check, capture_output=True, text=True, env=env)
    return (res.stdout or "").strip()


def execute_drill(
    target: PgTarget,
    *,
    redis_url: str = "",
    seed_canary: bool = False,
) -> Dict[str, Any]:
    drill_db = f"{target.dbname}_restore_drill"
    canary_id = f"inc_dr_canary_{uuid.uuid4().hex[:10]}"
    now_sec = int(time.time())
    started = time.perf_counter()

    redis_verified = _verify_redis_roundtrip(redis_url) if redis_url else False

    with tempfile.TemporaryDirectory() as tmp:
        tmp_dir = Path(tmp)
        local_dump = tmp_dir / "phase5_drill.dump"
        local_sha = tmp_dir / "phase5_drill.dump.sha256"
        dump_arg = str(local_dump) if target.mode == "tcp" else "/tmp/phase5_drill.dump"

        try:
            if seed_canary:
                _run_psql(
                    target,
                    (
                        "INSERT INTO incidents (id, title, description, category, priority, severity, status, "
                        "organization_id, source, latitude, longitude, version, created_at, updated_at) "
                        f"VALUES ('{canary_id}', 'CI Drill Canary', 'Automated Phase 5 DR drill canary', "
                        "'RESCUE', 1, 5, 'REPORTED', 'org-default', 'MESH_SOS', 12.9716, 77.5946, 1, "
                        f"{now_sec}, {now_sec}) ON CONFLICT (id) DO NOTHING;"
                    ),
                )

            dump_cmd, dump_env = target.pg_dump_cmd(None if target.mode == "compose" else dump_arg)
            if target.mode == "compose":
                res = subprocess.run(dump_cmd, check=True, env=dump_env, capture_output=True)
                local_dump.write_bytes(res.stdout or b"")
            else:
                subprocess.run(dump_cmd, check=True, env=dump_env)

            if target.mode == "docker":
                subprocess.run(["docker", "cp", f"{target.container}:{dump_arg}", str(local_dump)], check=True)

            data = local_dump.read_bytes()
            if not data:
                raise RuntimeError("pg_dump produced empty archive")
            sha = hashlib.sha256(data).hexdigest()
            local_sha.write_text(f"{sha}  {local_dump.name}\n", encoding="utf-8")
            verify_sha256_file(local_dump, local_sha)

            _run_psql(target, f"DROP DATABASE IF EXISTS {drill_db} WITH (FORCE);")
            _run_psql(target, f"CREATE DATABASE {drill_db};")
            _run_psql(target, "CREATE EXTENSION IF NOT EXISTS postgis;", target_db=drill_db)

            restore_cmd, restore_env = target.pg_restore_cmd(None if target.mode == "compose" else dump_arg, drill_db)
            if target.mode == "compose":
                subprocess.run(restore_cmd, check=True, env=restore_env, input=data)
            else:
                subprocess.run(restore_cmd, check=True, env=restore_env)

            postgis_ver = _run_psql(target, "SELECT PostGIS_Version();", target_db=drill_db, tuples_only=True)
            table_count = int(_run_psql(target, "SELECT COUNT(*) FROM pg_tables WHERE schemaname='public';", target_db=drill_db, tuples_only=True) or "0")
            alembic_rev = _run_psql(target, "SELECT version_num FROM alembic_version LIMIT 1;", target_db=drill_db, tuples_only=True)

            canary_verified = False
            if seed_canary:
                restored_count = int(_run_psql(target, f"SELECT COUNT(*) FROM incidents WHERE id='{canary_id}';", target_db=drill_db, tuples_only=True) or "0")
                spatial_count = int(_run_psql(
                    target,
                    (
                        "SELECT COUNT(*) FROM incidents "
                        f"WHERE id='{canary_id}' AND geom IS NOT NULL "
                        "AND ST_DWithin(geom::geography, ST_SetSRID(ST_MakePoint(77.5946, 12.9716), 4326)::geography, 100);"
                    ),
                    target_db=drill_db,
                    tuples_only=True,
                ) or "0")
                if restored_count != 1 or spatial_count != 1:
                    raise RuntimeError(f"Canary PostGIS verification failed: restored={restored_count} spatial={spatial_count}")
                canary_verified = True

            elapsed_ms = round((time.perf_counter() - started) * 1000.0, 2)
            return {
                "status": "DRILL_OK",
                "mode": target.mode,
                "dump_bytes": len(data),
                "sha256": sha,
                "public_tables": table_count,
                "alembic_rev": alembic_rev,
                "postgis_version": postgis_ver,
                "redis_verified": redis_verified,
                "canary_verified": canary_verified,
                "elapsed_ms": elapsed_ms,
            }
        finally:
            if seed_canary:
                try:
                    _run_psql(target, f"DELETE FROM incidents WHERE id='{canary_id}';", check=False)
                except Exception:
                    pass
            try:
                _run_psql(target, f"DROP DATABASE IF EXISTS {drill_db} WITH (FORCE);", check=False)
            except Exception:
                pass
            if target.mode == "docker":
                subprocess.run(["docker", "exec", target.container, "rm", "-f", dump_arg], check=False)


def run_drill(container: str = "rescuemesh-postgres", pg_user: str = "rescuemesh", pg_db: str = "rescuemesh") -> Dict[str, Any]:
    target = PgTarget(mode="docker", container=container, user=pg_user, dbname=pg_db)
    return execute_drill(target)


def main() -> int:
    parser = argparse.ArgumentParser(description="Nexus Support Postgres+PostGIS+Redis DR Drill")
    parser.add_argument("--compose-file", default=os.getenv("COMPOSE_FILE", "").strip(), help="Compose file to run pg_dump/pg_restore inside Postgres service via docker compose exec -T")
    parser.add_argument("--pg-service", default=os.getenv("POSTGRES_SERVICE", "db"), help="Postgres service name when --compose-file is set")
    parser.add_argument("--database-url", default=os.getenv("DATABASE_URL", "").strip(), help="Direct PostgreSQL connection URL (TCP mode)")
    parser.add_argument("--redis-url", default=os.getenv("TEST_REDIS_URL") or os.getenv("REDIS_URL", ""), help="Redis URL to verify ping + roundtrip")
    parser.add_argument("--container", default=os.getenv("POSTGRES_CONTAINER", "rescuemesh-postgres"), help="Docker container name when --database-url/--compose-file omitted")
    parser.add_argument("--pg-user", default=os.getenv("POSTGRES_USER", "rescuemesh"))
    parser.add_argument("--pg-db", default=os.getenv("POSTGRES_DB", "rescuemesh"))
    parser.add_argument("--seed-canary", action="store_true", help="Insert and verify a spatial PostGIS incident canary across dump/restore")
    args = parser.parse_args()

    if args.compose_file:
        target = PgTarget(
            mode="compose",
            compose_file=args.compose_file,
            service=args.pg_service,
            user=args.pg_user,
            dbname=args.pg_db,
        )
    elif args.database_url:
        target = PgTarget.from_database_url(args.database_url)
    else:
        target = PgTarget(mode="docker", container=args.container, user=args.pg_user, dbname=args.pg_db)

    summary = execute_drill(target=target, redis_url=args.redis_url.strip(), seed_canary=args.seed_canary)
    print(json.dumps(summary))
    return 0


if __name__ == "__main__":
    sys.exit(main())
