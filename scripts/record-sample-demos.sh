#!/usr/bin/env bash
set -euo pipefail

device_serial="${1:-3B15A200NEA00000}"
package_name="com.zhijian.composestreamingmarkdown"
activity_name="${package_name}/.MainActivity"
output_root="${2:-build/recordings}"
raw_root="${output_root}/raw"
final_root="${output_root}/final"
capture_seconds="${SAMPLE_CAPTURE_SECONDS:-11}"
trim_start_seconds="${SAMPLE_TRIM_START_SECONDS:-4.4}"
trim_duration_seconds="${SAMPLE_TRIM_DURATION_SECONDS:-10}"
playback_speed="${SAMPLE_PLAYBACK_SPEED:-Normal}"
max_file_size_bytes="${SAMPLE_MAX_FILE_SIZE_BYTES:-10485760}"

# OPPO ColorOS blocks `adb shell screenrecord`, so the release recordings use
# the system Screen recording Quick Settings tile. These coordinates target the
# release reference device (OPPO Find X8s, 1216 x 2640).
recorder_tile_x=1006
recorder_tile_y=2272
recorder_start_x=876
recorder_start_y=2434

demos=(
  streaming-fundamentals
  typography-theme
  compatibility
  lists-quotes
  code-blocks
  tables
  math
  images
  selection-copy
  long-plain
  long-rich
)

if [[ -n "${SAMPLE_DEMOS:-}" ]]; then
  IFS=',' read -r -a demos <<<"${SAMPLE_DEMOS}"
fi

mkdir -p "${raw_root}" "${final_root}"

for command_name in adb ffmpeg ffprobe; do
  command -v "${command_name}" >/dev/null || {
    echo "Missing required command: ${command_name}" >&2
    exit 1
  }
done

latest_recording_path() {
  adb -s "${device_serial}" shell content query \
    --uri content://media/external/video/media \
    --projection _id:_display_name:_data:date_added \
    | tail -n 1 \
    | sed -n 's/.*_data=\([^,]*\), date_added=.*/\1/p' \
    | tr -d '\r'
}

start_system_recording() {
  adb -s "${device_serial}" shell cmd statusbar expand-settings
  sleep 1
  adb -s "${device_serial}" shell input tap "${recorder_tile_x}" "${recorder_tile_y}"
  sleep 1
  adb -s "${device_serial}" shell input tap "${recorder_start_x}" "${recorder_start_y}"
  sleep 4
}

stop_system_recording() {
  adb -s "${device_serial}" shell cmd statusbar expand-settings
  sleep 1
  adb -s "${device_serial}" shell input tap "${recorder_tile_x}" "${recorder_tile_y}"
  sleep 2
}

original_peak_refresh="$(adb -s "${device_serial}" shell settings get system peak_refresh_rate | tr -d '\r')"
original_min_refresh="$(adb -s "${device_serial}" shell settings get system min_refresh_rate | tr -d '\r')"
original_app_locales="$(
  adb -s "${device_serial}" shell cmd locale get-app-locales "${package_name}" --user 0 \
    | sed -n 's/.*are \[\(.*\)\]/\1/p' \
    | tr -d '\r'
)"

restore_device() {
  if [[ "${original_peak_refresh}" == "null" ]]; then
    adb -s "${device_serial}" shell settings delete system peak_refresh_rate >/dev/null
  else
    adb -s "${device_serial}" shell settings put system peak_refresh_rate "${original_peak_refresh}" >/dev/null
  fi
  if [[ "${original_min_refresh}" == "null" ]]; then
    adb -s "${device_serial}" shell settings delete system min_refresh_rate >/dev/null
  else
    adb -s "${device_serial}" shell settings put system min_refresh_rate "${original_min_refresh}" >/dev/null
  fi
  if [[ -n "${original_app_locales}" ]]; then
    adb -s "${device_serial}" shell cmd locale set-app-locales "${package_name}" \
      --user 0 --locales "${original_app_locales}" >/dev/null
  else
    adb -s "${device_serial}" shell cmd locale set-app-locales "${package_name}" \
      --user 0 >/dev/null
  fi
}
trap restore_device EXIT

adb -s "${device_serial}" shell settings put system peak_refresh_rate 60.0 >/dev/null
adb -s "${device_serial}" shell settings put system min_refresh_rate 60.0 >/dev/null
adb -s "${device_serial}" shell cmd locale set-app-locales "${package_name}" \
  --user 0 --locales en-US >/dev/null

for demo_id in "${demos[@]}"; do
  raw_file="${raw_root}/${demo_id}.mp4"
  final_file="${final_root}/${demo_id}.mp4"

  before_recording="$(latest_recording_path)"
  adb -s "${device_serial}" shell am start -S -n "${activity_name}" >/dev/null
  sleep 1
  start_system_recording
  adb -s "${device_serial}" shell am start -S \
    -n "${activity_name}" \
    --es sample_demo_id "${demo_id}" \
    --es sample_playback_speed "${playback_speed}" \
    --ez sample_autoplay true >/dev/null
  sleep "${capture_seconds}"
  stop_system_recording

  device_file="$(latest_recording_path)"
  if [[ -z "${device_file}" || "${device_file}" == "${before_recording}" ]]; then
    echo "No new system recording was created for ${demo_id}" >&2
    exit 1
  fi
  adb -s "${device_serial}" pull "${device_file}" "${raw_file}" >/dev/null

  record_crf=27
  if [[ "${demo_id}" == long-* ]]; then
    record_crf=32
  fi

  ffmpeg -hide_banner -loglevel error -y \
    -ss "${trim_start_seconds}" \
    -t "${trim_duration_seconds}" \
    -i "${raw_file}" \
    -vf "crop=1080:2160:0:100,fps=30" \
    -an \
    -c:v libx264 \
    -preset medium \
    -crf "${record_crf}" \
    -pix_fmt yuv420p \
    -movflags +faststart \
    "${final_file}"

  ffprobe -v error \
    -select_streams v:0 \
    -show_entries stream=codec_name,width,height,pix_fmt,r_frame_rate \
    -show_entries format=duration,size \
    -of default=noprint_wrappers=1 \
    "${final_file}"

  file_size="$(stat -f '%z' "${final_file}")"
  if (( max_file_size_bytes > 0 && file_size > max_file_size_bytes )); then
    echo "Recording exceeds ${max_file_size_bytes} bytes: ${final_file}" >&2
    exit 1
  fi
done
