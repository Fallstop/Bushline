"""Energy and codec-process CPU for one benchmark run, from the Pixel's on-device power rails (ODPM via Perfetto).

Usage: [AV1_ACTIVITY=MapBenchActivity] python3 -I energy.py <label> <seconds budget> [--es key value ...]
       python3 -I energy.py --reanalyse <label> [results dir]   (recompute a stored run offline)
Extras are passed to tools/run.sh; set AV1_IDLE_MS to change the idle windows (default 8000).

Method: Perfetto samples every rail's cumulative energy (uWs) every 100 ms. The app idles idleBeforeMs/idleAfterMs
around the timed run in the same Activity, and reports the run's boot-clock start/end (Perfetto's default clock).
Net energy = rail energy in the run window minus idle power times run time, reported against the idle window
before the run, the one after it, and their mean, because the two windows can differ (background CPU work).
Display, modem, radio, Wi-Fi, camera and fingerprint rails are reported but left out of the SoC total.
Process CPU covers the app and the two codec services only, not kernel workers or interrupts.
"""
import json, os, subprocess, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
TP = os.path.expanduser("~/.cache/bushline-av1/perfetto-dl/trace_processor_shell")
OUT = os.path.expanduser("~/.cache/bushline-av1/energy")
NON_SOC = ("display", "modem", "radio", "wifi", "camera", "udfps", "VDD_AUR")
IDLE_MS = int(os.environ.get("AV1_IDLE_MS", "8000"))
MARKER = "/sdcard/Android/data/nz.bushline.av1bench/files/running"
# PSS sampling disturbs the rails, so it happens at the end of the idle-after window, which the baseline excludes.
PSS_TAIL_MS = 2500
CONFIG = """buffers { size_kb: 32768 fill_policy: RING_BUFFER }
data_sources { config { name: "android.power" android_power_config { battery_poll_ms: 100 collect_power_rails: true
  battery_counters: BATTERY_COUNTER_CURRENT battery_counters: BATTERY_COUNTER_VOLTAGE } } }
duration_ms: %d
"""
CODEC_PROCS = ("media.swcodec", "google.hardware.media.c2@2.0-service")  # names on the Pixel 9 Pro
RESULTS = os.environ.get("AV1_RESULTS", os.path.expanduser("~/.cache/bushline-av1/results"))


def codec_procs():
    """The platform software codec process plus every vendor Codec2 HAL process (names differ by vendor)."""
    names = [l.split()[-1] for l in adb("shell", "ps -A -o NAME", check=False).splitlines()[1:]]
    return ["media.swcodec"] + sorted({n for n in names if "media.c2" in n})


def adb(*a, check=True, inp=None):
    return subprocess.run(["adb", *a], check=check, capture_output=True, text=True, input=inp).stdout


def proc_cpu():
    """utime+stime in ms for the codec service processes (CLK_TCK is 100 on this phone)."""
    out = {}
    for name in codec_procs():
        pid = adb("shell", "pidof", name, check=False).strip().split(" ")[0]
        if pid:
            f = adb("shell", "cat", f"/proc/{pid}/stat").split(") ")[1].split()
            out[name] = (int(f[11]) + int(f[12])) * 10
    return out


def pss():
    """TOTAL PSS in KB of the bench app and the codec services, sampled late in the idle-after window."""
    out = {}
    pids = {"app": adb("shell", "pidof", "nz.bushline.av1bench", check=False).strip()}
    pids.update({n: adb("shell", "pidof", n, check=False).strip().split(" ")[0] for n in codec_procs()})
    for name, pid in pids.items():
        if not pid:
            continue
        for line in adb("shell", "dumpsys", "meminfo", pid, check=False).splitlines():
            if line.strip().startswith("TOTAL PSS:") or line.strip().startswith("TOTAL:"):
                out[name] = int(line.split()[2] if line.strip().startswith("TOTAL PSS:") else line.split()[1])
                break
    return out


def rails(trace):
    q = ("select t.name, c.ts, c.value from counter c join counter_track t on c.track_id = t.id "
         "where t.name like 'power.%' order by t.name, c.ts")
    res = subprocess.run([TP, "-q", "/dev/stdin", trace], input=q, capture_output=True, text=True, check=True).stdout
    series = {}
    for line in res.splitlines():
        parts = line.replace('"', "").split(",")
        if len(parts) != 3 or parts[0] == "name":
            continue
        series.setdefault(parts[0], []).append((int(parts[1]), float(parts[2])))
    return series


def at(s, ts):
    for (t0, v0), (t1, v1) in zip(s, s[1:]):
        if t0 <= ts <= t1:
            return v0 + (v1 - v0) * (ts - t0) / (t1 - t0) if t1 > t0 else v0
    raise ValueError("timestamp outside trace")


def main():
    label, budget, extras = sys.argv[1], int(sys.argv[2]), sys.argv[3:]
    os.makedirs(OUT, exist_ok=True)
    remote = f"/data/misc/perfetto-traces/av1-{label}.pftrace"
    pid = adb("shell", f"perfetto --background --txt -c - -o {remote}", inp=CONFIG % ((budget + 30) * 1000)).strip()
    time.sleep(2)
    proc = subprocess.Popen([os.path.join(HERE, "run.sh"), label, *extras, "--es", "idleBeforeMs", str(IDLE_MS),
                             "--es", "idleAfterMs", str(IDLE_MS)], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)

    def marker():
        return adb("shell", f"test -f {MARKER} && echo y", check=False).strip() == "y"
    # Codec-process CPU is read at the edges of the timed run, which the app marks with a file.
    while proc.poll() is None and not marker():
        time.sleep(0.2)
    cpu0 = proc_cpu()
    while proc.poll() is None and marker():
        time.sleep(0.2)
    cpu1 = proc_cpu()
    time.sleep(max(0, IDLE_MS - PSS_TAIL_MS + 500) / 1000)
    memory = pss()
    out, _ = proc.communicate()
    run = subprocess.CompletedProcess(proc.args, proc.returncode, out, "")
    adb("shell", "kill", pid.splitlines()[-1], check=False)
    time.sleep(3)
    local = os.path.join(OUT, f"{label}.pftrace")
    adb("pull", remote, local)
    result = json.load(open(os.path.join(RESULTS, f"{label}.json")))
    codec = {k: cpu1.get(k, 0) - cpu0.get(k, 0) for k in cpu1}
    report(analyse(label, result["summary"], local, codec, memory, cpu_window="timed"), run.stdout + run.stderr)


