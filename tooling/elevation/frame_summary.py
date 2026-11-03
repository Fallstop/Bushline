"""Summarises frame_session.sh logs: MapLibre encode and render time per frame, and PSS."""
import re
import sys


def pct(values, q):
    v = sorted(values)
    return v[int((len(v) - 1) * q)]


for path in sys.argv[1:]:
    enc, ren, draws, pss = [], [], [], ""
    for line in open(path):
        m = re.search(r" f ([\d.]+) ([\d.]+) (\d+)", line)
        if m:
            enc.append(float(m[1])); ren.append(float(m[2])); draws.append(int(m[3]))
        elif "TOTAL PSS" in line:
            pss = line.split()[2]
    if not enc:
        print(f"{path}: no frames"); continue
    print(f"{path}: frames {len(enc)}, encode p50/p90/p99 {pct(enc,.5):.2f}/{pct(enc,.9):.2f}/{pct(enc,.99):.2f} ms, "
          f"render p50/p90/p99 {pct(ren,.5):.2f}/{pct(ren,.9):.2f}/{pct(ren,.99):.2f} ms, draws p50 {pct(draws,.5)}, PSS {pss} KB")
