from pathlib import Path
import subprocess

import yaml

REPO_ROOT = Path(__file__).resolve().parents[2]


def test_release_workflow_enforces_signing_tls_pins_aab_and_staged_rollouts() -> None:
    workflow_path = REPO_ROOT / ".github" / "workflows" / "release.yml"
    data = yaml.safe_load(workflow_path.read_text(encoding="utf-8"))

    on_cfg = data.get("on", data.get(True, {}))
    dispatch_inputs = on_cfg["workflow_dispatch"]["inputs"]
    assert set(dispatch_inputs["play_track"]["options"]) == {
        "internal",
        "alpha",
        "beta",
        "production",
    }
    assert "rollout_fraction" in dispatch_inputs

    android_steps = data["jobs"]["android-release"]["steps"]
    combined_run = "\n".join(s.get("run", "") for s in android_steps)
    android_steps_text = str(android_steps)
    assert "ANDROID_KEYSTORE_BASE64" in android_steps_text
    assert "MESHLINK_TLS_PIN_PRIMARY" in android_steps_text
    assert "MESHLINK_TLS_PIN_BACKUP" in android_steps_text
    assert "unconfigured.meshlink.invalid" in combined_run
    assert ":app:bundleRelease" in combined_run
    assert ":app:lintVitalRelease" in combined_run
    assert "inspect_elf_alignment.py" in combined_run

    play_job = data["jobs"]["play-publish"]
    assert play_job["needs"] == "android-release"
    assert "PLAY_SERVICE_ACCOUNT_JSON" in str(play_job["steps"])

    container_steps = data["jobs"]["container-release"]["steps"]
    assert any("cot-bridge" in str(step) for step in container_steps)


def test_gradle_release_guard_blocks_placeholder_pins_unless_overridden() -> None:
    core_data_gradle = (REPO_ROOT / "core" / "data" / "build.gradle.kts").read_text(encoding="utf-8")
    app_gradle = (REPO_ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
    assert "isPlaceholderTlsPin" in core_data_gradle
    assert "allowPlaceholderTlsPins" in core_data_gradle
    assert "bundleRelease" in core_data_gradle
    assert "unconfigured.meshlink.invalid" in core_data_gradle
    assert "MESHLINK_VERSION_NAME" in app_gradle
    assert "MESHLINK_VERSION_CODE" in app_gradle


def test_release_checklist_and_rollback_docs_cover_staged_tracks_and_spki_pin_rotation() -> None:
    checklist = (REPO_ROOT / "docs" / "RELEASE_CHECKLIST.md").read_text(encoding="utf-8")
    rollback = (REPO_ROOT / "docs" / "ROLLBACK_PROCEDURE.md").read_text(encoding="utf-8")

    for term in ("internal", "alpha", "beta", "production", "compute_spki_pin.sh"):
        assert term in checklist, f"Missing '{term}' in docs/RELEASE_CHECKLIST.md"

    for term in ("Halt rollout", "MESHLINK_TLS_PIN_BACKUP", "alembic downgrade", "restore_postgres.sh"):
        assert term in rollback, f"Missing '{term}' in docs/ROLLBACK_PROCEDURE.md"


def test_compute_spki_pin_scripts_exist_and_print_usage() -> None:
    sh_script = REPO_ROOT / "scripts" / "compute_spki_pin.sh"
    ps1_script = REPO_ROOT / "scripts" / "compute_spki_pin.ps1"
    assert b"\r" not in sh_script.read_bytes(), "compute_spki_pin.sh must use LF endings"
    assert ps1_script.exists()
    res = subprocess.run(
        ["bash", "scripts/compute_spki_pin.sh", "--help"],
        cwd=str(REPO_ROOT),
        capture_output=True,
        text=True,
        check=False,
    )
    assert res.returncode == 0
    assert "sha256/<base64>" in res.stdout
