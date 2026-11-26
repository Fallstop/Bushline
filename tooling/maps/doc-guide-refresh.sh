#!/usr/bin/env bash
# Daily DOC alerts refresh (docs/doc-guide.md, "Refresh"): fetches DOC's three alert lists and replaces
# <store>/live/doc-alerts.json, which the tile server serves at /v1/live/doc-alerts.json. It never publishes
# a release. A failure before the file is replaced leaves it as it was; any failure exits non-zero.
set -euo pipefail
repo="$(cd -- "$(dirname -- "$0")/../.." && pwd)"
: "${BUSHLINE_DOC_GUIDE_DIR:?}" "${BUSHLINE_DATA_DIR:?}"
export BUSHLINE_DOC_GUIDE_DIR BUSHLINE_DATA_DIR
read -r -a extra <<<"${BUSHLINE_REFRESH_ARGS:-}"

log() { printf '%s doc-guide-refresh: %s\n' "$(date -u +%FT%TZ)" "$*" >&2; }
wrote=""  # set once this run holds the lock; another run's marker is not ours
on_exit() {
  local status=$?
  (( status == 0 )) && return
  if [[ -n $wrote && -e $wrote ]]; then log "failed ($status) after replacing the live alerts: $(<"$wrote")"
  else log "failed ($status); the live alerts were not changed"; fi
}
trap on_exit EXIT
# Without these, bash runs the EXIT trap with status 0 when systemd stops the unit.
trap 'exit 143' TERM
trap 'exit 130' INT

# Under the unit (which sets BUSHLINE_UNIT) the key comes only as a credential, never from the
# environment, where every child process would see it.
if [[ -n ${BUSHLINE_UNIT:-} ]]; then
  [[ -z ${DOC_API_KEY:-} ]] || { log "DOC_API_KEY is set in the unit; use LoadCredential=doc-api-key:<file>"; exit 1; }
  [[ -r ${CREDENTIALS_DIRECTORY:-}/doc-api-key ]] || { log "no doc-api-key credential"; exit 1; }
  export DOC_API_KEY_FILE="$CREDENTIALS_DIRECTORY/doc-api-key"
  # The home directory is read-only to the unit; uv only needs somewhere to take its lock.
  export UV_CACHE_DIR="$BUSHLINE_DOC_GUIDE_DIR/refresh/.uv-cache"
fi

mkdir -p "$BUSHLINE_DOC_GUIDE_DIR/refresh"
exec 9>"$BUSHLINE_DOC_GUIDE_DIR/refresh/.lock"
flock -n 9 || { log "another refresh is running"; exit 1; }
wrote="$BUSHLINE_DOC_GUIDE_DIR/refresh/.wrote"  # doc_guide_alerts.py writes it right after the rename
rm -f -- "$wrote"

# The pinned checkout's environment as it was synced; a refresh never installs anything.
uv run --offline --no-sync --project "$repo/tooling/maps" \
  python "$repo/tooling/maps/doc_guide_alerts.py" refresh "${extra[@]}" | while IFS= read -r line; do log "$line"; done
