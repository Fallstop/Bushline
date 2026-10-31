'use strict';
// Shared helpers, deterministic noise and the inline icon set.
const BL = (window.BL = {});

BL.$ = (s, r = document) => r.querySelector(s);
BL.$$ = (s, r = document) => [...r.querySelectorAll(s)];
BL.clamp = (v, a, b) => Math.max(a, Math.min(b, v));
BL.lerp = (a, b, t) => a + (b - a) * t;
BL.smooth = (e0, e1, x) => {
  const t = BL.clamp((x - e0) / (e1 - e0), 0, 1);
  return t * t * (3 - 2 * t);
};
BL.esc = (s) =>
  String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]);

BL.fmtInt = (n) => Math.round(n).toLocaleString('en-NZ');
BL.fmtKm = (m) => (m < 10000 ? (m / 1000).toFixed(1) : (m / 1000).toFixed(0)) + ' km';
BL.fmtBytes = (b) => {
  if (b >= 1e9) return (b / 1e9).toFixed(2) + ' GB';
  if (b >= 1e6) return Math.round(b / 1e6) + ' MB';
  return Math.max(1, Math.round(b / 1e3)) + ' KB';
};
BL.fmtDur = (min) => {
  const h = Math.floor(min / 60), m = Math.round(min % 60);
  return h ? `${h} h ${String(m).padStart(2, '0')} min` : `${m} min`;
};
BL.compass = (deg) => ['N', 'NE', 'E', 'SE', 'S', 'SW', 'W', 'NW'][Math.round(((deg % 360) + 360) % 360 / 45) % 8];

BL.rng = (seed) => () => ((seed = (seed * 1664525 + 1013904223) >>> 0) / 4294967296);

// Value noise: cheap, deterministic, good enough for illustrative terrain.
function hash2(i, j) {
  let h = (i * 374761393 + j * 668265263) | 0;
  h = Math.imul(h ^ (h >>> 13), 1274126177);
  return ((h ^ (h >>> 16)) >>> 0) / 4294967296;
}
BL.noise = (x, y) => {
  const i = Math.floor(x), j = Math.floor(y);
  const fx = x - i, fy = y - j;
  const u = fx * fx * (3 - 2 * fx), v = fy * fy * (3 - 2 * fy);
  const a = hash2(i, j), b = hash2(i + 1, j), c = hash2(i, j + 1), d = hash2(i + 1, j + 1);
  return a + (b - a) * u + (c - a) * v + (a - b - c + d) * u * v;
};
BL.fbm = (x, y, oct = 4) => {
  let sum = 0, amp = 0.5, f = 1, norm = 0;
  for (let o = 0; o < oct; o++) {
    sum += amp * BL.noise(x * f + o * 17.3, y * f - o * 9.1);
    norm += amp;
    amp *= 0.5;
    f *= 2.03;
  }
  return sum / norm;
};

