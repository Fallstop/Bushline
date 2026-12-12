"""Repeatable cached starts and map pans. Only the benchmark package is stopped."""
import argparse
import json
import re
import shlex
import statistics
import subprocess
import sys
import time
import uuid
from contextlib import contextmanager

APP = "nz.bushline.app.bench"
ACTIVITY = f"{APP}/nz.bushline.app.MainActivity"
RUNNER = f"{APP}.test/nz.bushline.app.BushlineTestRunner"


def device(serial):
    def shell(*args, timeout=30):
        return subprocess.check_output(
            ["adb", "-s", serial, "shell", "-T", shlex.join(args)],
            timeout=timeout, text=True,
        ).strip()

    return shell


@contextmanager
def perf_marks(shell):
    key = "log.tag.BushlinePerf"
    previous = shell("getprop", key)
    try:
        shell("setprop", key, "DEBUG")
        yield
    finally:
        shell("setprop", key, previous)


def number(pattern, text):
    found = re.search(pattern, text)
    return float(found[1]) if found else None


def thermal(shell):
    return number(r"Thermal Status:\s*(\d+)", shell("dumpsys", "thermalservice"))


def start(shell, settle):
    shell("am", "force-stop", APP)
    time.sleep(2)
    activity = shell("am", "start", "-W", "-n", ACTIVITY)
    if "Status: ok" not in activity or "LaunchState: COLD" not in activity:
        raise RuntimeError(f"Expected a cold start. Android reported {activity}")
    time.sleep(settle)
    pid = shell("pidof", APP)
    if not pid.isdecimal():
        raise RuntimeError("Benchmark process did not survive the launch")
    marks = shell("logcat", "-d", "--pid=" + pid, "-s", "BushlinePerf:D")
    mem = shell("dumpsys", "meminfo", APP)
    sample = {
        "activityMs": number(r"TotalTime:\s*(\d+)", activity),
        "mapMs": number(r"map\.fullyRendered at (\d+)", marks),
        "docMs": number(r"doc\.parse ([\d.]+)", marks),
        "guideMs": number(r"guide\.parse ([\d.]+)", marks),
        "totalPssKiB": number(r"TOTAL PSS:\s*(\d+)", mem),
        "javaPssKiB": number(r"Java Heap:\s*(\d+)", mem),
        "nativePssKiB": number(r"Native Heap:\s*(\d+)", mem),
    }
    for key in ("activityMs", "mapMs", "totalPssKiB"):
        if sample[key] is None:
            raise RuntimeError(f"Missing {key}. Check the map is loaded or increase --settle.")
    return sample


def cold(shell, count, settle):
    with perf_marks(shell):
        start(shell, settle)  # Discard the first launch after install.
        samples = []
        for i in range(count):
            item = start(shell, settle)
            print(f"{i+1}/{count}  Map {item['mapMs']:g} ms", file=sys.stderr)
            samples.append(item)
    # Don't hide missing measurements by changing the denominator.
    medians = {k: statistics.median(s[k] for s in samples)
               for k in samples[0] if all(s[k] is not None for s in samples)}
    return {"median": medians, "samples": samples}


def pan(shell, zoom, basemap):
    label = uuid.uuid4().hex
    result = shell(
        "am", "instrument", "-w", "-e", "class", "nz.bushline.app.MapScrollProbe",
        "-e", "bushlineScroll", "true", "-e", "scrollZoom", str(zoom),
        "-e", "scrollBasemaps", basemap, "-e", "scrollLabel", label, RUNNER, timeout=360,
    )
    if "OK (1 test)" not in result:
        raise RuntimeError(f"Scroll probe failed. Install a matching benchmark test APK.\n{result}")
    # Match the unique label and process, even if two runs began in the same second.
    pid, conditions, passes = None, None, []
    for line in shell("logcat", "-d", "-v", "threadtime", "-s", "MapScrollProbe:I").splitlines():
        match = re.search(r"\s(\d+)\s+\d+ I MapScrollProbe: (\{.+\})$", line)
        if not match or (pid is None and label not in line):
            continue
        item = json.loads(match[2])
        if item.get("label") == label:
            pid, conditions = match[1], item
        elif match[1] == pid and item.get("kind") == "pass" and item["zoom"] == zoom and item["basemap"] == basemap:
            passes.append({k: item[k] for k in ("pass", "mapFrameIntervalMs", "mapEncodeMs", "settleMs", "httpNetwork")})
    if [p["pass"] for p in passes] != ["first", "repeat"]:
        raise RuntimeError("Incomplete scroll samples. Check the device log buffer.")
    return {"zoom": zoom, "basemap": basemap, "conditions": conditions, "passes": passes}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="adb serial of a dedicated test device")
    sub = parser.add_subparsers(dest="probe", required=True)
    launch = sub.add_parser("start", help="force-stop the bench app between launches, preserving disk caches")
    launch.add_argument("--runs", type=int, default=7)
    launch.add_argument("--settle", type=float, default=3.0, help="seconds before reading memory and events")
    scroll = sub.add_parser("pan", help="run the installed MapScrollProbe against real map data")
    scroll.add_argument("--zoom", type=float, default=14)
    scroll.add_argument("--basemap", choices=("Topo", "Aerial", "Vector"), default="Topo")
    args = parser.parse_args()
    if args.probe == "start" and (args.runs < 1 or not 0 < args.settle <= 300):
        parser.error("Choose at least one launch and a wait time up to 300 seconds.")
    if args.probe == "pan" and not 0 < args.zoom <= 22:
        parser.error("Choose a valid zoom level.")
    shell = device(args.serial)
    if not shell("pm", "path", APP).startswith("package:"):
        parser.error(f"Install {APP} first.")
    report = {
        "model": shell("getprop", "ro.product.model"),
        "api": shell("getprop", "ro.build.version.sdk"),
        "thermalStart": thermal(shell),
    }
    if args.probe == "start":
        report.update(cold(shell, args.runs, args.settle))
    else:
        report.update(pan(shell, args.zoom, args.basemap))
    report["thermalEnd"] = thermal(shell)
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
