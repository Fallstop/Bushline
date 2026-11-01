"""Measure unobstructed map area per screen state.

usage: uv run --with playwright tools/measure.py [index.html] [--json out.json] [--assert]

Method: inside the visible part of #viewport (clipped to the browser window), every CSS pixel is
tested against the bounding boxes of all visible chrome drawn over the map. Containers with no
paint of their own (transparent, no blur, no shadow) are recursed into so gaps between floating
buttons still count as map. Transient toasts are hidden before measuring. Rounded corners count
as covered, so results slightly under-report map area for both versions alike.
"""
import glob
import json
import pathlib
import sys

from playwright.sync_api import sync_playwright

root = pathlib.Path(__file__).resolve().parent.parent
argv = sys.argv[1:]
json_out = argv.pop(argv.index("--json") + 1) if "--json" in argv else None
args = [a for a in argv if not a.startswith("--")]
target = pathlib.Path(args[0]).resolve() if args else root / "index.html"
SIZES = [(390, 844), (360, 800)]

MEASURE_JS = r"""
() => {
  const app = document.getElementById('app'), vp = document.getElementById('viewport');
  const t = document.getElementById('toast'); if (t) t.classList.remove('show');
  const visible = (el) => {
    const cs = getComputedStyle(el);
    if (el.hidden || cs.display === 'none' || cs.visibility === 'hidden' || +cs.opacity < 0.05) return false;
    const r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  };
  const paints = (el) => {
    const cs = getComputedStyle(el);
    const bg = cs.backgroundColor !== 'rgba(0, 0, 0, 0)' && cs.backgroundColor !== 'transparent';
    return bg || cs.backgroundImage !== 'none' || cs.boxShadow !== 'none'
      || (cs.backdropFilter && cs.backdropFilter !== 'none') || el.children.length === 0;
  };
  const rects = [];
  const walk = (el) => {
    if (!visible(el)) return;
    if (paints(el)) { rects.push(el.getBoundingClientRect()); return; }
    [...el.children].forEach(walk);
  };
  [...app.children].forEach((el) => {
    if (el === vp || el.tagName === 'SCRIPT' || el.tagName === 'svg' && el.getAttribute('width') === '0') return;
    walk(el);
  });
  const v = vp.getBoundingClientRect();
  const x0 = Math.max(0, Math.ceil(v.left)), y0 = Math.max(0, Math.ceil(v.top));
  const x1 = Math.min(innerWidth, Math.floor(v.right)), y1 = Math.min(innerHeight, Math.floor(v.bottom));
  let free = 0, total = 0;
  for (let y = y0; y < y1; y++) {
    const row = rects.filter((r) => y + 0.5 >= r.top && y + 0.5 < r.bottom);
    for (let x = x0; x < x1; x++) {
      total++;
      if (!row.some((r) => x + 0.5 >= r.left && x + 0.5 < r.right)) free++;
    }
  }
  // Tallest unobstructed band across the full map width, a proxy for usable map height.
  let band = 0, run = 0;
  for (let y = y0; y < y1; y++) {
    const blocked = rects.some((r) => y + 0.5 >= r.top && y + 0.5 < r.bottom && r.right - r.left > (x1 - x0) * 0.5);
    run = blocked ? 0 : run + 1; band = Math.max(band, run);
  }
  return { free, total, window: innerWidth * innerHeight, band, chrome: rects.length };
}
"""

STATES = [
    ("explore", None),
    ("poi", "BL.explore.openPoi('red')"),
    ("plot", "BL.app.actions['plot-start']()"),
    ("route", "BL.routes.open('tac')"),
    ("follow", "(() => { const r = BL.app.route('tac'); BL.follow.start(r, BL.routes.section(r)); })()"),
]


def main():
    exe = glob.glob(str(pathlib.Path.home() / ".cache/ms-playwright/chromium_headless_shell-*/*/chrome-headless-shell"))
    results = []
    with sync_playwright() as p:
        b = p.chromium.launch(executable_path=exe[0] if exe else None)
        for w, h in SIZES:
            for name, js in STATES:
                pg = b.new_page(viewport={"width": w, "height": h})
                pg.goto(target.as_uri())
                pg.wait_for_timeout(500)
                if js:
                    pg.evaluate(js)
                pg.wait_for_timeout(900)
                m = pg.evaluate(MEASURE_JS)
                m.update(size=f"{w}x{h}", state=name, pct=round(100 * m["free"] / m["window"], 1))
                results.append(m)
                print(f"{w}x{h} {name:8} map {m['free']:>7} px² = {m['pct']:>5}% of window · tallest clear band {m['band']} px")
                pg.close()
        b.close()
    if json_out:
        pathlib.Path(json_out).write_text(json.dumps(results, indent=1))
    if "--assert" in argv:
        # Floors sit a few points under the refined layout's measured values to catch regressions.
        floors = {"explore": 70, "follow": 66, "poi": 55, "plot": 58, "route": 56}
        low = [f"{r['size']} {r['state']} {r['pct']}% < {floors[r['state']]}%" for r in results if r["pct"] < floors[r["state"]]]
        if low:
            sys.exit("Map area regressed: " + "; ".join(low))


main()
