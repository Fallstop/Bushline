#!/bin/sh
# Prints the folder of the Blood compiler that toporender/blood is written for:
# that of `blood` on the PATH if it is the right version, else build/blood,
# where it is fetched first if it is not there yet:
#   PATH="$(tooling/blood.sh):$PATH"
# To move to another version, change both lines below: the sum is the archive's
# in the SHA256SUMS.txt of its GitHub release.
set -eu
version=0.0.19
sum=1ed9c1a22f26a5de04901a0cd2ac4e5dc86fc74dc1151231d30cc01f88a1b9c8

case "$(blood --version 2>/dev/null)" in
    "blood $version "*) dirname "$(command -v blood)"; exit ;;
esac
[ "$(uname -sm)" = "Linux x86_64" ] || { echo "The pinned Blood archive is for Linux on x86_64" >&2; exit 1; }
root=$(cd "$(dirname "$0")/.." && pwd)
dir="$root/build/blood/$version"
if [ ! -x "$dir/blood" ]; then
    mkdir -p "$root/build/blood"
    part=$(mktemp -d "$root/build/blood/part.XXXXXX")
    trap 'rm -rf "$part"' EXIT
    archive="$part/blood.tar.gz"
    curl --fail --silent --show-error --location --retry 3 -o "$archive" \
        "https://github.com/anomalyco/blood/releases/download/v$version/blood-$version-linux-x86_64.tar.gz"
    echo "$sum  $archive" | sha256sum --check --quiet - >&2
    # The compiler finds its library in the std-store beside it.
    mkdir "$part/blood"
    tar -xzf "$archive" -C "$part/blood"
    rm -rf "$dir"
    mv "$part/blood" "$dir"
fi
echo "$dir"
