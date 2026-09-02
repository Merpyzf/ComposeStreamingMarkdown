#!/usr/bin/env bash

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
VALIDATOR="$SCRIPT_DIR/validate_motion_table_gate.py"
TARGET_PACKAGE="com.zhijian.composestreamingmarkdown"
TEST_PACKAGE="com.zhijian.composestreamingmarkdown.macrobenchmark"
RUNNER="androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS="com.zhijian.composestreamingmarkdown.macrobenchmark.StreamingMarkdownMacrobenchmark"
APP_RESULT_PATH="/sdcard/Android/data/$TARGET_PACKAGE/files/benchmark-result.json"
# AndroidX Benchmark 1.4+ reports additionalTestOutputFile directly under the test package's
# external media root. Pull that package-scoped root immediately after each single-iteration run.
DEVICE_OUTPUT_DIR="/sdcard/Android/media/$TEST_PACKAGE"
APP_APK="$REPO_ROOT/app/build/outputs/apk/benchmark/app-benchmark.apk"
TEST_APK="$REPO_ROOT/macrobenchmark/build/outputs/apk/benchmark/macrobenchmark-benchmark.apk"

SERIAL=""
REFRESH_MODE=""
OUTPUT_DIR=""
SUITE="all"
PROTOCOL="formal"
EVIDENCE_CLASS="formal"
ROUNDS_PER_BATCH=5
SKIP_INSTALL=false
DIAGNOSTICS_REQUIRED=false
TABLE_DIAGNOSTICS_REQUIRED=false
SETTINGS_CAPTURED=false
ORIGINAL_MIN_REFRESH=""
ORIGINAL_PEAK_REFRESH=""

usage() {
    cat <<'EOF'
Usage: run_motion_table_gate.sh --serial SERIAL --refresh fixed60|fixed120 --output DIR [options]

Options:
  --suite active-band|table|all  Evidence pairs to run (default: all).
  --protocol formal|probe        formal=2x5; probe=Pixel fixed60 2x3 (default: formal).
  --skip-install                Reuse installed APKs after strict SHA-256 verification.
  --help                        Show this help.

The formal protocol is fixed: Batch A runs reference then candidate for five rounds;
Batch B reverses the order for five rounds. Every instrumentation invocation contains one
Macrobenchmark iteration and is pulled and validated immediately.
Active-band and all suites also require independent observer-on Recorded diagnostics.
Probe uses the short active/table matrices, is labeled probe-only, and can never satisfy the
formal promotion gate. Its independent attribution probe uses integrated 1K and 10K churn.
EOF
}

