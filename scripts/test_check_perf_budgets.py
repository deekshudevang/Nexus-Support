import json
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_perf_budgets as cpb


class CheckPerfBudgetsTest(unittest.TestCase):
    def setUp(self):
        self.repo_root = Path(__file__).resolve().parent.parent
        self.budgets = cpb.load_budgets(self.repo_root / "perf/budgets.json")

    def test_repo_baseline_profile_and_source_power_caps_pass(self):
        self.assertEqual(
            cpb.check_baseline_profile_rules(
                self.repo_root / "app/src/main/baseline-prof.txt",
                self.budgets,
            ),
            [],
        )
        self.assertEqual(cpb.check_source_power_caps(self.repo_root, self.budgets), [])

    def test_macrobenchmark_json_passes_within_budgets_and_fails_on_regression(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "bench.json"
            p.write_text(
                json.dumps(
                    {
                        "benchmarks": [
                            {
                                "name": "startupColdBaselineProfile",
                                "metrics": {
                                    "timeToInitialDisplayMs": {"median": 620.0, "P90": 890.0},
                                    "frameDurationCpuMs": {"P95": 11.2, "P99": 15.8},
                                    "memoryRssAnonMaxKb": {"median": 120 * 1024},
                                    "memoryHeapSizeMaxKb": {"median": 38 * 1024},
                                },
                            }
                        ]
                    }
                ),
                encoding="utf-8",
            )
            self.assertEqual(cpb.check_macrobenchmark_json(p, self.budgets), [])

            p.write_text(
                json.dumps(
                    {
                        "benchmarks": [
                            {
                                "name": "startupColdBaselineProfile",
                                "metrics": {
                                    "timeToInitialDisplayMs": {"median": 1250.0, "P90": 1600.0},
                                    "frameDurationCpuMs": {"P95": 25.0, "P99": 34.0},
                                    "memoryRssAnonMaxKb": {"median": 210 * 1024},
                                    "memoryHeapSizeMaxKb": {"median": 80 * 1024},
                                },
                            }
                        ]
                    }
                ),
                encoding="utf-8",
            )
            errs = cpb.check_macrobenchmark_json(p, self.budgets)
            self.assertGreaterEqual(len(errs), 5)

    def test_apk_inspector_catches_missing_or_empty_baseline_prof(self):
        with tempfile.TemporaryDirectory() as tmp:
            apk = Path(tmp) / "test.apk"
            with zipfile.ZipFile(apk, "w") as zf:
                zf.writestr("classes.dex", b"dex")
            self.assertTrue(cpb.check_apk_baseline_profile(apk))

            with zipfile.ZipFile(apk, "w") as zf:
                zf.writestr("assets/dexopt/baseline.prof", b"prof-bytes")
            self.assertEqual(cpb.check_apk_baseline_profile(apk), [])


if __name__ == "__main__":
    unittest.main()
