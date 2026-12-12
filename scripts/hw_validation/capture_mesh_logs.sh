#!/usr/bin/env bash
set -euo pipefail

LABEL="hw-run"
DURATION_SEC=120
SERIALS_ARG=""
DRY_RUN=0
OUT_BASE="docs/evidence/hw_runs"
PKG="com.nexussupport.app"

usage() {
  cat <<'EOF'
Usage:
  scripts/hw_validation/capture_mesh_logs.sh [options]

Options:
  --label <name>       Run label prefix (default: hw-run)
  --duration <sec>     Logcat capture window in seconds (default: 120)
  --serials <a,b,...>  Comma-separated ADB serials (default: auto-detect via adb devices)
  --package <pkg>      Android package name for meminfo/dumpsys (default: com.nexussupport.app)
  --out-dir <path>     Base directory for captured evidence (default: docs/evidence/hw_runs)
  --dry-run            Validate arguments and print capture plan without requiring adb devices
  -h, --help           Show this help text
EOF
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    -h|--help)
      usage
      exit 0
      ;;
    --label)
      LABEL="${2:-}"
      shift 2
      ;;
    --duration)
      DURATION_SEC="${2:-}"
      shift 2
      ;;
    --serials)
      SERIALS_ARG="${2:-}"
      shift 2
      ;;
    --package)
      PKG="${2:-}"
      shift 2
      ;;
    --out-dir)
      OUT_BASE="${2:-}"
      shift 2
      ;;
    --dry-run)
      DRY_RUN=1
      shift
      ;;
    *)
      echo "ERROR: Unknown option: $1" >&2
      usage >&2
      exit 1
      ;;
  esac
done

TS="$(date -u +%Y%m%dT%H%M%SZ)"
RUN_DIR="${OUT_BASE}/${TS}_${LABEL}"

if [ "$DRY_RUN" -eq 1 ]; then
  echo "[dry-run] Would capture ADB logs into: $RUN_DIR"
  echo "[dry-run] Duration=${DURATION_SEC}s Package=${PKG} Serials=${SERIALS_ARG:-auto-detect}"
  exit 0
fi

if ! command -v adb >/dev/null 2>&1; then
  echo "ERROR: 'adb' not found on PATH. Install Android platform-tools and enable USB Debugging on devices." >&2
  exit 2
fi

SERIALS=()
if [ -n "$SERIALS_ARG" ]; then
  IFS=',' read -r -a SERIALS <<< "$SERIALS_ARG"
else
  while IFS= read -r line; do
    dev="$(echo "$line" | awk '{print $1}')"
    state="$(echo "$line" | awk '{print $2}')"
    if [ "$state" = "device" ] && [ -n "$dev" ]; then
      SERIALS+=("$dev")
    fi
  done < <(adb devices | tail -n +2)
fi

if [ "${#SERIALS[@]}" -eq 0 ]; then
  echo "ERROR: 0 authorized ADB devices detected. Connect 2+ phones (or pass --serials) and retry." >&2
  exit 2
fi

mkdir -p "$RUN_DIR"
echo "Capturing hardware validation logs for ${#SERIALS[@]} device(s) -> $RUN_DIR (${DURATION_SEC}s)"

PIDS=()
for s in "${SERIALS[@]}"; do
  safe_s="$(echo "$s" | tr -c 'A-Za-z0-9._-' '_')"
  DEV_DIR="${RUN_DIR}/${safe_s}"
  mkdir -p "$DEV_DIR"
  adb -s "$s" shell getprop ro.product.model > "${DEV_DIR}/device_info.txt" || true
  adb -s "$s" shell getprop ro.build.version.release >> "${DEV_DIR}/device_info.txt" || true
  adb -s "$s" logcat -c
  (
    adb -s "$s" logcat -v threadtime -s NexusMesh:* AndroidRuntime:E WM-WorkerWrapper:I System.err:W \
      > "${DEV_DIR}/logcat_mesh.log"
  ) &
  PIDS+=("$!")
done

sleep "$DURATION_SEC" || true

for pid in "${PIDS[@]}"; do
  kill "$pid" 2>/dev/null || true
done
wait || true

for s in "${SERIALS[@]}"; do
  safe_s="$(echo "$s" | tr -c 'A-Za-z0-9._-' '_')"
  DEV_DIR="${RUN_DIR}/${safe_s}"
  adb -s "$s" shell dumpsys meminfo "$PKG" > "${DEV_DIR}/meminfo.txt" || true
  adb -s "$s" shell dumpsys battery > "${DEV_DIR}/battery.txt" || true
done

cat > "${RUN_DIR}/RUN_SUMMARY.md" <<EOF
# Hardware Validation Run Summary (${TS} — ${LABEL})

- **Verdict:** \`PENDING OWNER REVIEW (DO NOT AUTO-PASS)\`
- **Connected Serials:** ${SERIALS[*]}
- **Package:** \`${PKG}\`
- **Capture Duration:** \`${DURATION_SEC}s\`

Attach manual observations for \`docs/evidence/TWO_DEVICE_TEST_CHECKLIST.md\`, \`docs/testing/MULTI_HOP_CHECKLIST.md\`, and \`docs/testing/LORA_HARDWARE_CHECKLIST.md\` after inspecting \`logcat_mesh.log\` per device.
EOF

echo "Capture complete: ${RUN_DIR}/RUN_SUMMARY.md"
