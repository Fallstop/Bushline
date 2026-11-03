"""One-line summary of a benchmark result file."""
import json, sys
for p in sys.argv[1:]:
    s = json.load(open(p))["summary"]; L = s["latency"]
    print(f"{s.get('route','')[:48]:48} t={s['threads']} n={s['tiles']:4} p50={L['p50Ms']:6.2f} p95={L['p95Ms']:6.2f} "
          f"p99={L['p99Ms']:6.2f} mean={L['meanMs']:6.2f} tiles/s={s['tilesPerSec']:6.1f} appCpu/tile={s['appCpuMsPerTile']:5.2f} "
          f"sessions={s['newSessions']} setup={s['setupMsTotal']:.0f}ms stale={s['staleFrames']}"
          + "".join(f" {k}:p50={v['p50Ms']:.2f}/mean={v['meanMs']:.2f}" for k, v in s.get("stages", {}).items()))
