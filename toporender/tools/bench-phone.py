#!/usr/bin/env python3
"""Compare two Android tile_bench executables with a sparse copy of selected Topo50 ranges."""

import argparse
import csv
from pathlib import Path
import re
import runpy
import shlex
import subprocess
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[1]
GROUPS = runpy.run_path(str(ROOT / "tools/bench-render.py"))["GROUPS"]
KEYS = (GROUPS["DETAIL"] + " " + GROUPS["OVER"]).split()


def chunks(pack, keys):
    """Do not put a 1.5 GB national pack on a phone to measure 20 tiles."""
    sizes = subprocess.check_output([ROOT / "target/release/examples/tile_bench", pack, "sizes", *keys], text=True)
    with pack.open("rb") as f:
        head = int.from_bytes(f.read(12)[8:], "little")
        ranges = [(0, head)]
        for row in csv.DictReader(sizes.splitlines()):
            offset = int(row["offset"])
            ranges.append((offset, offset + int(row["compressed_bytes"])))
        for lo, hi in sorted(ranges):
            start = lo // 65536
            f.seek(start * 65536)
            yield start, f.read(hi - start * 65536)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("pack", type=Path)
    cli.add_argument("baseline", type=Path)
    cli.add_argument("current", type=Path)
    cli.add_argument("dest", type=Path)
    cli.add_argument("--serial", required=True)
    cli.add_argument("--cpu-mask", help="optional hex taskset mask, e.g. 80 to pin to CPU 7")
    cli.add_argument("--rounds", type=int, default=4)
    cli.add_argument("--runs", type=int, default=7)
    cli.add_argument("--mode", choices=["native", "cell", "stress"], default="native")
    args = cli.parse_args()
    if args.rounds < 1 or args.runs < 1 or (args.cpu_mask and not re.fullmatch("[a-fA-F0-9]+", args.cpu_mask)):
        cli.error("invalid count or mask")

    def adb(*cmd):
        return subprocess.check_output(["adb", "-s", args.serial, *cmd], text=True).strip()

    folder = adb("shell", "mktemp -d /data/local/tmp/bushline-XXXXXXXX")
    if not re.fullmatch("/data/local/tmp/bushline-[a-zA-Z0-9]+", folder):
        raise ValueError("unexpected temporary path")

    def shell(cmd):
        return adb("shell", f"cd {folder} && {cmd}")

    try:
        args.dest.mkdir(parents=True, exist_ok=True)
        for label, binary in (("base", args.baseline), ("new", args.current)):
            adb("push", binary, f"{folder}/{label}")
        shell("chmod 700 base new && mkdir pixels")
        keys = KEYS if args.mode != "stress" else KEYS[:4]
        with TemporaryDirectory() as local:
            part = Path(local) / "part"
            for start, data in chunks(args.pack, keys):
                part.write_bytes(data)
                adb("push", part, f"{folder}/part")
                shell(f"dd bs=65536 seek={start} if=part of=map.tpk conv=notrunc 2>/dev/null")
        print(shell("getprop ro.product.model && du -h map.tpk"), flush=True)
        opts = f"taskset {args.cpu_mask} " if args.cpu_mask else ""
        if args.mode == "stress":
            keys = keys[:1]
        for i in range(args.rounds):
            for variant in (["base", "new"] if i % 2 == 0 else ["new", "base"]):
                prefix = args.dest / f"{args.mode}-{i}-{variant}"
                print(prefix, flush=True)
                info = shell("dumpsys battery | grep temperature; dumpsys thermalservice | grep 'Thermal Status'")
                prefix.with_suffix(".txt").write_text(info + "\n")
                env = "TOPO_CELLS=1 " if args.mode == "cell" else ""
                if args.mode == "cell" and not i:
                    env += "TOPO_DUMP=pixels "
                mode = "stress" if args.mode == "stress" else str(args.runs)
                rows = shell(f"{env}{opts}./{variant} map.tpk {mode} {shlex.join(keys)}")
                if len(rows.splitlines()) < len(keys) + 1:
                    raise ValueError("incomplete measurements")
                prefix.with_suffix(".csv").write_text(rows + "\n")
                if args.mode == "cell" and not i:
                    hashes = shell("sha256sum pixels/*.rgba | sort -k 2 && rm pixels/*.rgba")
                    prefix.with_suffix(".sha256").write_text(hashes + "\n")
                    if len(hashes.splitlines()) != 2 * len(keys):
                        raise ValueError("incomplete pixel output")
                    if variant == "base":
                        original = hashes
                    elif original != hashes:
                        raise ValueError("output images differ, see SHA-256 files")
    finally:
        adb("shell", "rm", "-rf", folder)


if __name__ == "__main__":
    main()
