#!/usr/bin/env bash
set -Eeuo pipefail

mkdir -p app/build/outputs/androidTest-results

smoke_diagnostics() {
  local status=$?
  local failed_command=${BASH_COMMAND}
  trap - EXIT
  if ((status != 0)); then
    echo "::error title=DeviceSmoke::Runtime smoke exited with status ${status}; last command: ${failed_command}"
    adb devices -l || true
    adb shell getconf PAGE_SIZE || true
    adb logcat -d -t 1000 > app/build/outputs/androidTest-results/emulator-logcat.txt || true
    if [[ -s app/build/outputs/androidTest-results/emulator-logcat.txt ]]; then
      python3 - app/build/outputs/androidTest-results/emulator-logcat.txt <<'PY'
import sys
from pathlib import Path
lines = Path(sys.argv[1]).read_text(encoding="utf-8", errors="replace").splitlines()
interesting = [line for line in lines if any(token in line for token in ("FATAL EXCEPTION", "AndroidRuntime", "linker", "libc", "INSTALL_FAILED", "avc: denied"))]
for i in range(0, min(len(interesting), 40), 8):
    chunk = " | ".join(interesting[i:i + 8])
    print(f"::error title=RuntimeDiagnostics::{chunk[:1200]}")
PY
    fi
  fi
  exit "${status}"
}
trap smoke_diagnostics EXIT

echo "Starting Android device tests; REQUIRE_16KB_PAGE_SIZE=${REQUIRE_16KB_PAGE_SIZE:-false}; REQUIRE_VERIFIED_NNUE=${REQUIRE_VERIFIED_NNUE:-false}"

if [[ "${REQUIRE_16KB_PAGE_SIZE:-false}" == "true" ]]; then
  page_size=$(adb shell getconf PAGE_SIZE | tr -d '\r')
  if [[ "$page_size" != "16384" ]]; then
    echo "::error title=16KBRuntime::Expected a 16 KB page-size device, got '${page_size:-empty}'."
    exit 1
  fi
  echo "Verified Android runtime page size: ${page_size} bytes"
fi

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

set +e
./gradlew :app:connectedDebugAndroidTest -Pandroid.injected.build.abi=x86_64 \
  --no-daemon --stacktrace --warning-mode=all \
  -Dorg.gradle.jvmargs="-Xmx3072m -Dfile.encoding=UTF-8" 2>&1 | tee /tmp/device-test.log
status=${PIPESTATUS[0]}
set -e

if [[ "${status}" -ne 0 ]]; then
  adb logcat -d -t 1000 > app/build/outputs/androidTest-results/emulator-logcat.txt || true
  python3 - /tmp/device-test.log <<'PY'
import sys
lines = open(sys.argv[1], encoding="utf-8", errors="replace").read().splitlines()
tail = " | ".join(l.strip() for l in lines[-35:] if l.strip())
if tail:
    print(f"::error title=DeviceTestGradle::{tail[:1200]}")
PY
  python3 - <<'PY'
from pathlib import Path
import xml.etree.ElementTree as ET
reports = list(Path('app/build/outputs/androidTest-results/connected').rglob('TEST-*.xml'))
for report in reports:
    for case in ET.parse(report).iter('testcase'):
        for problem in [*case.findall('failure'), *case.findall('error')]:
            detail = (problem.text or problem.get('message') or '').strip()
            excerpt = ' | '.join(detail.splitlines()[:12])[:1200]
            message = f"{case.get('classname')}.{case.get('name')}: {excerpt}"
            escaped = message.replace('%', '%25').replace('\r', '%0D').replace('\n', '%0A')
            print(f'::error title=AndroidDeviceTest::{escaped}')
PY
  exit "${status}"
fi

python3 .github/scripts/verify_test_results.py app/build/outputs/androidTest-results/connected
