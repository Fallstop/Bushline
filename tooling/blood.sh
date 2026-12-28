#!/bin/sh
# Prints the folder of the Blood compiler that toporender/blood is written for:
# that of `blood` on the PATH if it is the right version, else build/blood,
# where it is fetched first if it is not there yet:
#   PATH="$(tooling/blood.sh):$PATH"
# The version is the one that toporender/blood/workspace.blood names. To move to
# another, change it there and the sum below, which is the archive's in the
# SHA256SUMS.txt of its GitHub release.
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
version=$(sed -n 's/^.*toolchain: "\([0-9.]*\)".*$/\1/p' "$root/toporender/blood/workspace.blood")
sum=0c5e90877eda2a174500dbe02f37b35b0c5e771a7e60919b3eb42cb517fd7e84
[ -n "$version" ] || { echo "toporender/blood/workspace.blood names no compiler" >&2; exit 1; }

case "$(blood --version 2>/dev/null)" in
    "blood $version "*) dirname "$(command -v blood)"; exit ;;
esac
[ "$(uname -sm)" = "Linux x86_64" ] || { echo "The pinned Blood archive is for Linux on x86_64" >&2; exit 1; }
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
