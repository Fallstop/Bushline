#!/bin/sh
# Builds a debug APK of the Rust viewer with a pack bundled as an asset.
# Usage: android/build.sh <pack file>
set -eu
pack=$(realpath "${1:?usage: android/build.sh <pack file>}")
cd "$(dirname "$0")/.."
ndk=$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/ndk/* | sort -V | tail -1)
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
# arm64 for phones, x86_64 for emulators.
for pair in aarch64-linux-android:arm64-v8a x86_64-linux-android:x86_64; do
    triple=${pair%%:*} abi=${pair##*:}
    env=$(echo "$triple" | tr '[:lower:]-' '[:upper:]_')
    under=$(echo "$triple" | tr - _)
    export "CARGO_TARGET_${env}_LINKER=$bin/${triple}28-clang" "CC_${under}=$bin/${triple}28-clang" "AR_${under}=$bin/llvm-ar"
    cargo build --release -p topo-app --lib --target "$triple"
    mkdir -p "android/src/main/jniLibs/$abi"
    "$bin/llvm-strip" -o "android/src/main/jniLibs/$abi/libtopo_app.so" "target/$triple/release/libtopo_app.so"
done
mkdir -p android/src/main/assets
cp -f "$pack" android/src/main/assets/map.tpk
../gradlew -p android --quiet assembleDebug
ls -l android/build/outputs/apk/debug/*.apk
