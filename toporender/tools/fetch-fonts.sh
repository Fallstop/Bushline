#!/usr/bin/env bash
# Fetch the type the packs are set in: Nimbus Sans from the URW++ Core 35
# fonts, Version 2.00 (the June 2016 release), at the commit where URW++'s
# repository records the SIL Open Font License beside AGPL and LPPL. Later
# corrections to these fonts are published under AGPL only, so the commit
# is pinned and every file is checked. See "Type licence" in README.md.
#
#   tools/fetch-fonts.sh [directory]
set -euo pipefail

commit=1b5267a9a14d8d5bcf261e067187e382df40c520
base=https://raw.githubusercontent.com/twardoch/urw-core35-fonts/$commit
dir=${1:-$HOME/.local/share/bushline/sources/topo-fonts/urw-core35-2.00}

mkdir -p "$dir"
cd "$dir"
while read -r sha file; do
  if ! echo "$sha  $file" | sha256sum --check --status 2>/dev/null; then
    curl --fail --silent --show-error --location --output "$file.part" "$base/$file"
    echo "$sha  $file.part" | sha256sum --check --status || { echo "$file: unexpected contents" >&2; exit 1; }
    mv "$file.part" "$file"
  fi
done <<'EOF'
795465b47db760fd7dd40a24b52e65ba2d8cd4962cbe51069524b3f615d90a22 NimbusSans-Regular.otf
55ba9730d8b0300619ccc9fe9727d49ea74d14abd0ebc424787cf45ab34402a6 NimbusSans-Oblique.otf
286fa05170fd8c798dd870213f8f4f2575394773429928b52d14fe2a92f17301 NimbusSans-Bold.otf
96a50c5b1790081c5308b35600dd4021c940c772639af56c5a7d10fca703709c NimbusSans-BoldOblique.otf
bf5501ac4ed7440f29cfdbe008fed2c059a3e0ce8eb9120327622056c6fc3166 NimbusSansNarrow-Regular.otf
271c39caad9d4338561e0ffae7b28a7af04aae835396be7f318358566d6b0174 NimbusSansNarrow-Oblique.otf
395bc9a6848c8605e577b198bdf1810c21f305a294a1a5d5f99fec6f301b5e02 NimbusSansNarrow-Bold.otf
ef4762ebdf1eb8cbb53e358934a0cd9b4bba04c4d18c8349963c7fcfe21d3d71 NimbusSansNarrow-BdOblique.otf
b5627efc2e438848878b957da35fb9798aee5d0a7b8e28b66d060522cddcd2f6 LICENSE.OFL
772da6cfd88c8614c5187f7903e02be5d61dcd40ab15a2da5c387430d4abc2d2 LICENSE.md
61b2bc409e9f36fde1471eaa5b3556a2dab2f3f0722e06917f6588d6f79e525b README.md
EOF
echo "$dir"
