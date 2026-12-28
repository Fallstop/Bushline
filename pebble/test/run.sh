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

# Once with checks, and once as it is built for the watch: some mistakes only show in one of the two.
# The watch reads and writes two bytes anywhere, and gcc shifts numbers below 0 as one expects.
checked="-g -fsanitize=address,undefined -fno-sanitize=alignment,shift -fno-sanitize-recover=all"
plain=-Wno-maybe-uninitialized
# test/pebble.h stands in for the watch, and link/pebble.h for its messages too. link/phone.c is who they go to.
linked="-Ilink -DPHONE_APP -Wno-unused-parameter"
compile() {
  flags=$2 kind=$1 xargs -P 8 -I '{}' sh -c '
    gcc -std=gnu11 -O2 -Wall -Wextra -Werror $flags -I. -c "$1" -o "$out/$kind/$(basename "$1" .c).o"' _ '{}'
}
build() {
  mkdir -p "$out/$1"
  printf '%s\n' ../common/c/*.c trig.c sim.c pebble.c | grep -v /link.c | compile "$1" "$2"
  printf '%s\n' link/phone.c ../common/c/link.c ../app/src/c/fetch.c ../app/src/c/keep.c ../app/src/c/ask.c \
    ../app/src/c/places.c link/preview.c | compile "$1" "$2 $linked"
  # From an archive, a test only needs what it uses to have built.
  ar rcs "$out/$1/common.a" "$out/$1"/*.o
}
export out checked plain linked
build checked "$checked"
build plain "$plain"
for t in "$@"; do printf '%s\n' "$t checked" "$t plain"; done | xargs -P 6 -L 1 sh -c '
  [ "$2" = checked ] && flags=$checked || flags=$plain
  grep -q "#include \"link/" "$1_test.c" && flags="$flags $linked"
  gcc -std=gnu11 -O2 -Wall -Wextra -Werror $flags -I. "$1_test.c" "$out/$2/common.a" -lm -o "$out/$2/$1" && "$out/$2/$1" >"$out/$2/$1.log" 2>&1
  code=$?
  # Several cats at once write over one another in a file.
  [ "$2" = plain ] && [ $code -eq 0 ] || printf "%s\n" "$(cat "$out/$2/$1.log" 2>/dev/null)"
  [ $code -eq 0 ] || { echo "$1, $2: FAILED"; exit 1; }' _
