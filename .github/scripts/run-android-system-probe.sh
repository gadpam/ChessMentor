#!/usr/bin/env bash
# Control experiment: exercise Android system services without installing our app.
set -Eeuo pipefail

: "${PROBE_EXPECTED_PAGE_SIZE:?missing expected page size}"
: "${PROBE_TARGET:?missing system-image target}"
: "${RUNNER_TEMP:?missing runner temp directory}"
iterations=${PROBE_ITERATIONS:-120}
delay=${PROBE_DELAY_SECONDS:-2}
if [[ ! "$iterations" =~ ^[0-9]+$ || "$iterations" -lt 1 || "$iterations" -gt 2000 || ! "$delay" =~ ^[0-9]+$ || "$delay" -gt 30 ]]; then
  echo '::error title=SystemProbe::Invalid iteration count or delay.'
  exit 1
fi

log_dir="${RUNNER_TEMP}/android-system-probe"
mkdir -p "$log_dir"
phase="setup"
capture_pid=""
cleanup() {
  local status=$?
  trap - EXIT
  if [[ -n "$capture_pid" ]]; then
    kill "$capture_pid" 2>/dev/null || true
    if ! wait "$capture_pid" 2>/dev/null; then
      echo '::warning title=SystemProbeCapture::Live logcat capture failed; inspect capture-error.txt.'
    fi
  fi
  if ((status != 0)); then
    echo "::error title=SystemProbe::Control experiment failed during ${phase}; this is not an app test."
    timeout 15s adb logcat -b all -d -v threadtime > "${log_dir}/logcat-after-failure.txt" 2>&1 || true
    python3 - "$log_dir" <<'PY'
import sys
from pathlib import Path
sys.path.insert(0, '.github/scripts')
from device_test_diagnostics import LOGCAT_SIGNAL, MEMORY_KILL, log_diagnostics, native_backtraces
root = Path(sys.argv[1])
lines = []
for path in (root / 'live-device-events.txt', root / 'logcat-after-failure.txt'):
    lines += log_diagnostics(path, LOGCAT_SIGNAL, 'FatalSignal')
    lines += native_backtraces(path)
    lines += log_diagnostics(path, MEMORY_KILL, 'MemoryKill')
for line in dict.fromkeys(lines):
    print(line)
PY
  fi
  exit "$status"
}
trap cleanup EXIT

phase="environment verification"
page_size=$(timeout 15s adb shell getconf PAGE_SIZE | tr -d '\r\n')
if [[ "$page_size" != "$PROBE_EXPECTED_PAGE_SIZE" ]]; then
  echo "::error title=SystemProbe::Expected page size ${PROBE_EXPECTED_PAGE_SIZE}, got '${page_size}'."
  exit 1
fi
packages=$(timeout 15s adb shell pm list packages | tr -d '\r')
if grep -Eq '^package:com\.example\.chessmentor(\.test)?$' <<< "$packages"; then
  echo '::error title=SystemProbe::ChessMentor or its test package is installed; control is invalid.'
  exit 1
fi
system_pid=$(timeout 15s adb shell pidof system_server | tr -d '\r\n')
if [[ ! "$system_pid" =~ ^[0-9]+$ ]]; then
  echo "::error title=SystemProbe::Could not identify a single system_server PID: '${system_pid}'."
  exit 1
fi
{
  echo "Target: ${PROBE_TARGET}; page size: ${page_size}; initial system_server PID: ${system_pid}"
  echo '=== Android properties ==='
  timeout 15s adb shell getprop ro.build.fingerprint || true
  timeout 15s adb shell getprop ro.system.build.fingerprint || true
  timeout 15s adb shell getprop ro.build.version.incremental || true
  timeout 15s adb shell cat /proc/version || true
  timeout 15s adb shell cat /proc/meminfo || true
  echo '=== Host and emulator ==='
  uname -a || true
  free -m || true
  "${ANDROID_HOME}/emulator/emulator" -version || true
  cat "${ANDROID_HOME}/system-images/android-35/${PROBE_TARGET}/x86_64/source.properties" || true
} > "${log_dir}/environment.txt" 2>&1
fingerprint=$(timeout 15s adb shell getprop ro.build.fingerprint | tr -d '\r\n')
echo "::notice title=SystemProbeEnvironment::Control without app; target=${PROBE_TARGET}, page=${page_size}, system_server PID=${system_pid}, fingerprint=${fingerprint}"

python3 .github/scripts/capture_device_events.py "${log_dir}/live-device-events.txt" 2> "${log_dir}/capture-error.txt" &
capture_pid=$!
phase="system-service requests"
for ((i=1; i<=iterations; i++)); do
  # SettingsProvider / package and app-ops lookups exercise system services;
  # this is not a replay of the app's instrumentation workload.
  timeout 15s adb shell cmd package list packages > /dev/null
  # Exercise PackageManager intent resolution as well as package enumeration:
  # this is a system-service control, not a replay of ChessMentor's workload.
  timeout 15s adb shell cmd package query-activities --brief \
    -a android.intent.action.MAIN -c android.intent.category.LAUNCHER > /dev/null
  # Querying services exercises the same broad PackageManager API seen in a
  # crash stack, but the original caller, intent and flags are not known.
  services=$(timeout 15s adb shell cmd package query-services --brief \
    -a android.speech.RecognitionService)
  if ((i == 1)); then
    printf '=== First service query (empty results are valid) ===\n%s\n' "$services" >> "${log_dir}/environment.txt"
  fi
  timeout 15s adb shell settings get global development_settings_enabled > /dev/null
  timeout 15s adb shell device_config get activity_manager max_cached_processes > /dev/null
  timeout 15s adb shell cmd appops get com.android.shell > /dev/null
  current_pid=$(timeout 15s adb shell pidof system_server | tr -d '\r\n')
  if [[ "$current_pid" != "$system_pid" ]]; then
    echo "::error title=SystemProbe::system_server PID changed from ${system_pid} to '${current_pid}' at iteration ${i}."
    exit 1
  fi
  if ((i % 20 == 0 || i == iterations)); then
    echo "Completed ${i}/${iterations} iterations; system_server PID ${current_pid}"
  fi
  if ((delay > 0)); then sleep "$delay"; fi
done
echo "::notice title=SystemProbe::Completed ${iterations} iterations without system_server PID change; this single control does not rule out intermittent failures."