fail() {
    echo "ERROR: $*" >&2
    exit 1
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --serial)
            [[ $# -ge 2 ]] || fail "--serial requires a value"
            SERIAL="$2"
            shift 2
            ;;
        --refresh)
            [[ $# -ge 2 ]] || fail "--refresh requires a value"
            REFRESH_MODE="$2"
            shift 2
            ;;
        --output)
            [[ $# -ge 2 ]] || fail "--output requires a value"
            OUTPUT_DIR="$2"
            shift 2
            ;;
        --suite)
            [[ $# -ge 2 ]] || fail "--suite requires a value"
            SUITE="$2"
            shift 2
            ;;
        --protocol)
            [[ $# -ge 2 ]] || fail "--protocol requires a value"
            PROTOCOL="$2"
            shift 2
            ;;
        --skip-install)
            SKIP_INSTALL=true
            shift
            ;;
        --help|-h)
            usage
            exit 0
            ;;
        *)
            fail "unknown argument: $1"
            ;;
    esac
done

[[ -n "$SERIAL" ]] || fail "--serial is required"
[[ "$REFRESH_MODE" == "fixed60" || "$REFRESH_MODE" == "fixed120" ]] || fail "--refresh must be fixed60 or fixed120; automatic is not formal evidence"
[[ -n "$OUTPUT_DIR" ]] || fail "--output is required"
[[ "$SUITE" == "active-band" || "$SUITE" == "table" || "$SUITE" == "all" ]] || fail "--suite must be active-band, table, or all"
[[ "$PROTOCOL" == "formal" || "$PROTOCOL" == "probe" ]] || fail "--protocol must be formal or probe"
if [[ "$PROTOCOL" == "probe" ]]; then
    [[ "$REFRESH_MODE" == "fixed60" ]] || fail "probe protocol is Pixel fixed60-only"
    EVIDENCE_CLASS="probe-only"
    ROUNDS_PER_BATCH=3
fi
if [[ "$SUITE" == "active-band" || "$SUITE" == "all" ]]; then
    DIAGNOSTICS_REQUIRED=true
fi
if [[ "$SUITE" == "table" || "$SUITE" == "all" ]]; then
    TABLE_DIAGNOSTICS_REQUIRED=true
fi

for command in adb python3 shasum git; do
    command -v "$command" >/dev/null 2>&1 || fail "missing required command: $command"
done
[[ -x "$VALIDATOR" || -f "$VALIDATOR" ]] || fail "missing validator: $VALIDATOR"

ADB=(adb -s "$SERIAL")
"${ADB[@]}" get-state >/dev/null 2>&1 || fail "device $SERIAL is not connected"
[[ "$("${ADB[@]}" shell getprop ro.kernel.qemu | tr -d '\r')" != "1" ]] || fail "formal performance evidence requires a physical device"
DEVICE_API="$("${ADB[@]}" shell getprop ro.build.version.sdk | tr -d '\r')"
[[ "$DEVICE_API" =~ ^[0-9]+$ && "$DEVICE_API" -ge 31 ]] || fail "exact frameOverrunMs evidence requires API 31+"
DEVICE_BRAND="$("${ADB[@]}" shell getprop ro.product.brand | tr -d '\r')"
DEVICE_MODEL="$("${ADB[@]}" shell getprop ro.product.model | tr -d '\r')"
if [[ "$PROTOCOL" == "probe" ]]; then
    DEVICE_BRAND_LOWER="$(printf '%s' "$DEVICE_BRAND" | tr '[:upper:]' '[:lower:]')"
    [[ "$DEVICE_BRAND_LOWER" == "google" && "$DEVICE_MODEL" == Pixel* ]] ||
        fail "probe protocol requires a physical Google Pixel"
fi

GIT_COMMIT="$(git -C "$REPO_ROOT" rev-parse HEAD)"

if [[ -e "$OUTPUT_DIR" ]]; then
    [[ -d "$OUTPUT_DIR" ]] || fail "output exists and is not a directory: $OUTPUT_DIR"
    [[ -z "$(find "$OUTPUT_DIR" -mindepth 1 -print -quit)" ]] || fail "refusing to overwrite non-empty evidence directory: $OUTPUT_DIR"
else
    mkdir -p "$OUTPUT_DIR"
fi
OUTPUT_DIR="$(cd "$OUTPUT_DIR" && pwd)"
mkdir -p "$OUTPUT_DIR/environment" "$OUTPUT_DIR/runs"
SOURCE_IDENTITY="$(python3 "$VALIDATOR" snapshot-source \
    --repo "$REPO_ROOT" \
    --exclude "$OUTPUT_DIR" \
    --output-dir "$OUTPUT_DIR/source-identity-before")"
[[ "$SOURCE_IDENTITY" =~ ^[0-9a-f]{64}$ ]] || fail "source identity capture failed"

restore_setting() {
    local key="$1"
    local value="$2"
    if [[ "$value" == "null" || -z "$value" ]]; then
        "${ADB[@]}" shell settings delete system "$key" >/dev/null 2>&1 || true
    else
        "${ADB[@]}" shell settings put system "$key" "$value" >/dev/null 2>&1 || true
    fi
}

restore_refresh_settings() {
    "${ADB[@]}" shell am force-stop "$TARGET_PACKAGE" >/dev/null 2>&1 || true
    if [[ "$SETTINGS_CAPTURED" == true ]]; then
        restore_setting min_refresh_rate "$ORIGINAL_MIN_REFRESH"
        restore_setting peak_refresh_rate "$ORIGINAL_PEAK_REFRESH"
    fi
}
trap restore_refresh_settings EXIT

cd "$REPO_ROOT"
printf '%s\n' "$GIT_COMMIT" > "$OUTPUT_DIR/environment/git-commit.txt"
printf '%s\n' "$SOURCE_IDENTITY" > "$OUTPUT_DIR/environment/source-identity.sha256"

./gradlew :app:assembleBenchmark :macrobenchmark:assembleBenchmark
python3 "$VALIDATOR" check-source \
    --repo "$REPO_ROOT" \
    --exclude "$OUTPUT_DIR" \
    --expected "$SOURCE_IDENTITY" > "$OUTPUT_DIR/environment/source-identity-after-build.txt"
[[ -f "$APP_APK" ]] || fail "missing app benchmark APK: $APP_APK"
[[ -f "$TEST_APK" ]] || fail "missing macrobenchmark APK: $TEST_APK"

HOST_APP_SHA="$(shasum -a 256 "$APP_APK" | awk '{print $1}')"
HOST_TEST_SHA="$(shasum -a 256 "$TEST_APK" | awk '{print $1}')"
printf 'app\t%s\ntest\t%s\n' "$HOST_APP_SHA" "$HOST_TEST_SHA" > "$OUTPUT_DIR/environment/host-apk-sha256.tsv"

if [[ "$SKIP_INSTALL" == false ]]; then
    "${ADB[@]}" install -r -t "$APP_APK"
    "${ADB[@]}" install -r -t "$TEST_APK"
fi

remote_apk_sha() {
    local package_name="$1"
    local remote_path
    remote_path="$("${ADB[@]}" shell pm path "$package_name" | tr -d '\r' | sed -n 's/^package://p' | head -n 1)"
    [[ -n "$remote_path" ]] || fail "package is not installed: $package_name"
    "${ADB[@]}" exec-out cat "$remote_path" | shasum -a 256 | awk '{print $1}'
}

INSTALLED_APP_SHA="$(remote_apk_sha "$TARGET_PACKAGE")"
INSTALLED_TEST_SHA="$(remote_apk_sha "$TEST_PACKAGE")"
[[ "$INSTALLED_APP_SHA" == "$HOST_APP_SHA" ]] || fail "installed app APK does not match host SHA-256"
[[ "$INSTALLED_TEST_SHA" == "$HOST_TEST_SHA" ]] || fail "installed macrobenchmark APK does not match host SHA-256"
printf 'app\t%s\ntest\t%s\n' "$INSTALLED_APP_SHA" "$INSTALLED_TEST_SHA" > "$OUTPUT_DIR/environment/installed-apk-sha256.tsv"

"${ADB[@]}" shell dumpsys package "$TARGET_PACKAGE" > "$OUTPUT_DIR/environment/target-package.txt"
if grep -Eiq '(pkgFlags|flags)=.*DEBUGGABLE' "$OUTPUT_DIR/environment/target-package.txt"; then
    fail "target benchmark APK is debuggable"
fi
"${ADB[@]}" shell dumpsys window policy > "$OUTPUT_DIR/environment/window-policy.txt"
if grep -Eiq 'mShowingLockscreen=true|isStatusBarKeyguard=true' "$OUTPUT_DIR/environment/window-policy.txt"; then
    fail "device is locked"
fi

LOW_POWER="$("${ADB[@]}" shell settings get global low_power | tr -d '\r')"
printf '%s\n' "$LOW_POWER" > "$OUTPUT_DIR/environment/low-power.txt"
[[ "$LOW_POWER" != "1" ]] || fail "battery saver must be disabled"
ANIMATOR_SCALE="$("${ADB[@]}" shell settings get global animator_duration_scale | tr -d '\r')"
printf '%s\n' "$ANIMATOR_SCALE" > "$OUTPUT_DIR/environment/animator-duration-scale.txt"
[[ "$ANIMATOR_SCALE" == "null" || -z "$ANIMATOR_SCALE" || \
    "$ANIMATOR_SCALE" == "1" || "$ANIMATOR_SCALE" == "1.0" ]] ||
    fail "animator_duration_scale must remain at the platform-default 1x for motion evidence"

ORIGINAL_MIN_REFRESH="$("${ADB[@]}" shell settings get system min_refresh_rate | tr -d '\r')"
ORIGINAL_PEAK_REFRESH="$("${ADB[@]}" shell settings get system peak_refresh_rate | tr -d '\r')"
SETTINGS_CAPTURED=true
TARGET_RATE="60.0"
[[ "$REFRESH_MODE" == "fixed120" ]] && TARGET_RATE="120.0"
"${ADB[@]}" shell settings put system min_refresh_rate "$TARGET_RATE"
"${ADB[@]}" shell settings put system peak_refresh_rate "$TARGET_RATE"

"${ADB[@]}" shell dumpsys display > "$OUTPUT_DIR/environment/display-preflight.txt"
python3 "$VALIDATOR" preflight-display \
    --display-dump "$OUTPUT_DIR/environment/display-preflight.txt" \
    --refresh "$REFRESH_MODE"

read_thermal_status() {
    local destination="$1"
    local command_output dumpsys_output code
    command_output="$("${ADB[@]}" shell cmd thermalservice get-current-thermal-status 2>&1 | tr -d '\r')"
    code="$(printf '%s\n' "$command_output" | sed -nE 's/.*[Ss]tatus[^0-9]*([0-9]+).*/\1/p' | tail -n 1)"
    dumpsys_output=""
    if [[ ! "$code" =~ ^[0-9]+$ ]]; then
        # API 31/32 expose the current status only through dumpsys; parsing one explicitly named
        # field keeps the fallback fail-closed instead of accepting an unrelated temperature.
        dumpsys_output="$("${ADB[@]}" shell dumpsys thermalservice 2>&1 | tr -d '\r')"
        code="$(printf '%s\n' "$dumpsys_output" | sed -nE \
            's/^[[:space:]]*Thermal Status:[[:space:]]*([0-9]+)[[:space:]]*$/\1/p' | head -n 1)"
    fi
    {
        printf 'cmd thermalservice get-current-thermal-status:\n%s\n' "$command_output"
        if [[ -n "$dumpsys_output" ]]; then
            printf 'dumpsys thermalservice fallback:\n%s\n' "$dumpsys_output"
        fi
        printf 'parsed-status:%s\n' "${code:-missing}"
    } > "$destination"
    [[ "$code" == "0" ]]
}

read_thermal_status "$OUTPUT_DIR/environment/thermal-preflight.txt" ||
    fail "thermal status must be 0 for pass-quality evidence"

# Android 12 retail builds can restrict clearing all ART profile data to root/system even though
# force-compiling one installed package remains available to shell. Record that capability instead
# of mistaking the platform restriction for a candidate failure; the required, fail-closed state is
# a cleared app process/data directory followed by a confirmed full speed compilation.
set +e
"${ADB[@]}" shell cmd package compile --reset "$TARGET_PACKAGE" \
    > "$OUTPUT_DIR/environment/package-compile-reset.txt" 2>&1
PACKAGE_COMPILE_RESET_STATUS="$?"
set -e
printf '%s\n' "$PACKAGE_COMPILE_RESET_STATUS" \
    > "$OUTPUT_DIR/environment/package-compile-reset-status.txt"
"${ADB[@]}" shell pm clear "$TARGET_PACKAGE" > "$OUTPUT_DIR/environment/package-clear.txt"
grep -qi 'success' "$OUTPUT_DIR/environment/package-clear.txt" ||
    fail "target app data clear was not confirmed"
"${ADB[@]}" shell cmd package compile -m speed -f "$TARGET_PACKAGE" > "$OUTPUT_DIR/environment/package-compile-speed.txt"
grep -qi 'success' "$OUTPUT_DIR/environment/package-compile-speed.txt" || fail "target speed compilation was not confirmed"
"${ADB[@]}" shell dumpsys package "$TARGET_PACKAGE" > "$OUTPUT_DIR/environment/target-package-compiled.txt"

ACTIVE_BAND_CASES=(
    "active-band-integrated-1k|integrated|oneK_singleBlock_chunk1_interval8_referenceDraw_observerOff|oneK_singleBlock_chunk1_interval8_recordedDraw_observerOff"
    "active-band-integrated-10k|integrated|tenK_multiBlock_chunk16_interval16_referenceDraw_observerOff|tenK_multiBlock_chunk16_interval16_recordedDraw_observerOff"
    "active-band-draw-10k|draw-only|drawOnly_tenK_referenceDraw_observerOff|drawOnly_tenK_recordedDraw_observerOff"
    "active-band-reset-20|lifecycle-reset|resetLifecycle_tenK_referenceDraw_observerOff|resetLifecycle_tenK_recordedDraw_observerOff"
    "active-band-offscreen-reentry-20|lifecycle-reentry|offscreenReentry_tenK_referenceDraw_observerOff|offscreenReentry_tenK_recordedDraw_observerOff"
)
ACTIVE_BAND_PROBE_CASES=(
    "active-band-integrated-1k|integrated|oneK_singleBlock_chunk1_interval8_referenceDraw_observerOff|oneK_singleBlock_chunk1_interval8_recordedDraw_observerOff"
    "active-band-integrated-10k|integrated|tenK_multiBlock_chunk16_interval16_referenceDraw_observerOff|tenK_multiBlock_chunk16_interval16_recordedDraw_observerOff"
    "active-band-draw-10k|draw-only|drawOnly_tenK_referenceDraw_observerOff|drawOnly_tenK_recordedDraw_observerOff"
)
TABLE_CASES=(
    "table-500-first|table-first|table500_sourceToPresented|table500_visibleRows_sourceToPresented"
    "table-500-horizontal|table-horizontal|table500_horizontalScrollSteadyState|table500_visibleRows_horizontalScrollSteadyState"
    "table-500-vertical|table-vertical|table500_verticalScrollSteadyState|table500_visibleRows_verticalScrollSteadyState"
    "table-500-alternating|table-alternating|table500_alternatingScrollSteadyState|table500_visibleRows_alternatingScrollSteadyState"
    "table-10x50-first|table-first|table10x50_sourceToPresented|table10x50_visibleRows_sourceToPresented"
    "table-10x50-horizontal|table-horizontal|table10x50_horizontalScrollSteadyState|table10x50_visibleRows_horizontalScrollSteadyState"
    "table-100x5-first|table-first|table100x5_sourceToPresented|table100x5_visibleRows_sourceToPresented"
    "table-100x5-vertical|table-vertical|table100x5_verticalScrollSteadyState|table100x5_visibleRows_verticalScrollSteadyState"
    "table-500-mixed-wrap-first|table-first|table500_mixedWrap_sourceToPresented|table500_mixedWrap_visibleRows_sourceToPresented"
    "table-500-mixed-wrap-alternating|table-alternating|table500_mixedWrap_alternatingScrollSteadyState|table500_mixedWrap_visibleRows_alternatingScrollSteadyState"
)
TABLE_PROBE_CASES=(
    "table-500-first|table-first|table500_sourceToPresented|table500_visibleRows_sourceToPresented"
    "table-500-horizontal|table-horizontal|table500_horizontalScrollSteadyState|table500_visibleRows_horizontalScrollSteadyState"
    "table-100x5-vertical|table-vertical|table100x5_verticalScrollSteadyState|table100x5_visibleRows_verticalScrollSteadyState"
    "table-500-mixed-wrap-first|table-first|table500_mixedWrap_sourceToPresented|table500_mixedWrap_visibleRows_sourceToPresented"
)
CASES=()
if [[ "$SUITE" == "active-band" || "$SUITE" == "all" ]]; then
    if [[ "$PROTOCOL" == "probe" ]]; then
        CASES+=("${ACTIVE_BAND_PROBE_CASES[@]}")
    else
        CASES+=("${ACTIVE_BAND_CASES[@]}")
    fi
fi
if [[ "$SUITE" == "table" || "$SUITE" == "all" ]]; then
    if [[ "$PROTOCOL" == "probe" ]]; then
        CASES+=("${TABLE_PROBE_CASES[@]}")
    else
        CASES+=("${TABLE_CASES[@]}")
    fi
fi

MANIFEST="$OUTPUT_DIR/run-manifest.tsv"
MANIFEST_HEADER='sequence\tbatch\tround\tpair\tgate\tvariant\tmethod\trun_dir\tgit_commit\tsource_identity\tprotocol\tevidence_class'
printf '%b\n' "$MANIFEST_HEADER" > "$MANIFEST"
printf 'serial\t%s\nrefresh\t%s\nsuite\t%s\napi\t%s\ndiagnosticsRequired\t%s\ntableDiagnosticsRequired\t%s\nprotocol\t%s\nevidenceClass\t%s\nroundsPerBatch\t%s\ndeviceBrand\t%s\ndeviceModel\t%s\ngitCommit\t%s\nsourceIdentity\t%s\n' \
    "$SERIAL" "$REFRESH_MODE" "$SUITE" "$DEVICE_API" "$DIAGNOSTICS_REQUIRED" \
    "$TABLE_DIAGNOSTICS_REQUIRED" \
    "$PROTOCOL" "$EVIDENCE_CLASS" "$ROUNDS_PER_BATCH" "$DEVICE_BRAND" "$DEVICE_MODEL" \
    "$GIT_COMMIT" "$SOURCE_IDENTITY" > "$OUTPUT_DIR/environment/run-config.tsv"

capture_run_state() {
    local run_dir="$1"
    local phase="$2"
    local status=0
    "${ADB[@]}" shell dumpsys display > "$run_dir/display-$phase.txt" || status=$?
    "${ADB[@]}" shell settings get system min_refresh_rate > "$run_dir/min-refresh-$phase.txt" ||
        status=$?
    "${ADB[@]}" shell settings get system peak_refresh_rate > "$run_dir/peak-refresh-$phase.txt" ||
        status=$?
    read_thermal_status "$run_dir/thermal-$phase.txt" || status=$?
    return "$status"
}

run_invocation() {
    local sequence="$1"
    local batch="$2"
    local round_number="$3"
    local pair="$4"
    local gate="$5"
    local variant="$6"
    local method="$7"
    local manifest_path="${8:-$MANIFEST}"
    local run_root="${9:-runs}"
    local relative_dir="$run_root/batch-$batch/round-$(printf '%02d' "$round_number")/$pair/$variant"
    local run_dir="$OUTPUT_DIR/$relative_dir"
    mkdir -p "$run_dir"
    python3 "$VALIDATOR" check-source \
        --repo "$REPO_ROOT" \
        --exclude "$OUTPUT_DIR" \
        --expected "$SOURCE_IDENTITY" >/dev/null
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' \
        "$sequence" "$batch" "$round_number" "$pair" "$gate" "$variant" "$method" \
        "$relative_dir" "$GIT_COMMIT" "$SOURCE_IDENTITY" "$PROTOCOL" "$EVIDENCE_CLASS" >> "$manifest_path"

    capture_run_state "$run_dir" before ||
        fail "pre-run environment qualification failed for $pair/$variant"
    "${ADB[@]}" shell rm -f "$APP_RESULT_PATH"
    "${ADB[@]}" shell rm -rf "$DEVICE_OUTPUT_DIR"
    set +e
    "${ADB[@]}" shell am instrument -w -r \
        -e class "$TEST_CLASS#$method" \
        -e csm.refreshMode "$REFRESH_MODE" \
        -e csm.iterations 1 \
        -e csm.precompiled true \
        -e androidx.benchmark.enabledRules Macrobenchmark \
        -e androidx.benchmark.output.enable true \
        -e androidx.benchmark.output.payload.batch "$batch" \
        -e androidx.benchmark.output.payload.round "$round_number" \
        -e androidx.benchmark.output.payload.pair "$pair" \
        -e androidx.benchmark.output.payload.gate "$gate" \
        -e androidx.benchmark.output.payload.variant "$variant" \
        -e androidx.benchmark.output.payload.method "$method" \
        -e androidx.benchmark.output.payload.refresh "$REFRESH_MODE" \
        -e androidx.benchmark.output.payload.gitCommit "$GIT_COMMIT" \
        -e androidx.benchmark.output.payload.sourceIdentity "$SOURCE_IDENTITY" \
        -e androidx.benchmark.output.payload.protocol "$PROTOCOL" \
        -e androidx.benchmark.output.payload.evidenceClass "$EVIDENCE_CLASS" \
        "$TEST_PACKAGE/$RUNNER" | tee "$run_dir/instrumentation.txt"
    local instrumentation_status="${PIPESTATUS[0]}"
    "${ADB[@]}" exec-out cat "$APP_RESULT_PATH" > "$run_dir/app-result.json"
    local app_result_status="$?"
    "${ADB[@]}" pull "$DEVICE_OUTPUT_DIR/." "$run_dir/androidx-output" > "$run_dir/adb-pull.txt"
    local androidx_pull_status="$?"
    capture_run_state "$run_dir" after
    local environment_status="$?"
    python3 "$VALIDATOR" check-source \
        --repo "$REPO_ROOT" \
        --exclude "$OUTPUT_DIR" \
        --expected "$SOURCE_IDENTITY" > "$run_dir/source-identity-after.txt" 2>&1
    local source_identity_status="$?"
    set -e

    [[ "$instrumentation_status" -eq 0 ]] || fail "instrumentation command failed for $pair/$variant"
    [[ "$source_identity_status" -eq 0 ]] ||
        fail "source identity changed while running $pair/$variant"
    [[ "$environment_status" -eq 0 ]] ||
        fail "post-run environment qualification failed for $pair/$variant"
    [[ "$app_result_status" -eq 0 && -s "$run_dir/app-result.json" ]] ||
        fail "app telemetry is missing for $pair/$variant; instrumentation output and environment were preserved"
    [[ "$androidx_pull_status" -eq 0 && -d "$run_dir/androidx-output" ]] ||
        fail "AndroidX benchmark evidence pull failed for $pair/$variant"
    python3 "$VALIDATOR" validate-run \
        --root "$OUTPUT_DIR" \
        --run-dir "$run_dir" \
        --refresh "$REFRESH_MODE" \
        --sequence "$sequence" \
        --batch "$batch" \
        --round "$round_number" \
        --pair "$pair" \
        --gate "$gate" \
        --variant "$variant" \
        --method "$method" \
        --git-commit "$GIT_COMMIT" \
        --source-identity "$SOURCE_IDENTITY" \
        --protocol "$PROTOCOL" \
        --evidence-class "$EVIDENCE_CLASS"
}

run_recorded_diagnostic() {
    local attribution_mode="$1"
    local method="$2"
    local relative_dir="diagnostics/active-band-recorded-10k-$attribution_mode-observer-on"
    local summary_relative="diagnostic-$attribution_mode-summary.json"
    local run_dir="$OUTPUT_DIR/$relative_dir"
    mkdir -p "$run_dir"
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' \
        "$method" "$relative_dir" "$summary_relative" "$attribution_mode" \
        "$GIT_COMMIT" "$SOURCE_IDENTITY" "$PROTOCOL" "$EVIDENCE_CLASS" >> \
        "$OUTPUT_DIR/diagnostic-manifest.tsv"

    python3 "$VALIDATOR" check-source \
        --repo "$REPO_ROOT" \
        --exclude "$OUTPUT_DIR" \
        --expected "$SOURCE_IDENTITY" >/dev/null
    capture_run_state "$run_dir" before || fail "pre-run diagnostic environment qualification failed"
    "${ADB[@]}" shell rm -f "$APP_RESULT_PATH"
    "${ADB[@]}" shell rm -rf "$DEVICE_OUTPUT_DIR"
    set +e
    "${ADB[@]}" shell am instrument -w -r \
        -e class "$TEST_CLASS#$method" \
        -e csm.refreshMode "$REFRESH_MODE" \
        -e csm.iterations 1 \
        -e csm.precompiled true \
        -e androidx.benchmark.enabledRules Macrobenchmark \
        -e androidx.benchmark.output.enable true \
        -e androidx.benchmark.output.payload.diagnostic "active-band-recorded-10k-$attribution_mode-observer-on" \
        -e androidx.benchmark.output.payload.method "$method" \
        -e androidx.benchmark.output.payload.refresh "$REFRESH_MODE" \
        -e androidx.benchmark.output.payload.gitCommit "$GIT_COMMIT" \
        -e androidx.benchmark.output.payload.sourceIdentity "$SOURCE_IDENTITY" \
        -e androidx.benchmark.output.payload.protocol "$PROTOCOL" \
        -e androidx.benchmark.output.payload.evidenceClass "$EVIDENCE_CLASS" \
        "$TEST_PACKAGE/$RUNNER" | tee "$run_dir/instrumentation.txt"
    local instrumentation_status="${PIPESTATUS[0]}"
    "${ADB[@]}" exec-out cat "$APP_RESULT_PATH" > "$run_dir/app-result.json"
    local app_result_status="$?"
    "${ADB[@]}" pull "$DEVICE_OUTPUT_DIR/." "$run_dir/androidx-output" > "$run_dir/adb-pull.txt"
    local androidx_pull_status="$?"
    capture_run_state "$run_dir" after
    local environment_status="$?"
    python3 "$VALIDATOR" check-source \
        --repo "$REPO_ROOT" \
        --exclude "$OUTPUT_DIR" \
        --expected "$SOURCE_IDENTITY" > "$run_dir/source-identity-after.txt" 2>&1
    local source_identity_status="$?"
    set -e

    [[ "$instrumentation_status" -eq 0 ]] || fail "recorded telemetry diagnostic instrumentation failed"
    [[ "$source_identity_status" -eq 0 ]] || fail "source identity changed during recorded telemetry diagnostic"
    [[ "$environment_status" -eq 0 ]] || fail "post-run diagnostic environment qualification failed"
    [[ "$app_result_status" -eq 0 && -s "$run_dir/app-result.json" ]] ||
        fail "recorded diagnostic app telemetry is missing; instrumentation evidence was preserved"
    [[ "$androidx_pull_status" -eq 0 && -d "$run_dir/androidx-output" ]] ||
        fail "recorded diagnostic AndroidX evidence pull failed"
    python3 "$VALIDATOR" validate-diagnostic \
        --run-dir "$run_dir" \
        --refresh "$REFRESH_MODE" \
        --method "$method" \
        --git-commit "$GIT_COMMIT" \
        --source-identity "$SOURCE_IDENTITY" \
        --protocol "$PROTOCOL" \
        --evidence-class "$EVIDENCE_CLASS" \
        --attribution-mode "$attribution_mode" \
        --summary "$OUTPUT_DIR/$summary_relative"
}

run_table_diagnostic() {
    local pair="$1"
    local gate="$2"
    local method="$3"
    local relative_dir="diagnostics/$pair-telemetry-on"
    local summary_relative="diagnostic-$pair-summary.json"
    local run_dir="$OUTPUT_DIR/$relative_dir"
    mkdir -p "$run_dir"
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' \
        "$pair" "$gate" "$method" "$relative_dir" "$summary_relative" \
        "$GIT_COMMIT" "$SOURCE_IDENTITY" "$PROTOCOL" "$EVIDENCE_CLASS" >> \
        "$OUTPUT_DIR/table-diagnostic-manifest.tsv"

    python3 "$VALIDATOR" check-source \
        --repo "$REPO_ROOT" \
        --exclude "$OUTPUT_DIR" \
        --expected "$SOURCE_IDENTITY" >/dev/null
    capture_run_state "$run_dir" before || fail "pre-run table diagnostic qualification failed"
    "${ADB[@]}" shell rm -f "$APP_RESULT_PATH"
    "${ADB[@]}" shell rm -rf "$DEVICE_OUTPUT_DIR"
    set +e
    "${ADB[@]}" shell am instrument -w -r \
        -e class "$TEST_CLASS#$method" \
        -e csm.refreshMode "$REFRESH_MODE" \
        -e csm.iterations 1 \
        -e csm.precompiled true \
        -e androidx.benchmark.enabledRules Macrobenchmark \
        -e androidx.benchmark.output.enable true \
        -e androidx.benchmark.output.payload.diagnostic "table-$pair-telemetry-on" \
        -e androidx.benchmark.output.payload.pair "$pair" \
        -e androidx.benchmark.output.payload.gate "$gate" \
        -e androidx.benchmark.output.payload.method "$method" \
        -e androidx.benchmark.output.payload.refresh "$REFRESH_MODE" \
        -e androidx.benchmark.output.payload.gitCommit "$GIT_COMMIT" \
        -e androidx.benchmark.output.payload.sourceIdentity "$SOURCE_IDENTITY" \
        -e androidx.benchmark.output.payload.protocol "$PROTOCOL" \
        -e androidx.benchmark.output.payload.evidenceClass "$EVIDENCE_CLASS" \
        "$TEST_PACKAGE/$RUNNER" | tee "$run_dir/instrumentation.txt"
    local instrumentation_status="${PIPESTATUS[0]}"
    "${ADB[@]}" exec-out cat "$APP_RESULT_PATH" > "$run_dir/app-result.json"
    local app_result_status="$?"
    "${ADB[@]}" pull "$DEVICE_OUTPUT_DIR/." "$run_dir/androidx-output" > "$run_dir/adb-pull.txt"
    local androidx_pull_status="$?"
    capture_run_state "$run_dir" after
    local environment_status="$?"
    python3 "$VALIDATOR" check-source \
        --repo "$REPO_ROOT" \
        --exclude "$OUTPUT_DIR" \
        --expected "$SOURCE_IDENTITY" > "$run_dir/source-identity-after.txt" 2>&1
    local source_identity_status="$?"
    set -e

    [[ "$instrumentation_status" -eq 0 ]] || fail "table telemetry diagnostic instrumentation failed for $pair"
    [[ "$source_identity_status" -eq 0 ]] || fail "source identity changed during table diagnostic $pair"
    [[ "$environment_status" -eq 0 ]] || fail "post-run table diagnostic qualification failed for $pair"
    [[ "$app_result_status" -eq 0 && -s "$run_dir/app-result.json" ]] ||
        fail "table diagnostic app telemetry is missing for $pair; instrumentation evidence was preserved"
    [[ "$androidx_pull_status" -eq 0 && -d "$run_dir/androidx-output" ]] ||
        fail "table diagnostic AndroidX evidence pull failed for $pair"
    python3 "$VALIDATOR" validate-table-diagnostic \
        --run-dir "$run_dir" \
        --refresh "$REFRESH_MODE" \
        --pair "$pair" \
        --gate "$gate" \
        --method "$method" \
        --git-commit "$GIT_COMMIT" \
        --source-identity "$SOURCE_IDENTITY" \
        --protocol "$PROTOCOL" \
        --evidence-class "$EVIDENCE_CLASS" \
        --summary "$OUTPUT_DIR/$summary_relative"
}

run_attribution_probe() {
    local attribution_manifest="$OUTPUT_DIR/attribution-manifest.tsv"
    printf '%b\n' "$MANIFEST_HEADER" > "$attribution_manifest"
    local attribution_sequence=0
    local variants method pair gate reference_method promotion_method direct_method
    local attribution_cases=(
        "recorded-attribution-integrated-1k|integrated|oneK_singleBlock_chunk1_interval8_referenceDraw_observerOff|oneK_singleBlock_chunk1_interval8_recordedDraw_observerOff|oneK_singleBlock_chunk1_interval8_recordedDrawDirect_observerOff"
        "recorded-attribution-integrated-10k|integrated|tenK_multiBlock_chunk16_interval16_referenceDraw_observerOff|tenK_multiBlock_chunk16_interval16_recordedDraw_observerOff|tenK_multiBlock_chunk16_interval16_recordedDrawDirect_observerOff"
    )
    for batch in A B; do
        for round_number in 1 2 3; do
            for attribution_case in "${attribution_cases[@]}"; do
                IFS='|' read -r pair gate reference_method promotion_method direct_method <<< \
                    "$attribution_case"
                if [[ "$batch" == "A" ]]; then
                    variants=(reference promotion direct)
                else
                    variants=(direct promotion reference)
                fi
                for variant in "${variants[@]}"; do
                    case "$variant" in
                        reference) method="$reference_method" ;;
                        promotion) method="$promotion_method" ;;
                        direct) method="$direct_method" ;;
                        *) fail "unknown attribution probe variant: $variant" ;;
                    esac
                    attribution_sequence=$((attribution_sequence + 1))
                    run_invocation \
                        "$attribution_sequence" "$batch" "$round_number" \
                        "$pair" "$gate" "$variant" "$method" \
                        "$attribution_manifest" "attribution-runs"
                done
            done
        done
    done
    python3 "$VALIDATOR" validate-attribution \
        --root "$OUTPUT_DIR" \
        --refresh "$REFRESH_MODE" \
        --git-commit "$GIT_COMMIT" \
        --source-identity "$SOURCE_IDENTITY" \
        --summary "$OUTPUT_DIR/attribution-summary.json"
}