// Stroke icons on a 24-unit grid; markup strings so circles are allowed.
const P = (d) => `<path d="${d}"/>`;
const C = (cx, cy, r) => `<circle cx="${cx}" cy="${cy}" r="${r}"/>`;
const ICONS = {
  layers: P('M12 3 3 7.5 12 12l9-4.5L12 3Z') + P('M3 12l9 4.5 9-4.5') + P('M3 16.5 12 21l9-4.5'),
  locate: C(12, 12, 6) + P('M12 2v4M12 18v4M2 12h4M18 12h4') + '<circle cx="12" cy="12" r="1.6" fill="currentColor"/>',
  north: P('M12 3l6 17-6-4-6 4 6-17Z'),
  plus: P('M12 5v14M5 12h14'),
  minus: P('M5 12h14'),
  search: C(11, 11, 6.5) + P('M20 20l-4.2-4.2'),
  download: P('M12 3v12M7 10l5 5 5-5M4 20h16'),
  pause: P('M8.5 5v14M15.5 5v14'),
  play: P('M7.5 4.5v15l12-7.5-12-7.5Z'),
  close: P('M6 6l12 12M18 6 6 18'),
  back: P('M15 5l-7 7 7 7'),
  chev: P('M9 5l7 7-7 7'),
  hut: P('M3 11.5 12 4l9 7.5M5.5 9.5V20h13V9.5M10 20v-5h4v5'),
  plot: P('M4 20l4.5-1 11-11-3.5-3.5-11 11L4 20Z') + P('M13.5 6.5 17 10'),
  trash: P('M4 7h16M9.5 7V4h5v3M6 7l1 13h10l1-13'),
  check: P('M5 12.5l4.5 4.5L19 7'),
  undo: P('M9 14 4 9l5-5M4 9h10.5a5.5 5.5 0 0 1 0 11H11'),
  sat: P('M8.5 12.5 4 8l4-4 4.5 4.5M11.5 15.5 16 20l4-4-4.5-4.5') + P('M8.5 8.5l7 7M8 16l-3 3') + C(9.5, 14.5, 0.5),
  map: P('M9 4 3 6v14l6-2 6 2 6-2V4l-6 2-6-2Z') + P('M9 4v14M15 6v14'),
  peak: P('M2.5 20 9 8.5l3.5 6 2.5-4L21.5 20h-19Z'),
  disk: P('M4 6c0-1.7 3.6-3 8-3s8 1.3 8 3v12c0 1.7-3.6 3-8 3s-8-1.3-8-3V6Z') + P('M4 6c0 1.7 3.6 3 8 3s8-1.3 8-3M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3'),
  cube: P('M12 3l8 4.5v9L12 21l-8-4.5v-9L12 3Z') + P('M12 12l8-4.5M12 12v9M12 12 4 7.5'),
  nav: P('M12 2.5 19 20l-7-3.5L5 20l7-17.5Z'),
  leaf: P('M5 19c0-8 5-13 15-14-1 10-6 15-14 15') + P('M5 19l7-7'),
  refresh: P('M20 11.5A8 8 0 1 0 17.7 17M20 4.5v7h-7'),
  flag: P('M5.5 21V4M5.5 4.5h12l-2.5 4 2.5 4h-12'),
  tree: P('M12 3l6 9h-3.5l4 6H5.5l4-6H6l6-9ZM12 18v3'),
  info: C(12, 12, 9) + P('M12 11v6M12 7.5v.5'),
  route: C(6, 18.5, 2) + C(18, 5.5, 2) + P('M8 18.5h6.5a3.25 3.25 0 0 0 0-6.5h-5a3.25 3.25 0 0 1 0-6.5H16'),
  target: C(12, 12, 8.5) + C(12, 12, 4) + '<circle cx="12" cy="12" r="1" fill="currentColor"/>',
  wifi: P('M2.5 9a14 14 0 0 1 19 0M5.5 12.5a9.5 9.5 0 0 1 13 0M8.5 16a5 5 0 0 1 7 0') + C(12, 19.2, 0.6),
  water: P('M12 3.5c3.5 4.5 6 7.7 6 10.5a6 6 0 0 1-12 0c0-2.8 2.5-6 6-10.5Z'),
  fire: P('M12 21a6 6 0 0 0 6-6c0-4-3-6-4-10-1.5 2-2 3.5-2 5-1-1-1.5-2-1.5-3C8 9 6 11.5 6 15a6 6 0 0 0 6 6Z'),
  bed: P('M3 19V6M3 15h18v4M3 12h7v3M10 11h8a3 3 0 0 1 3 3v1'),
  toilet: P('M7 3h10v7H7zM5 10h14a7 7 0 0 1-14 0ZM9 17l-1 4h8l-1-4'),
};
BL.icon = (name, size = 24, extra = '') =>
  `<svg class="ic ${extra}" viewBox="0 0 24 24" width="${size}" height="${size}" aria-hidden="true" focusable="false">${ICONS[name] || ''}</svg>`;

BL.announce = (msg) => {
  const live = BL.$('#bl-live');
  if (live) live.textContent = msg;
};

// Screen registry and click-action registry, filled by the view modules.
BL.views = {};
BL.sim = { x: 101, y: 259, acc: 4 }; // simulated receiver position, map units
BL.act = {};
