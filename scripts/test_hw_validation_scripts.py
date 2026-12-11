import os
import shutil
import subprocess
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]


class HardwareValidationKitTests(unittest.TestCase):
    def test_capture_scripts_use_lf_and_support_help_and_dry_run(self) -> None:
        sh_path = REPO_ROOT / "scripts" / "hw_validation" / "capture_mesh_logs.sh"
        ps1_path = REPO_ROOT / "scripts" / "hw_validation" / "capture_mesh_logs.ps1"
        self.assertNotIn(b"\r", sh_path.read_bytes(), "capture_mesh_logs.sh must use LF line endings")
        self.assertTrue(ps1_path.exists())

        help_res = subprocess.run(
            ["bash", "scripts/hw_validation/capture_mesh_logs.sh", "--help"],
            cwd=str(REPO_ROOT),
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(help_res.returncode, 0, help_res.stderr)
        self.assertIn("--dry-run", help_res.stdout)

        dry_res = subprocess.run(
            ["bash", "scripts/hw_validation/capture_mesh_logs.sh", "--dry-run", "--label", "smoke"],
            cwd=str(REPO_ROOT),
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(dry_res.returncode, 0, dry_res.stderr)
        self.assertIn("Would capture ADB logs", dry_res.stdout)

    def test_capture_script_fails_cleanly_when_adb_missing(self) -> None:
        bash_bin = shutil.which("bash")
        self.assertIsNotNone(bash_bin)
        env = dict(os.environ)
        env["PATH"] = ""
        res = subprocess.run(
            [str(bash_bin), "scripts/hw_validation/capture_mesh_logs.sh"],
            cwd=str(REPO_ROOT),
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )
        if res.returncode == 0:
            self.fail("Expected failure when adb is unavailable")
        self.assertEqual(res.returncode, 2)

    def test_hardware_checklists_stay_unmarked_for_owner_execution(self) -> None:
        for rel in (
            "docs/testing/MULTI_HOP_CHECKLIST.md",
            "docs/testing/LORA_HARDWARE_CHECKLIST.md",
        ):
            text = (REPO_ROOT / rel).read_text(encoding="utf-8")
            self.assertIn("`NOT RUN`", text, rel)
            self.assertNotIn("VALIDATED", text, rel)
            self.assertNotIn("`PASSED`", text, rel)


if __name__ == "__main__":
    unittest.main()
