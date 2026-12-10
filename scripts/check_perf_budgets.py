#!/usr/bin/env python3
"""
Validates Nexus Support Android performance budgets, ART Baseline Profile packaging,
battery/wake-lock source caps, and optional AndroidX Macrobenchmark JSON metrics.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
import zipfile
from pathlib import Path


def load_budgets(path: Path) -> dict:
    with path.open("r", encoding="utf-8") as f:
        return json.load(f)


def check_baseline_profile_rules(profile_path: Path, budgets: dict) -> list[str]:
    errors: list[str] = []
    if not profile_path.exists():
        return [f"Missing baseline profile rules file: {profile_path}"]

    text = profile_path.read_text(encoding="utf-8")
    non_empty_rules = [
        line.strip()
        for line in text.splitlines()
        if line.strip() and not line.strip().startswith("#")
    ]
    if len(non_empty_rules) < 10:
        errors.append(
            f"Baseline profile too sparse ({len(non_empty_rules)} rules; expected >= 10)"
        )

    valid_prefix = ("H", "S", "P", "L")
    for idx, line in enumerate(non_empty_rules, 1):
        if not line.startswith(valid_prefix) or ";" not in line:
            errors.append(f"Invalid HRF baseline rule on non-comment line {idx}: {line}")

    for required in budgets.get("required_baseline_profile_symbols", []):
        if required not in text:
            errors.append(f"Missing critical hot-path symbol in baseline-prof.txt: {required}")
    return errors


def check_apk_baseline_profile(apk_path: Path) -> list[str]:
    if not apk_path.exists():
        return [f"APK not found for baseline profile inspection: {apk_path}"]
    try:
        with zipfile.ZipFile(apk_path, "r") as zf:
            names = set(zf.namelist())
            if "assets/dexopt/baseline.prof" not in names:
                return [
                    f"APK missing compiled ART baseline profile 'assets/dexopt/baseline.prof': {apk_path}"
                ]
            info = zf.getinfo("assets/dexopt/baseline.prof")
            if info.file_size <= 0:
                return [f"Compiled ART baseline profile in {apk_path} is empty (0 bytes)"]
    except zipfile.BadZipFile as exc:
        return [f"Corrupt APK zip archive {apk_path}: {exc}"]
    return []


def check_source_power_caps(repo_root: Path, budgets: dict) -> list[str]:
    errors: list[str] = []
    nearby_service = repo_root / "app/src/main/java/com/meshlink/app/service/NearbyService.kt"
    if not nearby_service.exists():
        return [f"Missing NearbyService.kt: {nearby_service}"]
    ns_text = nearby_service.read_text(encoding="utf-8")
    wl_match = re.search(
        r"WAKELOCK_TIMEOUT_MS\s*=\s*([0-9_]+)\s*\*\s*([0-9_]+)\s*\*\s*([0-9_]+)L?",
        ns_text,
    )
    if wl_match:
        wl_ms = (
            int(wl_match.group(1).replace("_", ""))
            * int(wl_match.group(2).replace("_", ""))
            * int(wl_match.group(3).replace("_", ""))
        )
    else:
        single_match = re.search(r"WAKELOCK_TIMEOUT_MS\s*=\s*([0-9_]+)L?", ns_text)
        if not single_match:
            errors.append("Could not parse WAKELOCK_TIMEOUT_MS in NearbyService.kt")
            wl_ms = None
        else:
            wl_ms = int(single_match.group(1).replace("_", ""))
    max_wl = int(budgets["wakelock_timeout_ms_max"])
    if wl_ms is not None and (wl_ms <= 0 or wl_ms > max_wl):
        errors.append(
            f"WakeLock timeout regression: {wl_ms}ms exceeds max budget {max_wl}ms"
        )

    battery_monitor = repo_root / "core/mesh/src/main/java/com/meshlink/app/mesh/battery/BatteryMonitor.kt"
    if not battery_monitor.exists():
        return errors + [f"Missing BatteryMonitor.kt: {battery_monitor}"]
    bm_text = battery_monitor.read_text(encoding="utf-8")
    crit_match = re.search(r"CRITICAL_SOS_ONLY_BATTERY_PCT\s*=\s*([0-9]+)", bm_text)
    if not crit_match:
        errors.append("Missing CRITICAL_SOS_ONLY_BATTERY_PCT in BatteryMonitor.kt")
    else:
        crit_pct = int(crit_match.group(1))
        min_crit = int(budgets["critical_sos_only_battery_pct_min"])
        if crit_pct < min_crit:
            errors.append(
                f"Low-battery SOS-Only threshold {crit_pct}% below minimum floor {min_crit}%"
            )
    return errors


def check_macrobenchmark_json(benchmark_json_path: Path, budgets: dict) -> list[str]:
    if not benchmark_json_path.exists():
        return [f"Benchmark JSON file not found: {benchmark_json_path}"]
    data = json.loads(benchmark_json_path.read_text(encoding="utf-8"))
    benchmarks = data.get("benchmarks", [])
    if not benchmarks:
        return [f"No benchmark entries found in {benchmark_json_path}"]

    errors: list[str] = []
    for entry in benchmarks:
        name = entry.get("name", "<unknown>")
        metrics = entry.get("metrics", {})

        startup = metrics.get("timeToInitialDisplayMs")
        if startup:
            med = float(startup.get("median", 0.0))
            p90 = float(startup.get("P90", startup.get("maximum", med)))
            if med > budgets["startup_cold_median_ms_max"]:
                errors.append(
                    f"{name}: startup median {med:.1f}ms > budget {budgets['startup_cold_median_ms_max']:.1f}ms"
                )
            if p90 > budgets["startup_cold_p90_ms_max"]:
                errors.append(
                    f"{name}: startup P90 {p90:.1f}ms > budget {budgets['startup_cold_p90_ms_max']:.1f}ms"
                )

        frame = metrics.get("frameDurationCpuMs")
        if frame:
            p95 = float(frame.get("P95", 0.0))
            p99 = float(frame.get("P99", p95))
            if p95 > budgets["frame_duration_p95_ms_max"]:
                errors.append(
                    f"{name}: frameDurationCpuMs P95 {p95:.2f}ms > budget {budgets['frame_duration_p95_ms_max']:.2f}ms"
                )
            if p99 > budgets["frame_duration_p99_ms_max"]:
                errors.append(
                    f"{name}: frameDurationCpuMs P99 {p99:.2f}ms > budget {budgets['frame_duration_p99_ms_max']:.2f}ms"
                )

        rss_kb = metrics.get("memoryRssAnonMaxKb") or metrics.get("memoryRssMaxKb")
        if rss_kb:
            rss_mb = float(rss_kb.get("median", rss_kb.get("maximum", 0.0))) / 1024.0
            if rss_mb > budgets["memory_rss_max_mb"]:
                errors.append(
                    f"{name}: RSS {rss_mb:.1f}MB > budget {budgets['memory_rss_max_mb']:.1f}MB"
                )

        heap_kb = metrics.get("memoryHeapSizeMaxKb")
        if heap_kb:
            heap_mb = float(heap_kb.get("median", heap_kb.get("maximum", 0.0))) / 1024.0
            if heap_mb > budgets["memory_java_heap_max_mb"]:
                errors.append(
                    f"{name}: Java Heap {heap_mb:.1f}MB > budget {budgets['memory_java_heap_max_mb']:.1f}MB"
                )
    return errors


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify Nexus Support Android performance budgets.")
    parser.add_argument("--repo-root", type=Path, default=Path(__file__).resolve().parent.parent)
    parser.add_argument("--budgets", type=Path, default=None)
    parser.add_argument("--verify-config", action="store_true")
    parser.add_argument("--apk", type=Path, default=None)
    parser.add_argument("--benchmark-json", type=Path, default=None)
    args = parser.parse_args()

    budgets_path = args.budgets or (args.repo_root / "perf/budgets.json")
    budgets = load_budgets(budgets_path)
    errors: list[str] = []

    if args.verify_config:
        errors.extend(
            check_baseline_profile_rules(args.repo_root / "app/src/main/baseline-prof.txt", budgets)
        )
        errors.extend(check_source_power_caps(args.repo_root, budgets))
    if args.apk is not None:
        errors.extend(check_apk_baseline_profile(args.apk))
    if args.benchmark_json is not None:
        errors.extend(check_macrobenchmark_json(args.benchmark_json, budgets))

    if errors:
        print("PERF BUDGET CHECK FAILED:", file=sys.stderr)
        for err in errors:
            print(f" - {err}", file=sys.stderr)
        return 1

    print("PERF BUDGET CHECK PASSED.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
