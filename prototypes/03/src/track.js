// Track geometry: dense points with km, elevation and zone, plus section maths.
function chaikin(pts, rounds = 2) {
  let p = pts;
  for (let r = 0; r < rounds; r++) {
    const out = [p[0]];
    for (let i = 0; i < p.length - 1; i++) {
      const [ax, ay] = p[i], [bx, by] = p[i + 1];
      out.push([ax * 0.75 + bx * 0.25, ay * 0.75 + by * 0.25], [ax * 0.25 + bx * 0.75, ay * 0.25 + by * 0.75]);
    }
    out.push(p[p.length - 1]);
    p = out;
  }
  return p;
}

function zoneOf(e, above) {
  if (!above) return 'forest';
  return e > 1420 ? 'scree' : 'tussock';
}

function buildTrack(T) {
  const pts = [];
  TRACK_LEGS.forEach((leg, li) => {
    const k0 = STOPS[li].km, k1 = STOPS[li + 1].km;
    const p = chaikin(leg);
    const cum = [0];
    for (let i = 1; i < p.length; i++) cum.push(cum[i - 1] + Math.hypot(p[i][0] - p[i - 1][0], p[i][1] - p[i - 1][1]));
    const L = cum[cum.length - 1];
    p.forEach(([x, y], i) => {
      if (li > 0 && i === 0) return;
      pts.push({ x, y, km: k0 + ((k1 - k0) * cum[i]) / L, e: Math.max(185, T.heightAt(x, y)), above: T.aboveBushline(x, y) });
    });
  });
  // Light smoothing so ascent totals are not inflated by noise.
  const e = pts.map(p => p.e);
  pts.forEach((p, i) => {
    const a = e.slice(Math.max(0, i - 2), i + 3);
    p.e = a.reduce((s, v) => s + v, 0) / a.length;
    p.zone = zoneOf(p.e, p.above);
  });
  STOPS.forEach(s => {
    const q = atKmIn(pts, s.km);
    Object.assign(s, { x: q.x, y: q.y, e: q.e, above: q.above });
  });
  return pts;
}

function atKmIn(pts, km) {
  let i = pts.findIndex(p => p.km >= km);
  if (i <= 0) i = i === 0 ? 1 : pts.length - 1;
  const a = pts[i - 1], b = pts[i];
  const t = b.km === a.km ? 0 : (km - a.km) / (b.km - a.km);
  const heading = (Math.atan2(b.x - a.x, -(b.y - a.y)) * 180) / Math.PI;
  return { x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t, e: a.e + (b.e - a.e) * t,
    above: t < 0.5 ? a.above : b.above, zone: t < 0.5 ? a.zone : b.zone, heading: (heading + 360) % 360, i };
}

const Track = {
  pts: [],
  init(T) { this.pts = buildTrack(T); },
  at(km) { return atKmIn(this.pts, km); },
  stop(id) { return STOPS.find(s => s.id === id); },
  nearestKm(x, y) {
    let best = Infinity, km = 0;
    for (const p of this.pts) {
      const d = (p.x - x) ** 2 + (p.y - y) ** 2;
      if (d < best) { best = d; km = p.km; }
    }
    return { km, dist: Math.sqrt(best) };
  },
  slice(a, b) { return this.pts.filter(p => p.km >= a - 1e-6 && p.km <= b + 1e-6); },
  stats(a, b) {
    const s = this.slice(a, b);
    let up = 0, down = 0, above = 0, max = -1, min = 1e9;
    for (let i = 1; i < s.length; i++) {
      const d = s[i].e - s[i - 1].e;
      if (d > 0) up += d; else down -= d;
      if (s[i].above) above += s[i].km - s[i - 1].km;
    }
    s.forEach(p => { max = Math.max(max, p.e); min = Math.min(min, p.e); });
    const dist = b - a;
    return { dist, up, down, max, min, above, hours: dist / 4.5 + up / 600 };
  },
  pathD(a, b) {
    const s = this.slice(a, b);
    if (a > 0) s.unshift(this.at(a));
    s.push(this.at(b));
    return s.map((p, i) => `${i ? 'L' : 'M'}${p.x.toFixed(1)} ${p.y.toFixed(1)}`).join('');
  },
  // Next stop of the given kinds after km.
  nextStop(km, kinds = ['hut', 'shelter', 'camp', 'road', 'start']) {
    return STOPS.find(s => s.km > km + 0.05 && kinds.includes(s.kind));
  },
};

// Profile samples for an arbitrary polyline (plotted routes).
function samplePolyline(T, pts, stepUnits = 6) {
  const out = [];
  let km = 0;
  for (let i = 0; i < pts.length - 1; i++) {
    const [ax, ay] = pts[i], [bx, by] = pts[i + 1];
    const L = Math.hypot(bx - ax, by - ay), n = Math.max(1, Math.round(L / stepUnits));
    for (let k = i ? 1 : 0; k <= n; k++) {
      const x = ax + ((bx - ax) * k) / n, y = ay + ((by - ay) * k) / n;
      const e = Math.max(185, T.heightAt(x, y)), above = T.aboveBushline(x, y);
      out.push({ x, y, km: km + ((L * k) / n) * UNIT_M / 1000, e, above, zone: zoneOf(e, above) });
    }
    km += (L * UNIT_M) / 1000;
  }
  return out;
}

function profileStats(s) {
  let up = 0, down = 0;
  for (let i = 1; i < s.length; i++) {
    const d = s[i].e - s[i - 1].e;
    if (d > 0) up += d; else down -= d;
  }
  const dist = s.length ? s[s.length - 1].km : 0;
  return { dist, up, down, hours: dist / 4.5 + up / 600 };
}

const fmt = {
  m: v => Math.round(v).toLocaleString('en-NZ') + ' m',
  hrs: h => {
    const t = Math.round(h * 4) / 4, hh = Math.floor(t), mm = Math.round((t - hh) * 60);
    return hh ? `${hh} h${mm ? ' ' + mm : ''}` : `${mm} min`;
  },
  bearing: d => `${Math.round(d) % 360}° ${['N', 'NE', 'E', 'SE', 'S', 'SW', 'W', 'NW'][Math.round(d / 45) % 8]}`,
};