sequence=0
for batch in A B; do
    round_number=1
    while [[ "$round_number" -le "$ROUNDS_PER_BATCH" ]]; do
        for case_entry in "${CASES[@]}"; do
            IFS='|' read -r pair gate reference_method candidate_method <<< "$case_entry"
            if [[ "$batch" == "A" ]]; then
                variants=(reference candidate)
            else
                variants=(candidate reference)
            fi
            for variant in "${variants[@]}"; do
                method="$reference_method"
                [[ "$variant" == "candidate" ]] && method="$candidate_method"
                sequence=$((sequence + 1))
                run_invocation "$sequence" "$batch" "$round_number" "$pair" "$gate" "$variant" "$method"
            done
        done
        round_number=$((round_number + 1))
    done
done

if [[ "$PROTOCOL" == "probe" && ( "$SUITE" == "active-band" || "$SUITE" == "all" ) ]]; then
    run_attribution_probe
fi

if [[ "$DIAGNOSTICS_REQUIRED" == true ]]; then
    printf 'method\trun_dir\tsummary_path\tattribution_mode\tgit_commit\tsource_identity\tprotocol\tevidence_class\n' \
        > "$OUTPUT_DIR/diagnostic-manifest.tsv"
    run_recorded_diagnostic \
        promotion "drawOnly_tenK_recordedDraw_observerOnDiagnostic"
    if [[ "$PROTOCOL" == "probe" ]]; then
        run_recorded_diagnostic \
            direct "drawOnly_tenK_recordedDrawDirect_observerOnDiagnostic"
    fi
