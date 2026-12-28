#!/bin/sh
# Builds the test library for this machine and runs it under the checks of a Java virtual machine: $JAVA_HOME's, or the one on
# the path. `blood` must be on the path as well.
set -eu
cd "$(dirname "$0")"
java=${JAVA_HOME:+$JAVA_HOME/bin/}
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
(cd ../.. && blood build app.jvm --release --emit cdylib -o "$out/libjnitest.so")
"${java}javac" -d "$out" JniTest.java
# The checks print what the library did wrong and go on, so silence is what is wanted.
"${java}java" -Xcheck:jni -cp "$out" JniTest "$out/libjnitest.so" > "$out/said" 2>&1 || { cat "$out/said"; exit 1; }
cat "$out/said"
if grep -Eq 'WARNING|FATAL' "$out/said"; then exit 1; fi
