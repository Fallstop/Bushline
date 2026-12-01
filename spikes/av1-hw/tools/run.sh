#!/usr/bin/env bash
# Runs one benchmark in BenchActivity (top-app cpuset, like a map in use) and prints its summary.
# Usage: [AV1_ACTIVITY=MapBenchActivity] tools/run.sh <label> [--es key value ...]
set -euo pipefail
label=$1; shift
dir=/sdcard/Android/data/nz.bushline.av1bench/files/results
adb shell rm -f "$dir/$label.json" "$dir/$label.error"
adb shell am start -W -S -n "nz.bushline.av1bench/.${AV1_ACTIVITY:-BenchActivity}" --es label "$label" "$@" >/dev/null
for _ in $(seq 1 3600); do
  if adb shell "test -f $dir/$label.json" 2>/dev/null; then break; fi
  if adb shell "test -f $dir/$label.error" 2>/dev/null; then adb shell cat "$dir/$label.error" | head -20; exit 1; fi
  sleep 1
done
mkdir -p "${AV1_RESULTS:-$HOME/.cache/bushline-av1/results}"
adb pull "$dir/$label.json" "${AV1_RESULTS:-$HOME/.cache/bushline-av1/results}/" >/dev/null
python3 -I "$(dirname "$0")/${AV1_SUMMARY:-summary.py}" "${AV1_RESULTS:-$HOME/.cache/bushline-av1/results}/$label.json"
