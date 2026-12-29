#!/bin/sh
# Builds the app's vector Topo library, libbushline_topo.so (toporender/blood/app), for arm64 phones, into build/native-topo:
#   jniLibs/arm64-v8a  what the app packages
#   symbols/arm64-v8a  the same with its symbols and the same build ID, for profiles and crash dumps
# Output stays out of git. There is no library for x86_64, as Blood does not compile for Android on it.
# Usage: tooling/topo/build.sh
set -eu
root=$(cd "$(dirname "$0")/../.." && pwd)
ndk="${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/28.2.13676358"
bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
[ -x "$bin/llvm-strip" ] || { echo "Install NDK 28.2.13676358 with sdkmanager" >&2; exit 1; }
[ $# -eq 0 ] || { sed -n '2,6s/^# //p' "$0" >&2; exit 1; }
out="$root/build/native-topo"
name=libbushline_topo.so
symbols="$out/symbols/arm64-v8a"
libs="$out/jniLibs/arm64-v8a"
PATH="$("$root/tooling/blood.sh"):$PATH"
# The compiler reads the packages of the whole workspace, whatever it builds. Those that are there already are only checked.
(cd "$root/toporender/blood" && blood pkg fetch)

# All of it, as the app packages whatever is there: also what an older recipe made.
rm -rf "$out"
mkdir -p "$symbols" "$libs"
# `generic`, as the oldest phones that run the app lack the dot product instructions. An empty store, as what an edited
# tree's store holds changes the code that is made: a release must not depend on it. Without --lto full the smallest
# functions of the hottest loops are called, not inlined, wherever the compiler happens to put them in another unit.
store="$out/blood-store"
(cd "$root/toporender/blood" && ANDROID_NDK_HOME="$ndk" BLOOD_CPU=generic blood build app --release --lto full --symbols \
    --db "$store" --target android-arm64 --emit cdylib -o "$symbols/$name")
rm -rf "$store"

# The linker's build ID also covers the symbols, which name the folder it was built in. That of the library without
# them takes its place, so the same source gives the same library anywhere.
"$bin/llvm-strip" -o "$symbols/code.so" "$symbols/$name"
python3 - "$symbols/code.so" "$symbols/$name" <<'ID'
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

# Kotlin finds its functions by name, and each only when it is first called.
kotlin="$root/androidApp/src/main/kotlin"
odd=$({
    (cd "$kotlin" && grep -r --include='*.kt' ' external .*fun ' .) | sed -E 's|^\./(.*)\.kt:.* fun ([A-Za-z]+)\(.*|Java/\1/\2|; s|/|_|g'
    "$bin/llvm-nm" --dynamic --defined-only "$symbols/$name" | sed -n 's/.* T Java_/Java_/p'
} | sort | uniq -u)
[ -z "$odd" ] || { echo "Only one of Kotlin and the library has:" "$odd" >&2; exit 1; }

"$bin/llvm-strip" -o "$libs/$name" "$symbols/$name"
ls -l "$libs"
