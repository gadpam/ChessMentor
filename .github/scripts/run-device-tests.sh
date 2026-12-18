#!/usr/bin/env bash
set -Eeuo pipefail

mkdir -p app/build/outputs/androidTest-results

phase="initial setup"
log_dir="app/build/outputs/androidTest-results"
rm -f "${log_dir}/emulator-logcat.txt" "${log_dir}/device-test.log" "${log_dir}/app-exit-info.txt" \
  "${log_dir}/memory-before.txt" "${log_dir}/memory-after-failure.txt" \
  "${log_dir}/live-device-events.txt" "${log_dir}/live-logcat-capture-error.txt" \
  "${log_dir}/resource-samples.jsonl" "${log_dir}/resource-profile-error.txt"

capture_memory() {
  local destination=$1
  {
    echo "Host memory (sampled at $(date -u +%FT%TZ)):"
    free -m || true
    echo "Android memory (same point in time, if device is reachable):"
    timeout 15s adb shell cat /proc/meminfo || true
  } > "$destination" 2>&1
}

live_logcat_pid=""
resource_profile_pid=""

smoke_diagnostics() {
  local status=$?
  trap - EXIT
  if [[ -n "$resource_profile_pid" ]]; then
    kill "$resource_profile_pid" 2>/dev/null || true
    if ! wait "$resource_profile_pid" 2>/dev/null; then
      echo "::warning title=ResourceProfile::Sampler ended unexpectedly; inspect resource-profile-error.txt."
    fi
    python3 .github/scripts/capture_device_resources.py summary "${log_dir}/resource-samples.jsonl" || true
  fi
  if [[ -n "$live_logcat_pid" ]]; then
    kill "$live_logcat_pid" 2>/dev/null || true
    if ! wait "$live_logcat_pid" 2>/dev/null; then
      echo "::warning title=LiveLogcat::Live event capture ended unexpectedly; inspect live-logcat-capture-error.txt."
    fi
  fi
  if ((status != 0)); then
    echo "::error title=DeviceSmoke::Device tests exited with status ${status} during ${phase}."
    adb devices -l || true
    adb shell getconf PAGE_SIZE || true
    capture_memory "${log_dir}/memory-after-failure.txt"
    # Capture the whole available buffer, not just the last 1000 often-noisy lines.
    adb logcat -b all -d -v threadtime > "${log_dir}/emulator-logcat.txt" || true
    # Available on newer Android; history may include exits from earlier runs.
    adb shell dumpsys activity exit-info com.example.chessmentor > "${log_dir}/app-exit-info.txt" 2>&1 || true
    python3 .github/scripts/device_test_diagnostics.py \
      --reports "${log_dir}/connected" \
      --gradle-log "${log_dir}/device-test.log" \
      --logcat "${log_dir}/emulator-logcat.txt" \
      --live-logcat "${log_dir}/live-device-events.txt" \
      --exit-info "${log_dir}/app-exit-info.txt" || true
  fi
  exit "${status}"
}
trap smoke_diagnostics EXIT

echo "Starting Android device tests; REQUIRE_16KB_PAGE_SIZE=${REQUIRE_16KB_PAGE_SIZE:-false}; REQUIRE_VERIFIED_NNUE=${REQUIRE_VERIFIED_NNUE:-false}"

phase="diagnostic selection"
focused_args=()
case "${FOCUSED_PROBE_GROUP:-}" in
  '') ;;
  library) focused_args=("-Pandroid.testInstrumentationRunnerArguments.class=com.example.chessmentor.presentation.ui.LibrarySearchTest") ;;
  engine) focused_args=("-Pandroid.testInstrumentationRunnerArguments.class=com.example.chessmentor.data.engine.StockfishSearchTest") ;;
  *) echo "::error title=FocusedProbe::Unsupported diagnostic group; no tests were run."; exit 1 ;;
esac
if [[ -n "${FOCUSED_PROBE_GROUP:-}" ]]; then
  echo "Focused diagnostic group: ${FOCUSED_PROBE_GROUP}; not a full device suite."
  # Prevent a previous run's reports from satisfying focused verification.
  rm -rf -- "${log_dir}/connected"
fi

phase="page-size verification"
if [[ "${REQUIRE_16KB_PAGE_SIZE:-false}" == "true" ]]; then
  page_size=$(adb shell getconf PAGE_SIZE | tr -d '\r')
  if [[ "$page_size" != "16384" ]]; then
    echo "::error title=16KBRuntime::Expected a 16 KB page-size device, got '${page_size:-empty}'."
    exit 1
  fi
  echo "Verified Android runtime page size: ${page_size} bytes"
fi

