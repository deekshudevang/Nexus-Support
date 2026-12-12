# PERFORMANCE_BUDGETS.md — Android Startup, Frame, Memory & Battery Budgets

This document defines hard release/CI budgets for **Nexus Support** (`com.nexussupport.app`) alongside Baseline Profile packaging and `:benchmark` Macrobenchmark enforcement.

## 1. Budget Contract (`perf/budgets.json`)

| Metric | Budget Ceiling | Enforcement Mechanism |
|---|---|---|
| Cold Startup Median (`timeToInitialDisplayMs`) | `<= 900 ms` (`P90 <= 1300 ms`) | `:benchmark:StartupAndSosBenchmark` + `scripts/check_perf_budgets.py` |
| Frame Duration (`frameDurationCpuMs`) | `P95 <= 16.6 ms` (`P99 <= 24.0 ms`) | `:benchmark:StartupAndSosBenchmark` + `scripts/check_perf_budgets.py` |
| Peak Process RSS / Java Heap | `RSS <= 160 MB`, `Heap <= 64 MB` | `:benchmark:StartupAndSosBenchmark` (`MemoryUsageMetric`) |
| WakeLock Hold Cap (`NearbyService`) | `<= 600,000 ms` (`10 min`) | Verified on source constant in CI (`check_perf_budgets.py --verify-config`) |
| Auto `SOS_ONLY` Critical Battery Floor | `>= 15%` discharging | `BatteryMonitor.CRITICAL_SOS_ONLY_BATTERY_PCT` + unit tests + CI check |
| ART Baseline Profile Packaging | Compiled non-empty `assets/dexopt/baseline.prof` | `app/src/main/baseline-prof.txt` + `profileinstaller:1.4.1` + CI APK check |

## 2. CI vs On-Device Macrobenchmark Execution

- **Headless CI Gate (Verified every PR in `.github/workflows/ci.yml`):**
  1. Compiles `:benchmark:compileBenchmarkKotlin`.
  2. Verifies `assets/dexopt/baseline.prof` is compiled and packaged inside `app/build/outputs/apk/staging/app-staging.apk`.
  3. Runs `python3 scripts/check_perf_budgets.py --verify-config --apk app/build/outputs/apk/staging/app-staging.apk` and `python3 -m unittest scripts/test_check_perf_budgets.py`.
- **On-Device / Emulator Capture (Hardware / KVM Environment — L4):**
  ```bash
  ./gradlew :benchmark:connectedBenchmarkAndroidTest
  python3 scripts/check_perf_budgets.py --verify-config \
    --benchmark-json benchmark/build/outputs/connected_android_test_additional_output/benchmark/connected/*/com.meshlink.benchmark-benchmarkData.json
  ```
- *Honest Boundary:* Because headless CI runners and hosts without an attached device lack Android hardware GPU/ART execution, actual device startup/frame/battery micro-timings are **NOT RUN** on CI without hardware and must be captured using `:benchmark` before Phase 9 final sign-off.
