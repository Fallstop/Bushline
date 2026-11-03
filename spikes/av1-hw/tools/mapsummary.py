"""One-line summary of a MapBenchActivity result file."""
import json, sys
for p in sys.argv[1:]:
    s = json.load(open(p))["summary"]; f = s["frameInterval"]; i = s["toIdle"]; d = s["decode"]
    print(f"{s['route'][:44]:44} frames={s['frames']} interval p50/p90/p99={f.get('p50Ms',0):.1f}/{f.get('p90Ms',0):.1f}/"
          f"{f.get('p99Ms',0):.1f} ms >8.4ms={s['over8ms']*100:.1f}% >16.7ms={s['over16ms']*100:.1f}% "
          f"afterAnimation p50/max={s['afterAnimation'].get('p50Ms',0):.0f}/{s['afterAnimation'].get('maxMs',0):.0f} ms "
          f"toIdle p50/max={i.get('p50Ms',0):.0f}/{i.get('maxMs',0):.0f} ms timeouts={s['timeouts']} fallbacks={s['fallbacks']} wall={s['wallMs']/1e3:.1f}s appCpu={s['appCpuMs']} ms "
          f"decodes={s['decodes']} decode p50={d.get('p50Ms',0):.1f} fetched={s['fetchedFromServer']} pss={s['pssKb']//1024} MB pssMax={s['pssMaxKb']//1024} MB")
