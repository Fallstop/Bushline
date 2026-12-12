"""Photos for the DOC guide: fetch the reusable hero and gallery images and re-encode them as small AVIF files.

  doc_guide_photos.py --date D [--workers N]

Fetches each photo `doc_guide.wanted_photos` lists (paced, resumable, into the harvest's manifest), then
writes two AVIF variants per photo to <data>/work/avif/<sha256>.avif and records them in
<data>/work/D/photos.json for `doc_guide.py build`. Source JPEGs stay only in the raw harvest.
"""
import argparse
import hashlib
import io
import json
import sys
from concurrent.futures import ProcessPoolExecutor

import doc_guide
import doc_guide_fetch as fetch

SITE = "https://www.doc.govt.nz"
# name, widest edge in pixels, AVIF quality. DOC's gallery images are 1200 px wide and hero banners 1920 px; nothing is upsampled.
# Chosen by eye on 2026-11-25 at 1:1 on 40 harvested photos spread across their size range: aom's still-image
# tuning at quality 30 looks like plain quality 40 (water, railings, bush) at 60% of its bytes; 25 smooths
# water. The thumbnail is small enough that 45 costs little.
VARIANTS = (("thumb", 320, 45), ("full", 1200, 30))
OPTIONS = dict(speed=4, subsampling="4:2:0", codec="aom", range="full", max_threads=1, advanced={"tune": "iq"})


def sha(data):
    return hashlib.sha256(data).hexdigest()


def encode(source):
    """JPEG/PNG bytes -> [(name, w, h, avif bytes)]. Metadata (EXIF, GPS) is not carried over."""
    from PIL import Image, ImageOps
    image = ImageOps.exif_transpose(Image.open(io.BytesIO(source)))
    if image.mode in ("RGBA", "LA", "P"):
        rgba = image.convert("RGBA")
        image = Image.new("RGB", rgba.size, "white")
        image.paste(rgba, mask=rgba.getchannel("A"))
    image = image.convert("RGB")
    out = []
    for name, edge, quality in VARIANTS:
        scale = min(1.0, edge / max(image.size))
        size = (max(1, round(image.width * scale)), max(1, round(image.height * scale)))
        scaled = image if scale == 1.0 else image.resize(size, Image.LANCZOS)
        buffer = io.BytesIO()
        scaled.save(buffer, "AVIF", quality=quality, **OPTIONS)
        out.append((name, size[0], size[1], buffer.getvalue()))
    return image.size, out


def encode_one(job):
    src, raw_path, avif_dir = job
    import gzip
    from pathlib import Path
    source = gzip.decompress(Path(raw_path).read_bytes())
    try:
        size, variants = encode(source)
    except Exception as e:  # a broken or non-image response; reported, not fatal
        return src, {"error": f"{type(e).__name__}: {e}"}
    record = {"source": {"sha256": sha(source), "bytes": len(source), "w": size[0], "h": size[1]}, "variants": []}
    for name, w, h, data in variants:
        digest = sha(data)
        Path(avif_dir, f"{digest}.avif").write_bytes(data)
        record["variants"].append({"name": name, "w": w, "h": h, "bytes": len(data), "sha256": digest})
    return src, record


def encoder_versions():
    from PIL import _avif, features
    return {"variants": [list(v) for v in VARIANTS], "options": OPTIONS, "libavif": features.version("avif"),
            "codecs": _avif.codec_versions(), "pillow": features.version("pil")}


def earlier_encodes(avif_dir, encoder):
    """{source sha256: record} from every photos.json made with this exact encoder whose AVIF files are all on
    disk, so a new harvest date re-encodes only photos it has not seen."""
    out = {}
    for path in sorted(fetch.DATA.glob("work/*/photos.json")):
        recorded = json.loads(path.read_text())
        if recorded.get("encoder") != encoder:
            continue
        for record in recorded["photos"].values():
            if all((avif_dir / f"{v['sha256']}.avif").is_file() for v in record["variants"]):
                out[record["source"]["sha256"]] = record
    return out


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--date", required=True)
    ap.add_argument("--workers", type=int, default=6)
    args = ap.parse_args(argv)
    wanted = doc_guide.wanted_photos(args.date)
    h = fetch.Harvest(fetch.DATA / "raw" / args.date)
    jobs, missing = [], 0
    for n, src in enumerate(sorted(wanted)):
        name = f"images/{sha(src.encode())[:32]}"
        record = h.get(name, SITE + src, {"Accept": "image/*"}, missing_ok=True)
        if record["status"] == 200:
            jobs.append((src, str(h.path(name)), str(fetch.DATA / "work/avif")))
        else:
            missing += 1
        if n % 100 == 0:
            print(f"photos fetched {n}/{len(wanted)}", flush=True)
    (fetch.DATA / "work/avif").mkdir(parents=True, exist_ok=True)
    photos, failed = {}, 0
    # Encoder versions round-trip through JSON (tuples become lists) before they are compared.
    known = earlier_encodes(fetch.DATA / "work/avif", json.loads(json.dumps(encoder_versions())))
    for job in list(jobs):
        source = h.done[f"images/{sha(job[0].encode())[:32]}"]["sha256"]
        if source in known:
            photos[job[0]] = known[source]
            jobs.remove(job)
    print(f"{len(photos)} photos reused from earlier encodes, {len(jobs)} to encode", flush=True)
    with ProcessPoolExecutor(args.workers) as pool:
        for src, record in pool.map(encode_one, jobs, chunksize=4):
            if "error" in record:
                failed += 1
                print(f"skipped {src}: {record['error']}")
            else:
                photos[src] = record
    out = fetch.DATA / "work" / args.date / "photos.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps({"encoder": encoder_versions(), "photos": photos}, ensure_ascii=False,
                              sort_keys=True, indent=1) + "\n")
    total = sum(v["bytes"] for p in photos.values() for v in p["variants"])
    source = sum(p["source"]["bytes"] for p in photos.values())
    print(f"{len(photos)} photos encoded ({source} source bytes -> {total} AVIF bytes), "
          f"{missing} missing upstream, {failed} unreadable; {out}")


if __name__ == "__main__":
    sys.exit(main())