fi

if [[ "$TABLE_DIAGNOSTICS_REQUIRED" == true ]]; then
    printf 'pair\tgate\tmethod\trun_dir\tsummary_path\tgit_commit\tsource_identity\tprotocol\tevidence_class\n' \
        > "$OUTPUT_DIR/table-diagnostic-manifest.tsv"
    run_table_diagnostic \
        "table-500-first" "table-first" \
        "table500_visibleRows_sourceToPresented_observerOnDiagnostic"
    run_table_diagnostic \
        "table-500-horizontal" "table-horizontal" \
        "table500_visibleRows_horizontalScroll_observerOnDiagnostic"
fi

python3 "$VALIDATOR" check-source \
    --repo "$REPO_ROOT" \
    --exclude "$OUTPUT_DIR" \
    --expected "$SOURCE_IDENTITY" \
    --output-dir "$OUTPUT_DIR/source-identity-after" >/dev/null

python3 "$VALIDATOR" validate-gate \
    --root "$OUTPUT_DIR" \
    --refresh "$REFRESH_MODE" \
    --summary "$OUTPUT_DIR/gate-summary.json"

python3 "$VALIDATOR" check-source \
    --repo "$REPO_ROOT" \
    --exclude "$OUTPUT_DIR" \
    --expected "$SOURCE_IDENTITY" \
    --output-dir "$OUTPUT_DIR/source-identity-final" >/dev/null

if [[ "$PROTOCOL" == "formal" ]]; then
    echo "Formal evidence passed: $OUTPUT_DIR/gate-summary.json"
else
    echo "Probe validated (probe-only; not formal promotion evidence): $OUTPUT_DIR/gate-summary.json"
fi
if [[ "$DIAGNOSTICS_REQUIRED" == true ]]; then
    echo "Required observer-on diagnostics validated under: $OUTPUT_DIR"
fi
if [[ "$TABLE_DIAGNOSTICS_REQUIRED" == true ]]; then
    echo "Required table telemetry-on diagnostics validated under: $OUTPUT_DIR"
fi
