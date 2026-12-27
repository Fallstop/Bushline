#!/bin/sh
# Builds every C test here against ../common/c and runs them. A failing build or test fails this.
#   run.sh [name ...]     run.sh route follow
set -u
cd "$(dirname "$0")"
out=${TMPDIR:-/tmp}/bushline-pebble-test-$$
mkdir -p "$out"
trap 'rm -rf "$out"' EXIT
if [ $# -eq 0 ]; then
  for t in *_test.c; do set -- "$@" "${t%_test.c}"; done
fi

# The watch reads and writes two bytes anywhere, and gcc shifts numbers below 0 as one expects.
flags="-std=gnu11 -O2 -g -Wall -Wextra -Werror -fsanitize=address,undefined -fno-sanitize=alignment,shift -fno-sanitize-recover=all -I."
export out flags
# test/pebble.h stands in for the watch. The link needs a phone, and is not for here.
printf '%s\n' ../common/c/*.c trig.c sim.c pebble.c | grep -v /link.c | xargs -P 8 -I '{}' sh -c '
  gcc $flags -c "$1" -o "$out/$(basename "$1" .c).o"' _ '{}'
# From an archive, a test only needs what it uses to have built.
ar rcs "$out/common.a" "$out"/*.o
printf '%s\n' "$@" | xargs -P 6 -I '{}' sh -c '
  gcc $flags "$1_test.c" "$out/common.a" -lm -o "$out/$1" && "$out/$1" >"$out/$1.log" 2>&1
  code=$?
  # Several cats at once write over one another in a file.
  printf "%s\n" "$(cat "$out/$1.log" 2>/dev/null)"
  [ $code -eq 0 ] || { echo "$1: FAILED"; exit 1; }' _ '{}'
