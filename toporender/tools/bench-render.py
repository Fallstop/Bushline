#!/usr/bin/env python3
"""Compare two built renderers on the same pack ranges. See PERFORMANCE.md."""

import argparse
import csv
import filecmp
import os
from pathlib import Path
from statistics import mean, median
import subprocess

ROOT = Path(__file__).resolve().parents[2]
BENCH = Path("toporender/target/release/examples/tile_bench")
GROUPS = {
    "DETAIL": "0/210/679 0/210/680 0/211/679 0/211/680 0/199/683 0/219/740 "
              "0/170/647 0/218/678 0/193/646 0/150/621 0/228/708 0/181/655",
    "OVER": "2/52/169 2/54/185 2/42/161 2/45/163 3/26/84 3/27/92 3/21/80 3/28/87",
    "WIDE": "0/52/169 0/54/185 0/42/161 2/13/42 2/12/41 3/6/21 4/3/11 5/1/5 6/0/2",
}
MODES = ("native", "cell")
ENV = {k: v for k, v in os.environ.items() if k not in
       {"TOPO_DUMP", "TOPO_WIRE", "TOPO_GPU", "TOPO_CELLS", "TOPO_BUDGET"}}


def verify(builds, pack, name, clusters):
    """Compare ordered drawing inputs and frames."""
    print(f"Checking {name}", flush=True)

    def rows(dest, mode, command):
        path = dest / f"{name}-{mode}.csv"
        with path.open("wb") as out:
            subprocess.run(command, stdout=out, check=True, env=ENV)
        with path.open() as data:
            return list(csv.DictReader(data))

    def compare(mode, pair, fields):
        before, after = pair
        if not before or len(before) != len(after):
            raise ValueError(f"{mode} result count differs or is empty")
        for a, b in zip(before, after):
            if any(a[k] != b[k] for k in fields):
                raise ValueError(f"{mode} mismatch in {name} at {a} vs {b}")
        print(f"{len(before)} {mode} match", flush=True)

    tiles = [rows(dest, "tiles", [root / BENCH, pack, "verify"]) for root, dest in builds]
    compare("tiles", tiles, ["key", "hash"])
    sizes = [[int(t["gpu_bytes"]) for t in side] for side in tiles]
    print("Payload totals", *map(sum, sizes), "maxima", *map(max, sizes),
          "larger tiles", sum(b > a for a, b in zip(*sizes)), flush=True)

    frames = [rows(dest, "frames", [root / BENCH, pack, "stress", *clusters]) for root, dest in builds]
    compare("frames", frames, ["key", "frame", "hash"])
    for metric in ("work", "slices"):
        print(metric, *[sum(int(f[metric]) for f in side) for side in frames], flush=True)


def measure(args, root, dest, group, mode, trial):
    pack = args.topo250 if group == "WIDE" else args.topo50
    env = ENV.copy()
    prefix = dest / f"{group}-{trial}"
    env["TOPO_GPU" if mode == "native" else "TOPO_CELLS"] = "1"
    if trial == 1:
        env["TOPO_DUMP"] = str(dest / "rgba")
    cmd = [root / BENCH, pack, str(args.runs), *GROUPS[group].split()]
    if args.cpu is not None:
        cmd = ["taskset", "-c", str(args.cpu), *cmd]
    with Path(f"{prefix}-{mode}.csv").open("wb") as out:
        subprocess.run(cmd, check=True, stdout=out, env=env)


def check_pixels(dirs):
    before, after = [d / "rgba" for d in dirs]
    for keys in GROUPS.values():
        for key in keys.split():
            for prefix in ("", "cell-"):
                for width in ("1", "0.25"):
                    name = f"{prefix}{key.replace('/', '-')}-{width}.rgba"
                    if not filecmp.cmp(before / name, after / name, shallow=False):
                        raise ValueError(f"pixel mismatch in {name}")


def summary(dest, group, mode, rounds):
    trials = []
    fractions = ("1", "0.25") if mode == "cell" else ("",)
    expected = [(key, width) for key in GROUPS[group].split() for width in fractions]
    for trial in range(1, rounds + 1):
        with (dest / f"{group}-{trial}-{mode}.csv").open() as f:
            rows = list(csv.DictReader(f))
        if [(r["key"], r.get("fraction", "")) for r in rows] != expected:
            raise ValueError(f"incomplete data in {f.name}")
        trials.append(rows)
    result = {}
    for width in fractions:
        for field in trials[0][0]:
            if field in ("key", "offset", "compressed_bytes", "fraction"):
                continue
            aggregate = mean
            if field.endswith("_bytes"):
                aggregate = sum
            values = [median(float(row[field]) for row in samples) for samples in zip(*trials)
                      if samples[0].get("fraction", "") == width]
            result[f"{field} {width}".strip()] = aggregate(values)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path, help="root containing toporender/ for the original build")
    parser.add_argument("topo50", type=Path)
    parser.add_argument("topo250", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--rounds", type=int, default=9)
    parser.add_argument("--runs", type=int, default=9)
    parser.add_argument("--cpu", type=int, help="Linux CPU to run on")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--report-only", action="store_true", help="recheck saved pixels and report timings")
    mode.add_argument("--verify", action="store_true", help="check all tiles and seams instead of timing")
    args = parser.parse_args()
    if min(args.runs, args.rounds) < 1:
        parser.error("runs and rounds must be positive")
    dirs = [args.out / f"results-{name}" for name in ("original", "current")]
    if not args.report_only:
        for dest in dirs:
            (dest / "rgba").mkdir(parents=True, exist_ok=True)
        builds = list(zip([args.baseline, ROOT], dirs))
        if args.verify:
            verify(builds, args.topo50, "topo50", ["0/210/679", "2/54/184", "3/26/84"])
            verify(builds, args.topo250, "topo250", ["0/52/169"])
            return
        for trial in range(1, args.rounds + 1):
            for group in GROUPS:
                for mode in MODES:
                    print(trial, group, mode, flush=True)
                    for root, dest in builds:
                        measure(args, root, dest, group, mode, trial)
            builds.reverse()
    check_pixels(dirs)
    print("All RGBA files match")
    for group in GROUPS:
        print(group)
        for mode in MODES:
            a, b = (summary(dest, group, mode, args.rounds) for dest in dirs)
            for field, old in a.items():
                print(f"{field:20} {old:14.4f} {b[field]:14.4f} {b[field] / old - 1:+8.1%}")


if __name__ == "__main__":
    main()
