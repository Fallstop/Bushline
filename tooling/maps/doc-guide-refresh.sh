#!/usr/bin/env bash
# Daily DOC alerts refresh (docs/doc-guide.md, "Refresh"). Rebuilds guide-alerts against the live doc-guide
# build; when DOC's alerts changed, publishes a release with doc, places and doc-guide that retains the live
# one, then checks over HTTP that it serves the new alerts. A failure before the publish changes nothing; a
# failure after it puts the previous release pointer back. Either way it exits non-zero.
set -euo pipefail
repo="$(cd -- "$(dirname -- "$0")/../.." && pwd)"
: "${BUSHLINE_DOC_GUIDE_DIR:?}" "${BUSHLINE_DATA_DIR:?}" "${BUSHLINE_VERIFY_ORIGIN:?}"
: "${BUSHLINE_DOC_DATASET:?}" "${BUSHLINE_PLACES_DATASET:?}"
export BUSHLINE_DOC_GUIDE_DIR BUSHLINE_DATA_DIR
# Word splitting is intended: a trial passes its own publish command here.
read -r -a publish <<<"${BUSHLINE_PUBLISH_CMD:-$repo/tooling/coverage/run.sh publish}"
read -r -a extra <<<"${BUSHLINE_REFRESH_ARGS:-}"

log() { printf '%s doc-guide-refresh: %s\n' "$(date -u +%FT%TZ)" "$*" >&2; }
alerts() { uv run --project "$repo/tooling/maps" --locked python "$repo/tooling/maps/doc_guide_alerts.py" "$@"; }
current() { python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["release"])' "$BUSHLINE_DATA_DIR/current.json"; }

mkdir -p "$BUSHLINE_DOC_GUIDE_DIR/refresh"
exec 9>"$BUSHLINE_DOC_GUIDE_DIR/refresh/.lock"
flock -n 9 || { log "another refresh is running"; exit 1; }

line=$(alerts refresh --expect "$BUSHLINE_DOC_DATASET" --expect "$BUSHLINE_PLACES_DATASET" "${extra[@]}" | tail -n 1)
read -r outcome dir prev next <<<"$line"
if [[ $outcome == unchanged ]]; then
  log "unchanged: DOC's alerts match release $dir; nothing to publish"
  exit 0
fi
[[ $outcome =~ ^(changed|stale|forced)$ && -f $dir/dataset.json && -n $next ]] || { log "unexpected result: $line"; exit 1; }
log "$outcome: publishing $next (retaining $prev) from $dir"

switched=0
on_exit() {
  local status=$?
  if (( status != 0 && switched )); then
    if alerts restore "$dir/previous-current.json" "$next"; then log "put $prev back as the live release"
    else log "could not put $prev back; check $BUSHLINE_DATA_DIR/current.json by hand"; fi
  fi
  (( status == 0 )) || log "failed ($status)"
}
trap on_exit EXIT

cp -- "$BUSHLINE_DATA_DIR/current.json" "$dir/previous-current.json"
[[ $(current) == "$prev" ]] || { log "the live release changed during the refresh; not publishing"; exit 1; }
publish_status=0
"${publish[@]}" "$next" --retain "$prev" --dataset "$BUSHLINE_DOC_DATASET" \
  --dataset "$BUSHLINE_PLACES_DATASET" --dataset "$dir/dataset.json" || publish_status=$?
[[ $(current) == "$next" ]] && switched=1
(( publish_status == 0 )) || { log "publish failed ($publish_status)"; exit 1; }
(( switched )) || { log "publish finished but $next is not current"; exit 1; }
alerts verify --origin "$BUSHLINE_VERIFY_ORIGIN" --release "$next" "$dir"
ln -sfn -- "$dir" "$BUSHLINE_DOC_GUIDE_DIR/.published.tmp"
mv -Tf -- "$BUSHLINE_DOC_GUIDE_DIR/.published.tmp" "$BUSHLINE_DOC_GUIDE_DIR/published"
log "published $next; $BUSHLINE_DOC_GUIDE_DIR/published -> $dir"
