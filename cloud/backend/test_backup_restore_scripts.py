"""Tests for Phase 5.2 backup/restore scripts, DR drill orchestration, and CI container enforcement."""

import hashlib
import importlib.util
from pathlib import Path
import sys
from types import SimpleNamespace
import pytest

REPO_ROOT = Path(__file__).resolve().parents[2]
DRILL_PATH = REPO_ROOT / "scripts" / "backup_restore_drill.py"
BACKUP_SH = REPO_ROOT / "scripts" / "backup_postgres.sh"
RESTORE_SH = REPO_ROOT / "scripts" / "restore_postgres.sh"
CI_YML = REPO_ROOT / ".github" / "workflows" / "ci.yml"


def _load_drill_module():
    spec = importlib.util.spec_from_file_location("backup_restore_drill", DRILL_PATH)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    sys.modules["backup_restore_drill"] = module
    spec.loader.exec_module(module)
    return module


def test_drill_module_builds_tcp_and_docker_commands():
    drill = _load_drill_module()

    tcp_target = drill.PgTarget.from_database_url(
        "postgresql+psycopg2://alice:s3cr3t@127.0.0.1:5433/rescuemesh"
    )
    assert tcp_target.mode == "tcp"
    assert tcp_target.host == "127.0.0.1"
    assert tcp_target.port == 5433
    assert tcp_target.user == "alice"
    assert tcp_target.dbname == "rescuemesh"

    cmd, env = tcp_target.pg_dump_cmd(output_file="/tmp/out.dump")
    assert cmd[:4] == ["pg_dump", "-h", "127.0.0.1", "-p"]
    assert "5433" in cmd
    assert env["PGPASSWORD"] == "s3cr3t"

    docker_target = drill.PgTarget(mode="docker", container="rescuemesh-postgres", user="rescuemesh", dbname="rescuemesh")
    d_cmd, _ = docker_target.pg_dump_cmd(output_file="/tmp/out.dump")
    assert d_cmd[:3] == ["docker", "exec", "rescuemesh-postgres"]


def test_drill_checksum_verification_detects_tampering(tmp_path):
    drill = _load_drill_module()
    dump = tmp_path / "sample.dump"
    dump.write_bytes(b"PGDMP_HEADER_SAMPLE")
    sha_file = tmp_path / "sample.dump.sha256"
    digest = hashlib.sha256(b"PGDMP_HEADER_SAMPLE").hexdigest()
    sha_file.write_text(f"{digest}  sample.dump\n", encoding="utf-8")

    assert drill.verify_sha256_file(dump, sha_file) == digest

    dump.write_bytes(b"TAMPERED_BYTES")
    with pytest.raises(RuntimeError, match="SHA-256 mismatch"):
        drill.verify_sha256_file(dump, sha_file)


def test_shell_backup_and_restore_scripts_support_tcp_and_docker_modes():
    backup_text = BACKUP_SH.read_text(encoding="utf-8")
    restore_text = RESTORE_SH.read_text(encoding="utf-8")

    for snippet in (
        "DATABASE_URL",
        "POSTGRES_HOST",
        "pg_dump",
        "--exclude-schema=tiger",
        "--extension=postgis",
        "sha256sum",
    ):
        assert snippet in backup_text, f"backup_postgres.sh missing '{snippet}'"

    for snippet in ("DATABASE_URL", "POSTGRES_HOST", "pg_restore", "CREATE EXTENSION IF NOT EXISTS postgis", "sha256sum -c"):
        assert snippet in restore_text, f"restore_postgres.sh missing '{snippet}'"


def test_ci_workflow_runs_b1_b3_b5_and_live_backup_restore_drill():
    ci_text = CI_YML.read_text(encoding="utf-8")

    for required in (
        "postgis/postgis:16-3.4-alpine",
        "redis:7.4-alpine",
        "test_b1_redis_multiworker",
        "test_b3_postgis_spatial",
        "test_b5_migrations",
        "postgresql-client-16",
        "scripts/backup_postgres.sh",
        "scripts/restore_postgres.sh",
        "scripts/backup_restore_drill.py",
        "--seed-canary",
    ):
        assert required in ci_text, f"CI workflow missing Phase 5.2 requirement '{required}'"


def test_drill_tcp_flow_with_mocked_subprocess_and_redis(monkeypatch, tmp_path):
    drill = _load_drill_module()
    calls = []

    def fake_run(cmd, check=True, capture_output=False, text=False, env=None, input=None):
        calls.append(cmd)
        if cmd[0] == "pg_dump":
            out_idx = cmd.index("-f") + 1
            Path(cmd[out_idx]).write_bytes(b"PGDMP_MOCK_ARCHIVE")
            return SimpleNamespace(returncode=0, stdout="", stderr="")
        if cmd[0] == "psql":
            sql = cmd[-1]
            if "SELECT COUNT(*) FROM pg_tables" in sql:
                return SimpleNamespace(returncode=0, stdout="14\n", stderr="")
            if "SELECT version_num FROM alembic_version" in sql:
                return SimpleNamespace(returncode=0, stdout="h3d5e7f9a1b3\n", stderr="")
            if "SELECT PostGIS_Version()" in sql:
                return SimpleNamespace(returncode=0, stdout="3.4 USE_GEOS=1\n", stderr="")
            if "SELECT COUNT(*) FROM incidents" in sql:
                return SimpleNamespace(returncode=0, stdout="1\n", stderr="")
            if "ST_DWithin" in sql:
                return SimpleNamespace(returncode=0, stdout="1\n", stderr="")
        return SimpleNamespace(returncode=0, stdout="", stderr="")

    class _FakeRedis:
        def __init__(self):
            self.kv = {}

        def set(self, k, v, ex=None):
            self.kv[k] = v
            return True

        def get(self, k):
            return self.kv.get(k)

        def delete(self, k):
            self.kv.pop(k, None)

        def ping(self):
            return True

    fake_redis_client = _FakeRedis()
    monkeypatch.setattr(drill.subprocess, "run", fake_run)
    monkeypatch.setattr(drill, "_connect_redis", lambda _url: fake_redis_client)

    target = drill.PgTarget.from_database_url("postgresql://rescuemesh:pw@127.0.0.1:5432/rescuemesh")
    summary = drill.execute_drill(target=target, redis_url="redis://127.0.0.1:6379/15", seed_canary=True)

    assert summary["mode"] == "tcp"
    assert summary["public_tables"] == 14
    assert summary["alembic_rev"] == "h3d5e7f9a1b3"
    assert summary["redis_verified"] is True
    assert summary["canary_verified"] is True
    assert any(c[0] == "pg_restore" for c in calls)
