#!/usr/bin/env bash
# A/B benchmark of tile server binaries over one store, which is only read.
#
#   BUSHLINE_DATA_DIR=<store> tileserver/scripts/bench.sh base=/path/to/old new=target/release/bushline-tiles
#
# Each binary is started on its own loopback port. Passes alternate between the binaries so
# that drifting machine load hits both alike. BENCH_MODE=cold restarts the server and drops
# the sampled archives from the page cache before every pass. BENCH_URLS replays a prepared
# request list instead of sampling one.
set -euo pipefail
: "${BUSHLINE_DATA_DIR:?Set BUSHLINE_DATA_DIR to the store to read}"
here="$(cd "$(dirname "$0")/.." && pwd)"
out="${BENCH_OUT:-$(mktemp -d)}"
mode="${BENCH_MODE:-warm}"
rounds="${BENCH_ROUNDS:-3}"
port="${BENCH_PORT:-18100}"
read -r -a load_args <<<"${BENCH_LOAD_ARGS:---concurrency 16}"
mkdir -p "$out"
cargo build --locked --release --manifest-path "$here/Cargo.toml" --example sample --example load >&2
target="${CARGO_TARGET_DIR:-$here/target}"
sample="$target/release/examples/sample"
load="$target/release/examples/load"
if [ -n "${BENCH_URLS:-}" ]; then
  # A prepared list, for example archive downloads; cold mode then needs BENCH_OBJECTS too.
  cp "$BENCH_URLS" "$out/requests.txt"
  cp "${BENCH_OBJECTS:-/dev/null}" "$out/objects.txt"
else
  "$sample" "$BUSHLINE_DATA_DIR" --viewports "${BENCH_VIEWPORTS:-3000}" --seed "${BENCH_SEED:-1}" \
    --out "$out/requests.txt" --objects "$out/objects.txt" >&2
fi

declare -A binary pid listen
names=()
start() {
  RUST_LOG="${RUST_LOG:-info}" "${binary[$1]}" serve --listen "${listen[$1]}" >"$out/$1.log" 2>&1 &
  pid[$1]=$!
  for _ in $(seq 50); do
    curl -fsS -o /dev/null "http://${listen[$1]}/healthz" 2>/dev/null && return
    sleep 0.1
  done
  echo "server $1 did not become healthy; see $out/$1.log" >&2
  exit 1
}
stop_all() { for n in "${names[@]}"; do kill "${pid[$n]:-}" 2>/dev/null || true; done; }
trap stop_all EXIT
for pair in "$@"; do
  name="${pair%%=*}"
  binary[$name]="$(realpath "${pair#*=}")"
  listen[$name]="127.0.0.1:$((port + ${#names[@]}))"
  names+=("$name")
  start "$name"
  [ "$mode" = cold ] || "$load" "http://${listen[$name]}" --urls "$out/requests.txt" "${load_args[@]}" >/dev/null
done
for round in $(seq "$rounds"); do
  for name in "${names[@]}"; do
    if [ "$mode" = cold ]; then
      kill "${pid[$name]}" && wait "${pid[$name]}" 2>/dev/null || true
      start "$name"
      "$here/scripts/evict-page-cache.py" "$out/objects.txt" >/dev/null
    fi
    "$load" "http://${listen[$name]}" --urls "$out/requests.txt" "${load_args[@]}" \
      --server-pid "${pid[$name]}" --out "$out/$name-$mode-$round.json" \
      --label "$name, $mode, load average $(cut -d' ' -f1 /proc/loadavg)" |
      python3 -c '
import json, sys
d = json.loads(sys.stdin.read()); m = d["milliseconds"]; s = d["server"] or {}
print("%-28s %7.0f req/s  %5.0f MB/s  p50 %.3f  p99 %.3f  p99.9 %.3f ms  server CPU %.0f us/req  RSS %d MiB  errors %d" % (
    d["label"][:28], d["requestsPerSecond"], d["megabytesPerSecond"], m["p50"], m["p99"], m["p999"],
    s.get("cpuMicrosecondsPerRequest", 0), (s.get("residentKiB") or 0) // 1024, d["errors"]))'
  done
done
echo "results: $out" >&2
