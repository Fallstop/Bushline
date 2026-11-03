"""Compare phone RGBA dumps with a host reference decode (avifdec/dav1d) and with each other.

Usage: python -I compare.py <tiles dir> <dump dir>
RGB is compared only where the reference alpha is non-zero, since colour under alpha 0 is undefined.
"""
import json, os, subprocess, sys, tempfile
from collections import defaultdict

import numpy as np
from PIL import Image


def reference(tile, upsampling, tmp):
    out = os.path.join(tmp, f"{os.path.basename(tile)}.{upsampling}.png")
    if not os.path.exists(out):
        subprocess.run(["avifdec", "-j", "1", "-c", "dav1d", "-d", "8", "-u", upsampling, tile, out],
                       check=True, capture_output=True)
    return np.asarray(Image.open(out).convert("RGBA"), dtype=np.int16)


def stats(a, ref):
    mask = ref[..., 3] > 0
    d = np.abs(a[..., :3] - ref[..., :3])[mask]
    alpha_diff = int(np.count_nonzero(a[..., 3] != ref[..., 3]))
    return {"rgbMax": int(d.max()) if d.size else 0, "rgbMean": float(d.mean()) if d.size else 0.0,
            "pctOver2": float((d.max(axis=1) > 2).mean() * 100) if d.size else 0.0,
            "exact": bool(d.size == 0 or d.max() == 0) and alpha_diff == 0, "alphaPixelsDiffer": alpha_diff}


def main(tiles, dump):
    files = sorted(f for f in os.listdir(dump) if f.endswith(".rgba"))
    by_tile = defaultdict(dict)
    for f in files:
        tile, rest = f.split(".avif.")
        by_tile[tile][rest[:-5]] = os.path.join(dump, f)
    agg = defaultdict(lambda: defaultdict(list))
    with tempfile.TemporaryDirectory() as tmp:
        for tile, routes in sorted(by_tile.items()):
            group = "-".join(tile.split("-")[:2])
            refs = {u: reference(os.path.join(tiles, tile + ".avif"), u, tmp) for u in ("nearest", "bilinear")}
            has_alpha = bool((refs["nearest"][..., 3] < 255).any())
            arrays = {r: np.fromfile(p, dtype=np.uint8).astype(np.int16).reshape(512, 512, 4) for r, p in routes.items()}
            for r, a in arrays.items():
                for u, ref in refs.items():
                    agg[(r, "vs-avifdec-" + u)][group + (" alpha" if has_alpha else "")].append(stats(a, ref))
                if r != "platform" and "platform" in arrays:
                    agg[(r, "vs-platform")][group + (" alpha" if has_alpha else "")].append(stats(a, arrays["platform"]))
    report = {}
    # Byte-for-byte equality between every pair of routes, e.g. hardware against dav1d through one converter.
    pairs = defaultdict(lambda: [0, 0])
    for routes in by_tile.values():
        data = {r: open(p, "rb").read() for r, p in routes.items()}
        names = sorted(data)
        for i, a in enumerate(names):
            for b in names[i + 1:]:
                pairs[f"{a} == {b}"][0] += data[a] == data[b]
                pairs[f"{a} == {b}"][1] += 1
    report["identical"] = {k: f"{v[0]}/{v[1]} tiles" for k, v in sorted(pairs.items())}
    for (route, against), groups in sorted(agg.items()):
        for g, s in sorted(groups.items()):
            report.setdefault(route, {}).setdefault(against, {})[g] = {
                "tiles": len(s), "exact": sum(x["exact"] for x in s), "rgbMax": max(x["rgbMax"] for x in s),
                "rgbMean": round(float(np.mean([x["rgbMean"] for x in s])), 3),
                "pctOver2": round(float(np.mean([x["pctOver2"] for x in s])), 3),
                "alphaPixelsDiffer": sum(x["alphaPixelsDiffer"] for x in s)}
    print(json.dumps(report, indent=1))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