# Identify the exact Android system build for comparisons with control runs.
image_fingerprint=$(timeout 15s adb shell getprop ro.build.fingerprint | tr -d '\r\n' || true)
if [[ -n "$image_fingerprint" ]]; then
  image_fingerprint=${image_fingerprint//%/%25}
  echo "::notice title=AndroidImage::System build: ${image_fingerprint}"
fi

capture_memory "${log_dir}/memory-before.txt"
memory_summary=$(grep -E '^(MemTotal|MemAvailable|SwapTotal|SwapFree):' "${log_dir}/memory-before.txt" | tr '\n' ' ' || true)
if [[ -n "$memory_summary" ]]; then
  echo "::notice title=AndroidMemory::Before instrumentation: ${memory_summary}"
fi

# Optional, sampled diagnostic only; failures in the sampler do not change test status.
if [[ "${RESOURCE_PROFILE_ENABLED:-false}" == "true" ]]; then
  python3 .github/scripts/capture_device_resources.py capture "${log_dir}/resource-samples.jsonl" \
    2> "${log_dir}/resource-profile-error.txt" &
  resource_profile_pid=$!
fi

# Stream bounded crash events while tests run, before the device buffer can wrap.
# Capture is diagnostic only; it never changes the device-test exit status.
python3 .github/scripts/capture_device_events.py "${log_dir}/live-device-events.txt" \
  2> "${log_dir}/live-logcat-capture-error.txt" &
live_logcat_pid=$!

phase="NNUE pre-staging"
net_name="${NNUE_NET_NAME:-nn-1a298aa575a0.nnue}"
cached_net="/tmp/nnue-cache/${net_name}"
debug_apk=$(find app/build/outputs/apk/debug -maxdepth 2 -name "*.apk" | head -n 1 || true)

if [[ "${REQUIRE_VERIFIED_NNUE:-false}" == "true" ]]; then
  if [[ -z "${debug_apk}" || ! -f "${debug_apk}" || ! -s "${cached_net}" ]]; then
    echo "::error title=NNUEPrestage::A built debug APK and a verified cached NNUE are required for this run."
    exit 1
  fi
  echo "Pre-staging verified ${net_name} into ${debug_apk} app sandbox..."
  if ! install_output=$(adb install -r -t "${debug_apk}" 2>&1); then
    echo "::error title=NNUEPrestage::adb install failed: ${install_output//$'\n'/' ' }"
    exit 1
  fi
  echo "$install_output"
  if ! push_output=$(adb push "${cached_net}" "/data/local/tmp/${net_name}" 2>&1); then
    echo "::error title=NNUEPrestage::adb push failed: ${push_output//$'\n'/' ' }"
    exit 1
  fi
  echo "$push_output"
  if ! stage_output=$(adb shell run-as com.example.chessmentor mkdir -p files/nnue 2>&1); then
    echo "::error title=NNUEPrestage::Failed to create the app NNUE directory: ${stage_output//$'\n'/' ' }"
    adb shell run-as com.example.chessmentor id || true
    adb shell ls -l "/data/local/tmp/${net_name}" || true
    exit 1
  fi
  if ! stage_output=$(adb shell run-as com.example.chessmentor cp \
    "/data/local/tmp/${net_name}" "files/nnue/${net_name}" 2>&1); then
    echo "::error title=NNUEPrestage::Failed to copy verified NNUE into the app sandbox: ${stage_output//$'\n'/' ' }"
    adb shell run-as com.example.chessmentor id || true
    adb shell ls -l "/data/local/tmp/${net_name}" || true
    exit 1
  fi
  echo "Verified NNUE staged into the app sandbox."
  adb shell rm -f "/data/local/tmp/${net_name}" || true
elif [[ -n "${debug_apk}" && -f "${cached_net}" ]]; then
  echo "Pre-staging ${net_name} into ${debug_apk} app sandbox..."
  if adb install -r -t "${debug_apk}"; then
    if adb push "${cached_net}" "/data/local/tmp/${net_name}"; then
      adb shell run-as com.example.chessmentor sh -c \
        "mkdir -p files/nnue && cp /data/local/tmp/${net_name} files/nnue/${net_name}" || true
      adb shell rm -f "/data/local/tmp/${net_name}" || true
    fi
  fi
fi

phase="instrumentation"
set +e
./gradlew :app:connectedDebugAndroidTest -Pandroid.injected.build.abi=x86_64 \
  "${focused_args[@]}" --no-daemon --stacktrace --warning-mode=all \
  -Dorg.gradle.jvmargs="-Xmx3072m -Dfile.encoding=UTF-8" 2>&1 | tee "${log_dir}/device-test.log"
status=${PIPESTATUS[0]}
set -e

if [[ "${status}" -ne 0 ]]; then
  exit "${status}"
fi

phase="JUnit result verification"
python3 .github/scripts/verify_test_results.py app/build/outputs/androidTest-results/connected
if [[ -n "${FOCUSED_PROBE_GROUP:-}" ]]; then
  python3 .github/scripts/verify_focused_device_results.py "$FOCUSED_PROBE_GROUP" app/build/outputs/androidTest-results/connected
fi
