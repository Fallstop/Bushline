#!/bin/sh
# Builds two libraries for this machine and calls them in a Java virtual machine with its checks on: $JAVA_HOME's, or the one on
# the path. The first is made for the tests, the second is the app's own. `blood` must be on the path as well.
set -eu
cd "$(dirname "$0")"
java=${JAVA_HOME:+$JAVA_HOME/bin/}
kotlin=$PWD/../../../../androidApp/src/main/kotlin/nz/bushline/app/topo
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
(cd ../.. && blood build app.jvm --release --emit cdylib -o "$out/libjnitest.so")
(cd ../.. && blood build app --release --emit cdylib -o "$out/libbushline_topo.so")
"${java}javac" -d "$out" JniTest.java Natives.java AppTest.java

# The checks print what a library did wrong and go on, so silence is what is wanted.
try() {
    "${java}java" -Xcheck:jni -cp "$out" "$@" > "$out/said" 2>&1 || { cat "$out/said"; exit 1; }
    if grep -Eq 'WARNING|FATAL' "$out/said"; then cat "$out/said"; exit 1; fi
    tail -n 1 "$out/said"
}
try JniTest "$out/libjnitest.so" "$out"
try nz.bushline.app.topo.AppTest "$out/libbushline_topo.so" "$out" "$kotlin"
