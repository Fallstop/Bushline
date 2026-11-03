"""Energy and codec-process CPU for one benchmark run, from the Pixel's on-device power rails (ODPM via Perfetto).

Usage: python3 -I energy.py <label> <seconds budget> [--es key value ...]   (extras are passed to tools/run.sh)

Method: Perfetto samples every rail's cumulative energy (uWs) every 100 ms. The app idles idleBeforeMs/idleAfterMs
around the timed run in the same Activity, and reports the run's boot-clock start/end (Perfetto's default clock).
Net energy = rail energy in the run window minus the mean idle power of the two idle windows times the run time.
Display, modem, radio, Wi-Fi, camera and fingerprint rails are reported but left out of the SoC total.
"""
import json, os, subprocess, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
TP = os.path.expanduser("~/.cache/bushline-av1/perfetto-dl/trace_processor_shell")
OUT = os.path.expanduser("~/.cache/bushline-av1/energy")
NON_SOC = ("display", "modem", "radio", "wifi", "camera", "udfps", "VDD_AUR")
IDLE_MS = 8000
CONFIG = """buffers { size_kb: 32768 fill_policy: RING_BUFFER }
data_sources { config { name: "android.power" android_power_config { battery_poll_ms: 100 collect_power_rails: true
  battery_counters: BATTERY_COUNTER_CURRENT battery_counters: BATTERY_COUNTER_VOLTAGE } } }
duration_ms: %d
"""
CODEC_PROCS = ("media.swcodec", "google.hardware.media.c2@2.0-service")


def adb(*a, check=True, inp=None):
    return subprocess.run(["adb", *a], check=check, capture_output=True, text=True, input=inp).stdout


def proc_cpu():
    """utime+stime in ms for the codec service processes (CLK_TCK is 100 on this phone)."""
    out = {}
    for name in CODEC_PROCS:
        pid = adb("shell", "pidof", name, check=False).strip().split(" ")[0]
        if pid:
            f = adb("shell", "cat", f"/proc/{pid}/stat").split(") ")[1].split()
            out[name] = (int(f[11]) + int(f[12])) * 10
    return out


def pss():
    """TOTAL PSS in KB of the bench app and the codec services, sampled mid-run."""
    out = {}
    pids = {"app": adb("shell", "pidof", "nz.bushline.av1bench", check=False).strip()}
    pids.update({n: adb("shell", "pidof", n, check=False).strip().split(" ")[0] for n in CODEC_PROCS})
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
    cpu0 = proc_cpu()
    proc = subprocess.Popen([os.path.join(HERE, "run.sh"), label, *extras, "--es", "idleBeforeMs", str(IDLE_MS),
                             "--es", "idleAfterMs", str(IDLE_MS)], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    time.sleep(IDLE_MS / 1000 + float(os.environ.get("AV1_MEM_AT_S", "6")))
    memory = pss()
    out, _ = proc.communicate()
    run = subprocess.CompletedProcess(proc.args, proc.returncode, out, "")
    cpu1 = proc_cpu()
    adb("shell", "kill", pid.splitlines()[-1], check=False)
    time.sleep(3)
    local = os.path.join(OUT, f"{label}.pftrace")
    adb("pull", remote, local)
    result = json.load(open(os.path.expanduser(f"~/.cache/bushline-av1/results/{label}.json")))
    s = result["summary"]
    t0, t1, n = s["bootStartNs"], s["bootEndNs"], s["tiles"]
    margin = 500_000_000
    idle = [(t0 - IDLE_MS * 1_000_000 + margin, t0 - margin), (t1 + margin, t1 + IDLE_MS * 1_000_000 - margin)]
    per_rail = {}
    for name, series in rails(local).items():
        e_run = at(series, t1) - at(series, t0)
        p_idle = sum(at(series, b) - at(series, a) for a, b in idle) / sum((b - a) / 1e9 for a, b in idle)
        per_rail[name] = {"runUj": e_run, "idleUw": p_idle, "netUj": e_run - p_idle * (t1 - t0) / 1e9}
    soc = {k: v for k, v in per_rail.items() if not any(x in k for x in NON_SOC)}
    net = sum(v["netUj"] for v in soc.values())
    summary = {"label": label, "route": s["route"], "tiles": n, "runS": (t1 - t0) / 1e9,
               "socNetMj": net / 1e3, "socNetUjPerTile": net / n,
               "socRunMw": sum(v["runUj"] for v in soc.values()) / ((t1 - t0) / 1e9) / 1e3,
               "socIdleMw": sum(v["idleUw"] for v in soc.values()) / 1e3,
               "codecCpuMs": {k: cpu1.get(k, 0) - cpu0.get(k, 0) for k in CODEC_PROCS},
               "appCpuMs": s["appCpuMs"], "pssKb": memory, "latency": s["latency"], "tilesPerSec": s["tilesPerSec"]}
    summary["totalCpuMsPerTile"] = (s["appCpuMs"] + sum(summary["codecCpuMs"].values())) / n
    json.dump({"summary": summary, "rails": per_rail, "runOutput": run.stdout + run.stderr},
              open(os.path.join(OUT, f"{label}.json"), "w"), indent=1)
    top = sorted(soc.items(), key=lambda kv: -kv[1]["netUj"])[:5]
    print(f"{label:24} n={n} run={summary['runS']:.1f}s SoC net={summary['socNetMj']:.0f} mJ "
          f"= {summary['socNetUjPerTile']/1e3:.2f} mJ/tile; SoC {summary['socRunMw']:.0f} mW run vs "
          f"{summary['socIdleMw']:.0f} mW idle; cpu/tile {summary['totalCpuMsPerTile']:.1f} ms "
          f"(codec procs {summary['codecCpuMs']}); pss {memory}; top: " +
          ", ".join(f"{k.replace('power.rails.', '')} {v['netUj']/1e3:.0f}" for k, v in top))


if __name__ == "__main__":
    main()
