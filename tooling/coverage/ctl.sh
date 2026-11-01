#!/usr/bin/env bash
# Control the background coverage builder.
#   ctl.sh install          install/refresh the systemd user unit for this checkout
#   ctl.sh start|stop       start or stop the service (stop interrupts the current cell; it restarts cleanly)
#   ctl.sh pause|resume     soft pause between downloads/cells; the service keeps running
#   ctl.sh status           state, progress and recent log lines
#   ctl.sh queue PLAN...    replace the plan queue
set -euo pipefail
state="${BUSHLINE_COVERAGE_DIR:-$HOME/.local/share/bushline/coverage}"
unit=bushline-coverage.service
mkdir -p "$state/control"
case "${1:-status}" in
  install)
    repo="$(cd "$(dirname "$0")/../.." && pwd)"
    sed "s#@REPO@#$repo#g" "$(dirname "$0")/$unit" > "$HOME/.config/systemd/user/$unit"
    systemctl --user daemon-reload && systemctl --user enable "$unit" ;;
  start|stop) systemctl --user "$1" "$unit" ;;
  pause) touch "$state/control/pause"; echo "paused (takes effect before the next download or cell)" ;;
  resume) rm -f "$state/control/pause"; echo resumed ;;
  queue) shift; printf '%s\n' "$@" > "$state/control/queue"; cat "$state/control/queue" ;;
  status)
    systemctl --user --no-pager --lines=0 status "$unit" 2>/dev/null | head -3 || true
    [[ -f "$state/control/pause" ]] && echo "PAUSE SWITCH ON"
    cat "$state/status.json" 2>/dev/null || echo "no status yet"
    tail -n 5 "$state/logs/worker.jsonl" 2>/dev/null | cut -c1-220 || true ;;
  *) sed -n '2,8p' "$0"; exit 2 ;;
esac
