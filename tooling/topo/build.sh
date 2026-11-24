#!/bin/sh
# Builds the vector Topo layer (toporender/crates/topo-android) for the app:
# libbushline_topo.so for phones (arm64-v8a) and emulators (x86_64), written
# to build/native-topo/jniLibs, which the app packages. Output stays out of git.
# Usage: tooling/topo/build.sh [arm64-v8a|x86_64]...   (both by default)
set -eu
root=$(cd "$(dirname "$0")/../.." && pwd)
ndk="${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/28.2.13676358"
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
[ -x "$bin/llvm-strip" ] || { echo "Install NDK 28.2.13676358 with sdkmanager" >&2; exit 1; }
[ $# -gt 0 ] || set -- arm64-v8a x86_64
cd "$root/toporender"
for abi in "$@"; do
    case "$abi" in
        arm64-v8a) triple=aarch64-linux-android ;;
        x86_64) triple=x86_64-linux-android ;;
        *) echo "Unknown ABI $abi" >&2; exit 1 ;;
    esac
    env=$(echo "$triple" | tr '[:lower:]-' '[:upper:]_')
    under=$(echo "$triple" | tr - _)
    # API 33 is the app's minSdk.
    export "CARGO_TARGET_${env}_LINKER=$bin/${triple}33-clang" "CC_${under}=$bin/${triple}33-clang" "AR_${under}=$bin/llvm-ar"
    # 16 KiB pages, as Android 15 devices require. The build ID lets a profile or a crash dump from the
    # stripped library be matched to the unstripped one under toporender/target.
    export "CARGO_TARGET_${env}_RUSTFLAGS=-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,--build-id=sha1"
    cargo build --release -p topo-android --target "$triple"
    mkdir -p "$root/build/native-topo/jniLibs/$abi"
    "$bin/llvm-strip" -o "$root/build/native-topo/jniLibs/$abi/libbushline_topo.so" "target/$triple/release/libbushline_topo.so"
    ls -l "$root/build/native-topo/jniLibs/$abi/libbushline_topo.so"
done
