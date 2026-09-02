#!/usr/bin/env bash
set -euo pipefail

usage() {
  echo "Usage: $0 --serial DEVICE_SERIAL [--output DIRECTORY]"
}

serial=""
output=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --serial)
      serial="${2:-}"
      shift 2
      ;;
    --output)
      output="${2:-}"
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

if [[ -z "$serial" ]]; then
  usage >&2
  exit 2
fi

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo_root="$(cd "$script_dir/../.." && pwd)"
if [[ -z "$output" ]]; then
  timestamp="$(date -u +%Y%m%dT%H%M%SZ)"
  output="$repo_root/build/reports/motion-reference-v2/${timestamp}-${serial}"
fi
mkdir -p "$output"
output="$(cd "$output" && pwd)"

remote_root="/sdcard/Android/data/com.zhijian.composestreamingmarkdown.compose.test/files/motion-reference-v2"
device_artifacts="$output/device-artifacts"
test_apk="$repo_root/markdown-compose/build/outputs/apk/androidTest/debug/markdown-compose-debug-androidTest.apk"
test_package="com.zhijian.composestreamingmarkdown.compose.test"
runner="androidx.test.runner.AndroidJUnitRunner"

if [[ -e "$device_artifacts" ]]; then
  echo "Refusing to mix a new capture with existing artifacts: $device_artifacts" >&2
  exit 2
fi

cd "$repo_root"
adb -s "$serial" get-state >/dev/null
raw_animator_duration_scale="$(
  adb -s "$serial" shell settings get global animator_duration_scale | tr -d '\r'
)"
case "$raw_animator_duration_scale" in
  null|"") animator_duration_scale="1.0" ;;
  1|1.0|1.00|1.000) animator_duration_scale="1.0" ;;
  *)
    echo "Motion Reference v2 requires animator_duration_scale=1; got '$raw_animator_duration_scale'" >&2
    exit 1
    ;;
esac
adb -s "$serial" shell rm -rf "$remote_root"

./gradlew :markdown-compose:assembleDebugAndroidTest

if [[ ! -f "$test_apk" ]]; then
  echo "Motion Reference v2 test APK was not produced: $test_apk" >&2
  exit 1
fi

# connectedDebugAndroidTest uninstalls a self-instrumenting library test package before the host
# can pull its external-files artifacts. Install and invoke this opt-in capture explicitly so the
# package remains present until every PNG has been copied and validated.
adb -s "$serial" install -r -t "$test_apk" >/dev/null
set +e
instrumentation_output="$(
  adb -s "$serial" shell am instrument -w -r \
    -e class com.zhijian.composestreamingmarkdown.compose.MotionReferenceV2CaptureTest \
    -e motionReferenceV2 true \
    "$test_package/$runner" 2>&1
)"
instrumentation_status=$?
set -e
printf '%s\n' "$instrumentation_output" > "$output/instrumentation.txt"
if [[ $instrumentation_status -ne 0 ]] || \
  ! grep -q 'OK (4 tests)' "$output/instrumentation.txt" || \
  grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED' "$output/instrumentation.txt"; then
  cat "$output/instrumentation.txt" >&2
  echo "Motion Reference v2 instrumentation did not finish cleanly" >&2
  exit 1
fi

# Pull the contents of the remote root into the already-created directory. Pulling the directory
# itself can add an extra motion-reference-v2/ level on some adb versions and make a superficially
# successful capture impossible to validate deterministically.
mkdir -p "$device_artifacts"
adb -s "$serial" pull "$remote_root/." "$device_artifacts" >/dev/null

python3 "$script_dir/write_motion_reference_manifest.py" \
  --repository "$repo_root" \
  --artifacts "$device_artifacts" \
  --output "$output/manifest.json" \
  --serial "$serial" \
  --animator-duration-scale "$animator_duration_scale" \
  --apk "$test_apk"

echo "Motion Reference v2 captured at $output"
