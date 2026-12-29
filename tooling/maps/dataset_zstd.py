"""The files of a dataset as zstd, a third smaller than the gzip `assemble` makes (docs/tile-api.md, "Dataset objects").

  dataset_zstd.py beside FILE...   write FILE.zst beside each file, where `assemble --dataset` takes it from
  dataset_zstd.py store DIR        add what the current and retained releases lack to a store that is published

The builders of the datasets do the first themselves. The second changes no file that is there, no release and not
current.json; run again it finds everything there and writes nothing.
"""
import argparse
import fcntl
import gzip
import hashlib
import json
import os
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import zstandard

# Browsers refuse a frame that needs a larger window (RFC 9659).
WINDOW_LOG = 23
MAGIC = b"\x28\xb5\x2f\xfd"
# Each file is packed once and fetched often. Beyond level 19 these find longer matches and look at more of them, which
# takes seven times as long and saves 0.6%.
PARAMETERS = {"window_log": WINDOW_LOG, "chain_log": 24, "hash_log": 24, "search_log": 12, "min_match": 4,
              "target_length": 4096, "strategy": zstandard.STRATEGY_BTULTRA2}
# Each takes some 120 MB besides its file.
AT_ONCE = 4


def sha(data):
    return hashlib.sha256(data).hexdigest()


def pack(content):
    parameters = zstandard.ZstdCompressionParameters.from_level(19, source_size=len(content), **PARAMETERS)
    return zstandard.ZstdCompressor(compression_params=parameters).compress(content)


def check(frame, digest, size):
    """Refuse anything but one frame that says its size, needs no more than the window and holds just that content."""
    if frame[:4] != MAGIC:
        raise ValueError("not a zstd frame")
    said = zstandard.get_frame_parameters(frame)
    if said.content_size != size or said.window_size > 1 << WINDOW_LOG or said.dict_id:
        raise ValueError(f"unfit zstd frame: {said.content_size} bytes, window {said.window_size}, dictionary {said.dict_id}")
    if sha(zstandard.ZstdDecompressor().decompress(frame, allow_extra_data=False)) != digest:
        raise ValueError("the zstd frame holds something else")


def save(path, content):
    """Pack `content` into `path`, which appears only once the disk has it whole and it was read back."""
    with tempfile.NamedTemporaryFile(dir=path.parent, prefix=f".{path.name}.", delete=False) as out:
        try:
            out.write(pack(content))
            out.flush()
            os.fchmod(out.fileno(), 0o644)
            os.fsync(out.fileno())
            check(Path(out.name).read_bytes(), sha(content), len(content))
            os.replace(out.name, path)
        except BaseException:
            os.unlink(out.name)
            raise
    folder = os.open(path.parent, os.O_RDONLY)
    try:
        os.fsync(folder)
    finally:
        os.close(folder)
    return path.stat().st_size


def beside(paths):
    """Write `<path>.zst` for each file, unless there is a good one."""
    def one(path):
        content, target = path.read_bytes(), path.with_name(path.name + ".zst")
        try:
            check(target.read_bytes(), sha(content), len(content))
        except (FileNotFoundError, ValueError, zstandard.ZstdError):
            save(target, content)
    with ThreadPoolExecutor(AT_ONCE) as pool:
        list(pool.map(one, map(Path, paths)))


def published(store):
    """The dataset files of the releases a store serves, by the hash of what is in them."""
    current = json.loads((store / "current.json").read_bytes())
    found = {}
    for release in [current["release"], *current["retained"]]:
        home = store / "releases" / release
        for dataset in json.loads((home / "release.json").read_bytes()).get("datasets", []):
            for file in json.loads((home / "datasets" / f"{dataset['id']}.json").read_bytes())["files"]:
                found[file["content"]["sha256"]] = file
    return found


def add(folder, file):
    """Make one file's zstd form from its gzip form, if the store lacks it. Answers its size and whether it is new."""
    digest, size = file["content"]["sha256"], file["content"]["bytes"]
    target = folder / f"{digest}.geojson.zst"
    if target.exists():
        frame = target.read_bytes()
        check(frame, digest, size)
        return len(frame), False
    content = gzip.decompress((folder / f"{file['sha256']}.geojson.gz").read_bytes())
    if len(content) != size or sha(content) != digest:
        raise ValueError("the gzip form does not hold what its release says")
    return save(target, content), True


def store(root):
    failed = 0
    # The lock of `assemble` and `gc`.
    with open(root / ".writer.lock", "a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        with ThreadPoolExecutor(AT_ONCE) as pool:
            jobs = [(file, pool.submit(add, root / "dataset-objects", file)) for file in published(root).values()]
            for file, job in jobs:
                name = f"{file['content']['sha256']}.geojson.zst"
                try:
                    size, new = job.result()
                    print(f"{'added' if new else 'there'} {name}: {size} bytes, gzip {file['bytes']}")
                except (OSError, EOFError, ValueError, zstandard.ZstdError) as error:
                    failed += 1
                    print(f"FAILED {name}: {error}", file=sys.stderr)
    return failed


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    sub = ap.add_subparsers(dest="command", required=True)
    sub.add_parser("beside").add_argument("files", nargs="+", type=Path)
    sub.add_parser("store").add_argument("dir", type=Path)
    args = ap.parse_args(argv)
    if args.command == "beside":
        return beside(args.files)
    return 1 if store(args.dir) else 0


if __name__ == "__main__":
    sys.exit(main())