def analyse(label, s, trace, codec, memory, cpu_window="activity"):
    """Net SoC energy against three idle baselines: the window before the run, after it, and their mean."""
    t0, t1, n = s["bootStartNs"], s["bootEndNs"], s["tiles"]
    settings = s.get("settings") or {}
    before_ms = int(settings.get("idleBeforeMs", IDLE_MS))
    after_ms = int(settings.get("idleAfterMs", IDLE_MS))
    margin = 500_000_000
    # Runs from before the PSS move sampled PSS early, so only newer runs need the tail excluded.
    tail = PSS_TAIL_MS * 1_000_000 if cpu_window == "timed" or "settings" in s else margin
    windows = {"before": (t0 - before_ms * 1_000_000 + margin, t0 - margin),
               "after": (t1 + margin, t1 + after_ms * 1_000_000 - tail)}
    run_s = (t1 - t0) / 1e9
    per_rail = {}
    series_by_rail = rails(trace)
    if not series_by_rail:
        raise SystemExit(f"{label}: the trace has no power rails (no ODPM on this phone?); energy cannot be measured")
    for name, series in series_by_rail.items():
        idle = {k: (at(series, b) - at(series, a)) / ((b - a) / 1e9) for k, (a, b) in windows.items()}
        idle["mean"] = (idle["before"] + idle["after"]) / 2
        e_run = at(series, t1) - at(series, t0)
        per_rail[name] = {"runUj": e_run, "idleUw": idle, "netUj": {k: e_run - p * run_s for k, p in idle.items()}}
    soc = {k: v for k, v in per_rail.items() if not any(x in k for x in NON_SOC)}
    net = {b: sum(v["netUj"][b] for v in soc.values()) for b in ("before", "after", "mean")}
    # Older runs read codec CPU around the whole Activity, so it also covers the warm-up pass.
    warm = 0 if cpu_window == "timed" else s.get("warmupTiles", 258 * s.get("threads", 1))
    summary = {"label": label, "route": s["route"], "tiles": n, "runS": run_s,
               "socNetMj": {b: v / 1e3 for b, v in net.items()}, "socNetMjPerTile": {b: v / n / 1e3 for b, v in net.items()},
               "socRunMw": sum(v["runUj"] for v in soc.values()) / run_s / 1e3,
               "socIdleMw": {b: sum(v["idleUw"][b] for v in soc.values()) / 1e3 for b in ("before", "after", "mean")},
               "appCpuMsPerTile": s["appCpuMs"] / n,
               "codecCpuMs": codec, "codecCpuWindow": cpu_window, "codecCpuMsPerTile": {k: v / (n + warm) for k, v in codec.items()} if codec else None,
               "pssKb": memory, "latency": s.get("latency"), "tilesPerSec": s.get("tilesPerSec")}
    if codec:
        summary["totalCpuMsPerTile"] = summary["appCpuMsPerTile"] + sum(summary["codecCpuMsPerTile"].values())
    return {"summary": summary, "rails": per_rail}


def report(result, run_output=""):
    s = result["summary"]
    json.dump({**result, "runOutput": run_output}, open(os.path.join(OUT, f"{s['label']}.json"), "w"), indent=1)
    e = s["socNetMjPerTile"]; i = s["socIdleMw"]
    cpu = f"{s['totalCpuMsPerTile']:.1f}" if "totalCpuMsPerTile" in s else "n/a"
    print(f"{s['label']:22} n={s['tiles']} run={s['runS']:.1f}s mJ/tile before/mean/after baseline "
          f"{e['before']:.1f}/{e['mean']:.1f}/{e['after']:.1f}; SoC run {s['socRunMw']:.0f} mW, idle before/after "
          f"{i['before']:.0f}/{i['after']:.0f} mW; cpu/tile {cpu} ms (app {s['appCpuMsPerTile']:.1f}); pss {s['pssKb']}")


def reanalyse(label, results=os.path.expanduser("~/.cache/bushline-av1/phone-final/results")):
    """Recompute a stored run from its trace, its result file and the recorded codec CPU and PSS."""
    path = os.path.join(OUT, f"{label}.json")
    # A run whose collection crashed has a trace and a result file but no stored counters.
    old = json.load(open(path))["summary"] if os.path.exists(path) else {}
    s = json.load(open(os.path.join(results, f"{label}.json")))["summary"]
    codec = old.get("codecCpuMs") or None
    if codec and "mediaswcodec" in codec:
        codec = None  # recorded under an old process name that never matched: counters were not collected
    report(analyse(label, s, os.path.join(OUT, f"{label}.pftrace"), codec or None, old.get("pssKb"),
                   old.get("codecCpuWindow", "activity")))


if __name__ == "__main__":
    reanalyse(*sys.argv[2:4]) if sys.argv[1] == "--reanalyse" else main()
