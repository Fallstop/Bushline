// Route geometry, metrics and formatting shared by every screen.
window.BL = window.BL || {};
BL.geo = (() => {
  const T = BL.terrain, D = BL.data;
  const CELL = 100, COLS = T.W / CELL, ROWS = T.H / CELL;

  function catmull(pts, perSeg = 6) {
    if (pts.length < 3) return pts.map((p) => [...p]);
    const out = [];
    for (let i = 0; i < pts.length - 1; i++) {
      const p0 = pts[Math.max(0, i - 1)], p1 = pts[i], p2 = pts[i + 1], p3 = pts[Math.min(pts.length - 1, i + 2)];
      for (let s = 0; s < perSeg; s++) {
        const t = s / perSeg, t2 = t * t, t3 = t2 * t;
        out.push([0, 1].map((k) => 0.5 * (2 * p1[k] + (-p0[k] + p2[k]) * t
          + (2 * p0[k] - 5 * p1[k] + 4 * p2[k] - p3[k]) * t2 + (-p0[k] + 3 * p1[k] - 3 * p2[k] + p3[k]) * t3)));
      }
    }
    out.push([...pts[pts.length - 1]]);
    return out;
  }
  const worldLen = (pts) => pts.reduce((s, p, i) => (i ? s + Math.hypot(p[0] - pts[i - 1][0], p[1] - pts[i - 1][1]) : 0), 0);
  // Scale the illustrative map so the Alpine Crossing measures its published 19.4 km.
  const MPU = 19400 / worldLen(catmull(D.TAC));

  function build(id, name, ctrl, opts = {}) {
    const dense = opts.smooth === false ? ctrl : catmull(ctrl);
    const pts = [];
    let d = 0;
    dense.forEach((p, i) => {
      if (i) {
        const q = dense[i - 1], seg = Math.hypot(p[0] - q[0], p[1] - q[1]), n = Math.max(1, Math.ceil(seg / 3));
        for (let s = 1; s <= n; s++) {
          const x = q[0] + (p[0] - q[0]) * (s / n), y = q[1] + (p[1] - q[1]) * (s / n);
          d += (seg / n) * MPU;
          pts.push({ x, y, d, e: T.elev(x, y) });
        }
      } else pts.push({ x: p[0], y: p[1], d: 0, e: T.elev(p[0], p[1]) });
    });
    const route = { id, name, ctrl, pts, len: d, ...opts };
    Object.assign(route, stats(pts, 0, pts.length - 1));
    route.pois = D.POIS.map((poi) => ({ poi, i: nearestIndex(pts, poi.x, poi.y) }))
      .filter((r) => Math.hypot(pts[r.i].x - r.poi.x, pts[r.i].y - r.poi.y) < 32)
      .sort((a, b) => a.i - b.i);
    return route;
  }

  function stats(pts, a, b) {
    let up = 0, down = 0, ref = pts[a].e, hours = 0;
    for (let i = a + 1; i <= b; i++) {
      const diff = pts[i].e - ref;
      if (Math.abs(diff) > 4) { if (diff > 0) up += diff; else down -= diff; ref = pts[i].e; }
      const dm = pts[i].d - pts[i - 1].d;
      hours += dm / 1000 / tobler((pts[i].e - pts[i - 1].e) / Math.max(dm, 0.1));
    }
    return { dist: pts[b].d - pts[a].d, up, down, hours, minE: Math.min(...pts.slice(a, b + 1).map((p) => p.e)),
      maxE: Math.max(...pts.slice(a, b + 1).map((p) => p.e)) };
  }
  // Tobler's hiking function, km/h, slowed 15% for loaded packs on rough alpine ground.
  const tobler = (slope) => 0.85 * 6 * Math.exp(-3.5 * Math.abs(slope + 0.05));

  function nearestIndex(pts, x, y) {
    let best = 0, bd = Infinity;
    pts.forEach((p, i) => { const dd = (p.x - x) ** 2 + (p.y - y) ** 2; if (dd < bd) { bd = dd; best = i; } });
    return best;
  }
  function distToPolyline(pts, x, y) {
    let best = Infinity;
    for (let i = 1; i < pts.length; i++) {
      const a = pts[i - 1], b = pts[i], vx = b.x - a.x, vy = b.y - a.y, l2 = vx * vx + vy * vy || 1;
      const t = Math.max(0, Math.min(1, ((x - a.x) * vx + (y - a.y) * vy) / l2));
      best = Math.min(best, Math.hypot(a.x + vx * t - x, a.y + vy * t - y));
    }
    return best;
  }
  function corridorCells(route, widthM) {
    const halfU = widthM / 2 / MPU, cells = [];
    for (let r = 0; r < ROWS; r++) for (let c = 0; c < COLS; c++) {
      const cx = c * CELL + CELL / 2, cy = r * CELL + CELL / 2;
      if (distToPolyline(route.pts, cx, cy) < halfU + CELL * 0.62) cells.push(r * COLS + c);
    }
    return cells;
  }
  const cellCenter = (id) => ({ x: (id % COLS) * CELL + CELL / 2, y: Math.floor(id / COLS) * CELL + CELL / 2 });

  const bearing = (a, b) => (Math.atan2(b.x - a.x, -(b.y - a.y)) * 180 / Math.PI + 360) % 360;
  const CARD = ['N', 'NE', 'E', 'SE', 'S', 'SW', 'W', 'NW'];
  const cardinal = (deg) => CARD[Math.round(deg / 45) % 8];
  const nztm = (x, y) => ({ e: Math.round(1818400 + x * MPU), n: Math.round(5667900 - y * MPU) });

  const fmt = {
    km: (m) => (Math.round(m) < 1000 ? `${Math.round(m)} m` : `${(m / 1000).toFixed(m < 10000 ? 2 : 1)} km`),
    kmShort: (m) => (m / 1000).toFixed(1),
    m: (m) => `${Math.round(m).toLocaleString('en-NZ')} m`,
    num: (n) => Math.round(n).toLocaleString('en-NZ'),
    deg: (d) => `${String(Math.round(d) % 360).padStart(3, '0')}°`,
    dur: (h) => { const t = Math.round(h * 60); return t < 60 ? `${t} min` : `${Math.floor(t / 60)} h ${String(t % 60).padStart(2, '0')}`; },
    mb: (mb) => (mb >= 1000 ? `${(mb / 1000).toFixed(2)} GB` : mb >= 100 ? `${Math.round(mb)} MB` : `${mb.toFixed(1)} MB`),
    clock: (mins) => { const t = Math.round(mins) % 1440; return `${String(Math.floor(t / 60)).padStart(2, '0')}:${String(t % 60).padStart(2, '0')}`; },
    grid: (v) => String(v).replace(/(\d)(?=(\d{3})+$)/g, '$1 '),
  };
  const esc = (s) => String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]);

  return { MPU, CELL, COLS, ROWS, build, stats, tobler, nearestIndex, distToPolyline, corridorCells, cellCenter,
    bearing, cardinal, nztm, fmt, esc, catmull };
})();
