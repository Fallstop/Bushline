#!/bin/sh
# One measured pan session for docs/elevation-profiles.md.
# usage: frame_session.sh <agent-device> <serial> <out.log>
# The app must already be open at the camera to measure; debug build (FrameStats).
set -e
AD=$1; SERIAL=$2; OUT=$3
adb -s "$SERIAL" shell setprop log.tag.FrameStats DEBUG
pan() { for d in "300 1200 800 1200" "800 1200 300 1200" "540 800 540 1400" "540 1400 540 800"; do
  # shellcheck disable=SC2086
  "$AD" swipe $d >/dev/null 2>&1; sleep 1; done; }
pan; pan                       # warm-up: load every tile the measured round will touch
adb -s "$SERIAL" logcat -c
pan; pan; pan
adb -s "$SERIAL" logcat -d -s FrameStats:D | grep ' f ' > "$OUT"
adb -s "$SERIAL" shell dumpsys meminfo nz.bushline.app | grep -E "TOTAL PSS|Graphics:" >> "$OUT"
