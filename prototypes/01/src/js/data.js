'use strict';
// Simulated content for the concept. Positions are in sample-sheet units (1 unit = 50 m)
// and are illustrative, not surveyed.
(() => {
  const T = BL.terrain;

  // Catmull-Rom through waypoints, resampled at ~1 unit so profiles and following are smooth.
  function buildLine(wps, closed = false) {
    const pts = closed ? [...wps, wps[0]] : wps;
    const P = (k) => pts[BL.clamp(k, 0, pts.length - 1)];
    const out = [];
    for (let k = 0; k < pts.length - 1; k++) {
      const p0 = closed && k === 0 ? wps[wps.length - 1] : P(k - 1), p1 = P(k), p2 = P(k + 1);
      const p3 = closed && k === pts.length - 2 ? wps[1] : P(k + 2);
      const n = Math.max(2, Math.ceil(Math.hypot(p2[0] - p1[0], p2[1] - p1[1])));
      for (let s = 0; s < n; s++) {
        const t = s / n, t2 = t * t, t3 = t2 * t;
        const f = (a, b, c, d) => 0.5 * (2 * b + (-a + c) * t + (2 * a - 5 * b + 4 * c - d) * t2 + (-a + 3 * b - 3 * c + d) * t3);
        out.push([f(p0[0], p1[0], p2[0], p3[0]), f(p0[1], p1[1], p2[1], p3[1])]);
      }
    }
    out.push(pts[pts.length - 1].slice());
    return measure(out);
  }
  function measure(xy) {
    let d = 0;
    return xy.map((p, k) => {
      if (k) d += Math.hypot(p[0] - xy[k - 1][0], p[1] - xy[k - 1][1]) * T.MPU;
      const q = xy[Math.min(k + 1, xy.length - 1)], r = xy[Math.max(k - 1, 0)];
      const brg = ((Math.atan2(q[0] - r[0], -(q[1] - r[1])) * 180) / Math.PI + 360) % 360;
      return { x: p[0], y: p[1], d, e: T.at(p[0], p[1]), brg };
    });
  }
  const stats = (line, a = 0, b = line.length - 1) => {
    let up = 0, down = 0, hi = -1e9, lo = 1e9;
    for (let k = a; k <= b; k++) {
      const e = line[k].e;
      hi = Math.max(hi, e);
      lo = Math.min(lo, e);
      if (k > a) {
        const de = e - line[k - 1].e;
        if (de > 0) up += de; else down -= de;
      }
    }
    const dist = line[b].d - line[a].d;
    // Naismith-style pace: 4.5 km/h plus 10 min per 100 m of climb.
    return { dist, up, down, hi, lo, mins: (dist / 4500) * 60 + up / 10 };
  };
  const nearestIdx = (line, x, y) => {
    let best = 0, bd = 1e9;
    line.forEach((p, k) => {
      const dd = (p.x - x) ** 2 + (p.y - y) ** 2;
      if (dd < bd) { bd = dd; best = k; }
    });
    return best;
  };

  const POIS = {
    whakapapa: { name: 'Whakapapa Village', type: 'trailhead', x: 70, y: 470 },
    mangatepopo: { name: 'Mangatepopo Hut', type: 'hut', x: 92, y: 262, bunks: 20 },
    oturere: { name: 'Oturere Hut', type: 'hut', x: 318, y: 262, bunks: 26 },
    waihohonu: { name: 'Waihohonu Hut', type: 'hut', x: 332, y: 392, bunks: 28 },
    mcarpark: { name: 'Mangatepopo car park', type: 'trailhead', x: 48, y: 290 },
    kcarpark: { name: 'Ketetahi car park', type: 'trailhead', x: 318, y: 22 },
    historic: { name: 'Historic Waihohonu Hut', type: 'heritage', x: 344, y: 404 },
  };
  for (const p of Object.values(POIS)) p.e = T.at(p.x, p.y);

  const TNC = [[70, 470], [78, 440], [88, 400], [84, 360], [88, 300], [92, 268], [120, 258], [152, 243], [170, 240],
    [188, 236], [205, 232], [220, 226], [230, 212], [233, 201], [250, 206], [256, 213], [272, 226], [292, 240],
    [310, 255], [318, 262], [326, 290], [334, 325], [338, 360], [332, 392], [305, 402], [270, 410], [236, 412],
    [212, 418], [180, 430], [150, 445], [120, 458], [92, 466]];
  const TAC = [[48, 290], [70, 280], [92, 268], ...TNC.slice(6, 16), [262, 192], [272, 170], [285, 140], [292, 110],
    [298, 80], [306, 50], [318, 22]];

  const HIKES = [
    { id: 'tnc', name: 'Tongariro Northern Circuit', kind: 'great', region: 'Tongariro National Park', days: '3–4 days',
      line: buildLine(TNC, true), stops: ['whakapapa', 'mangatepopo', 'oturere', 'waihohonu', 'whakapapa'],
      blurb: 'Loop around Ngauruhoe through volcanic craters, the Emerald Lakes and open tussock.' },
    { id: 'tac', name: 'Tongariro Alpine Crossing', kind: 'day', region: 'Tongariro National Park', days: '1 day',
      line: buildLine(TAC), stops: ['mcarpark', 'kcarpark'],
      blurb: 'One-way crossing over Red Crater. Exposed alpine terrain; plan for fast weather change.' },
    { id: 'routeburn', name: 'Routeburn Track', kind: 'great', region: 'Fiordland · Mt Aspiring', days: '2–4 days',
      keys: [[0, 460], [8.8, 1005], [11.3, 1255], [16.5, 890], [24, 750], [33, 530]],
      stopNames: ['Routeburn Shelter', 'Routeburn Falls Hut', 'Lake Mackenzie Hut', 'The Divide'], stopKm: [0, 8.8, 16.5, 33],
      blurb: 'Alpine track linking two national parks via the Harris Saddle.' },
    { id: 'kepler', name: 'Kepler Track', kind: 'great', region: 'Fiordland', days: '3–4 days',
      keys: [[0, 200], [5.6, 210], [13.8, 1085], [20, 1400], [28, 470], [43, 200], [60, 200]],
      stopNames: ['Control gates', 'Luxmore Hut', 'Iris Burn Hut', 'Moturau Hut', 'Rainbow Reach'], stopKm: [0, 13.8, 28, 44.5, 60],
      blurb: 'Ridgeline loop above Lake Te Anau with long beech-forest descents.' },
    { id: 'abel', name: 'Abel Tasman Coast Track', kind: 'great', region: 'Abel Tasman National Park', days: '3–5 days',
      keys: [[0, 5], [8, 120], [15, 20], [24, 160], [33, 10], [45, 140], [60, 5]],
      stopNames: ['Mārahau', 'Anchorage Hut', 'Bark Bay Hut', 'Awaroa Hut', 'Whariwharangi Hut'], stopKm: [0, 12.4, 24, 37, 55],
      blurb: 'Golden-sand coastal walk with tidal crossings that need timing.' },
    { id: 'pouakai', name: 'Pouākai Crossing', kind: 'day', region: 'Taranaki', days: '1 day',
      keys: [[0, 950], [3, 1430], [7, 1180], [10.5, 1400], [14, 1080], [19, 400]],
      stopNames: ['North Egmont', 'Holly Hut', 'Pouākai Hut', 'Mangorei car park'], stopKm: [0, 6.5, 11.6, 19],
      blurb: 'Tarns, the Ahukawakawa wetland and big views of Taranaki Maunga.' },
  ];

  // Off-sheet hikes get a profile from keyframes plus noise; flagged in the UI as simulated.
  function keyedLine(h) {
    const km = h.keys[h.keys.length - 1][0], n = Math.round(km * 20), out = [];
    for (let k = 0; k <= n; k++) {
      const d = (k / n) * km;
      let s = 0;
      while (s < h.keys.length - 2 && h.keys[s + 1][0] < d) s++;
      const [d0, e0] = h.keys[s], [d1, e1] = h.keys[s + 1], t = BL.smooth(0, 1, (d - d0) / (d1 - d0));
      out.push({ x: 0, y: 0, d: d * 1000, e: Math.max(2, e0 + (e1 - e0) * t + (BL.fbm(d * 1.3, h.id.length, 3) - 0.5) * 70), brg: 0 });
    }
    return out;
  }
  for (const h of HIKES) {
    h.onSheet = !!h.line;
    if (!h.line) h.line = keyedLine(h);
    h.stats = stats(h.line);
    h.stopIdx = h.onSheet
      ? h.stops.map((id, k) => (k === h.stops.length - 1 && id === h.stops[0] ? h.line.length - 1 : nearestIdx(h.line, POIS[id].x, POIS[id].y)))
      : h.stopKm.map((km) => Math.round((km / (h.line[h.line.length - 1].d / 1000)) * (h.line.length - 1)));
    h.stopLabels = h.onSheet ? h.stops.map((id) => POIS[id].name) : h.stopNames;
  }

  const SYS = {
    G: { name: 'GPS', shape: 'circle' }, E: { name: 'Galileo', shape: 'square' }, R: { name: 'GLONASS', shape: 'triangle' },
    C: { name: 'BeiDou', shape: 'diamond' }, J: { name: 'QZSS', shape: 'hex' },
  };
  const rnd = BL.rng(7);
  const SATS = [];
  for (const [sys, count] of [['G', 9], ['E', 8], ['R', 6], ['C', 8], ['J', 2]]) {
    for (let k = 0; k < count; k++) {
      const el = 6 + rnd() * 80;
      SATS.push({ id: `${sys}${String(2 + Math.floor(rnd() * 30)).padStart(2, '0')}`, sys, az: rnd() * 360, el,
        base: 18 + el * 0.22 + rnd() * 12, dual: sys !== 'R' && rnd() > 0.35, cn0: 0, used: false });
    }
  }

  // Bytes per 512 px tile are planning assumptions, not measurements.
  const LAYERS = [
    { id: 'topo', name: 'Topo50 style', src: 'Topographic raster', kb: 110,
      details: [{ z: 14, label: 'Trail', note: '1:50k' }, { z: 15, label: 'Close', note: '1:25k' }, { z: 16, label: 'Max', note: '1:12k' }] },
    { id: 'osm', name: 'Outdoor vector', src: 'OpenStreetMap data', kb: 34,
      details: [{ z: 13, label: 'Lite', note: 'paths' }, { z: 14, label: 'Full', note: 'all POIs' }] },
    { id: 'imagery', name: 'Aerial imagery', src: 'Photo raster', kb: 160,
      details: [{ z: 15, label: 'Trail', note: '~5 m' }, { z: 16, label: 'Close', note: '~2.4 m' }, { z: 17, label: 'Max', note: '~1.2 m' }] },
    { id: 'terrain', name: '3D terrain', src: 'Elevation model', kb: 60,
      details: [{ z: 11, label: 'Standard', note: '~60 m' }, { z: 12, label: 'Fine', note: '~30 m' }] },
  ];
  const tileKm = (z) => 31066 / 2 ** z;
  const estimate = (areaKm2, layerId, z) => {
    const layer = LAYERS.find((l) => l.id === layerId);
    let tiles = 0;
    for (let k = 8; k <= z; k++) tiles += Math.max(1, (areaKm2 / tileKm(k) ** 2) * 1.2);
    return { tiles: Math.round(tiles), bytes: tiles * layer.kb * 1000 };
  };

  BL.data = { POIS, HIKES, SATS, SYS, LAYERS, stats, nearestIdx, buildLine, measure, estimate,
    hike: (id) => HIKES.find((h) => h.id === id) };
})();
