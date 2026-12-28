#!/bin/sh
# Builds the vector Topo layer (toporender/crates/topo-android) for the app,
# into build/native-topo/jniLibs, which the app packages. Output stays out of git.
#   arm64-v8a  phones: libbushline_topo.so and the Blood renderer it draws with,
#              libbushline_topo_blood.so (toporender/blood/app)
#   x86_64     emulators: libbushline_topo.so with the Rust renderer built in, as
#              Blood does not compile for Android on x86_64
# Usage: tooling/topo/build.sh [arm64-v8a|x86_64]...   (both by default)
# TOPO_RENDERER=rust builds arm64-v8a with the Rust renderer too, to compare.
set -eu
root=$(cd "$(dirname "$0")/../.." && pwd)
ndk="${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/28.2.13676358"
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
[ -x "$bin/llvm-strip" ] || { echo "Install NDK 28.2.13676358 with sdkmanager" >&2; exit 1; }
[ $# -gt 0 ] || set -- arm64-v8a x86_64
out="$root/build/native-topo"
symbols="$out/symbols/arm64-v8a"

build_blood() {
    PATH="$("$root/tooling/blood.sh"):$PATH"
    mkdir -p "$symbols"
    # `generic`, as the oldest phones that run the app lack the dot product instructions. An empty store,
    # as what an edited tree's store holds changes the code that is made: a release must not depend on it.
    # Without --lto full the smallest functions of the hottest loops are called, not inlined, wherever the
    # compiler happens to put them in another unit.
    store="$out/blood-store"
    rm -rf "$store"
    (cd "$root/toporender/blood" && ANDROID_NDK_HOME="$ndk" BLOOD_CPU=generic blood build app --release --lto full --symbols \
        --db "$store" --target android-arm64 --emit cdylib -o "$symbols/libbushline_topo_blood.so")
    rm -rf "$store"
    # The linker's build ID also covers the symbols, which name the folder it was built in. That of the library without
    # them takes its place, so the same source gives the same library anywhere.
    "$bin/llvm-strip" -o "$symbols/code.so" "$symbols/libbushline_topo_blood.so"
    python3 - "$symbols/code.so" "$symbols/libbushline_topo_blood.so" <<'ID'
import hashlib, struct, sys
head = struct.pack("<III4s", 4, 20, 3, b"GNU\0")
stripped, library = (open(name, "r+b") for name in sys.argv[1:])
code = bytearray(stripped.read())
at = code.index(head) + len(head)
code[at:at + 20] = bytes(20)
library.seek(library.read().index(head) + len(head))
library.write(hashlib.sha1(code).digest())
ID
    rm "$symbols/code.so"
}

cd "$root/toporender"
for abi in "$@"; do
    case "$abi" in
        arm64-v8a) triple=aarch64-linux-android renderer="${TOPO_RENDERER:-blood}" ;;
        x86_64) triple=x86_64-linux-android renderer=rust ;;
        *) echo "Unknown ABI $abi" >&2; exit 1 ;;
    esac
    libs="$out/jniLibs/$abi"
    rm -rf "$libs"
    mkdir -p "$libs"
    env=$(echo "$triple" | tr '[:lower:]-' '[:upper:]_')
    under=$(echo "$triple" | tr - _)
    # API 33 is the app's minSdk.
    export "CARGO_TARGET_${env}_LINKER=$bin/${triple}33-clang" "CC_${under}=$bin/${triple}33-clang" "AR_${under}=$bin/llvm-ar"
    # 16 KiB pages, as Android 15 devices require. The build ID lets a profile or a crash dump from the
    # stripped library be matched to the unstripped one under toporender/target.
    export "CARGO_TARGET_${env}_RUSTFLAGS=-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,--build-id=sha1"
    case "$renderer" in
        blood)
            build_blood
            "$bin/llvm-strip" -o "$libs/libbushline_topo_blood.so" "$symbols/libbushline_topo_blood.so"
            TOPO_BLOOD_DIR="$symbols" cargo build --release -p topo-android --no-default-features --target "$triple"
            ;;
        rust) cargo build --release -p topo-android --target "$triple" ;;
        *) echo "Unknown renderer $renderer" >&2; exit 1 ;;
    esac
    "$bin/llvm-strip" -o "$libs/libbushline_topo.so" "${CARGO_TARGET_DIR:-target}/$triple/release/libbushline_topo.so"
    ls -l "$libs"
done
