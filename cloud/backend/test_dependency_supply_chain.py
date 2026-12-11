"""Policy & structural verification tests for backend dependency pinning, image hygiene, SBOMs, and release provenance (Task 1.3)."""

from pathlib import Path
import re

REPO_ROOT = Path(__file__).resolve().parents[2]
BACKEND_DIR = REPO_ROOT / "cloud" / "backend"


def _parse_hashed_lockfile(path: Path) -> list[tuple[str, list[str]]]:
    """Parse continuation-joined requirements lines into (requirement_spec, [sha256_hashes])."""
    joined_lines: list[str] = []
    buf = ""
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or line.startswith("-r "):
            if buf:
                joined_lines.append(buf)
                buf = ""
            continue
        if line.endswith("\\"):
            buf = (buf + " " + line[:-1]).strip()
        else:
            buf = (buf + " " + line).strip()
            joined_lines.append(buf)
            buf = ""
    if buf:
        joined_lines.append(buf)

    entries: list[tuple[str, list[str]]] = []
    for item in joined_lines:
        parts = item.split("--hash=sha256:")
        spec = parts[0].strip()
        hashes = [h.strip() for h in parts[1:] if h.strip()]
        entries.append((spec, hashes))
    return entries


def test_runtime_requirements_and_lockfile_exclude_test_tooling():
    req_txt = (BACKEND_DIR / "requirements.txt").read_text(encoding="utf-8").lower()
    req_lock_entries = _parse_hashed_lockfile(BACKEND_DIR / "requirements.lock")
    lock_pkg_names = {
        spec.split("==")[0].split(";")[0].strip().lower()
        for spec, _ in req_lock_entries
    }

    forbidden = {"pytest", "pytest-asyncio", "pluggy", "iniconfig", "pygments", "playwright", "ruff", "mypy"}
    for pkg in forbidden:
        assert not re.search(rf"(?m)^{re.escape(pkg)}(?:[><=!~;\s]|$)", req_txt), (
            f"Test/dev package '{pkg}' must not appear in runtime requirements.txt"
        )
        assert pkg not in lock_pkg_names, (
            f"Test/dev package '{pkg}' must not appear in runtime requirements.lock"
        )


def test_dev_requirements_split_and_all_lockfile_entries_require_hashes():
    dev_txt = (BACKEND_DIR / "requirements-dev.txt").read_text(encoding="utf-8")
    assert "-r requirements.txt" in dev_txt
    assert "pytest" in dev_txt
    assert "pytest-asyncio" in dev_txt

    dev_lock_path = BACKEND_DIR / "requirements-dev.lock"
    dev_lock_raw = dev_lock_path.read_text(encoding="utf-8")
    assert "-r requirements.lock" in dev_lock_raw

    for lock_path in (BACKEND_DIR / "requirements.lock", dev_lock_path):
        entries = _parse_hashed_lockfile(lock_path)
        assert entries, f"{lock_path.name} must not be empty"
        for spec, hashes in entries:
            assert "==" in spec, f"Unpinned version in {lock_path.name}: {spec}"
            assert hashes, f"Missing --hash=sha256:... for {spec} in {lock_path.name}"
            for h in hashes:
                assert re.fullmatch(r"[0-9a-f]{64}", h), f"Invalid sha256 digest '{h}' for {spec}"


def test_dockerfile_uses_runtime_lockfile_with_require_hashes_and_no_pytest():
    dockerfile = (BACKEND_DIR / "Dockerfile").read_text(encoding="utf-8")
    assert "requirements.lock" in dockerfile
    assert "requirements-dev" not in dockerfile
    assert "--require-hashes" in dockerfile
    assert "pytest" not in dockerfile.lower()


def test_ci_and_release_workflows_enforce_audit_cyclonedx_sbom_and_provenance():
    ci_text = (REPO_ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")
    assert "pip install --require-hashes -r cloud/backend/requirements-dev.lock" in ci_text
    assert "pip-audit --require-hashes --disable-pip -r cloud/backend/requirements.lock" in ci_text
    assert "npm audit --audit-level=high" in ci_text
    assert "cyclonedx-json" in ci_text
    assert "ruff check cloud/backend cloud/cot-bridge" in ci_text
    assert "mypy cloud/backend/main.py cloud/backend/app cloud/cot-bridge" in ci_text
    assert "--sbom-format=cyclonedx" in ci_text

    release_text = (REPO_ROOT / ".github" / "workflows" / "release.yml").read_text(encoding="utf-8")
    assert "id-token: write" in release_text
    assert "attestations: write" in release_text
    assert "actions/attest-build-provenance@v2" in release_text
    assert "sbom: true" in release_text
