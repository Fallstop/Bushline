// Procedural Tongariro-like heightfield, contours, streams and layer painting.
window.BL = window.BL || {};
BL.terrain = (() => {
  const W = 1000, H = 1300, STEP = 2, GW = W / STEP + 1, GH = H / STEP + 1;

  function hash(i, j) {
    let h = (i * 374761393 + j * 668265263) | 0;
    h = Math.imul(h ^ (h >>> 13), 1274126177);
    return ((h ^ (h >>> 16)) >>> 0) / 4294967296;
  }
  const fade = (t) => t * t * (3 - 2 * t);
  const clamp01 = (t) => Math.max(0, Math.min(1, t));
  function vnoise(x, y) {
    const i = Math.floor(x), j = Math.floor(y), u = fade(x - i), v = fade(y - j);
    const a = hash(i, j), b = hash(i + 1, j), c = hash(i, j + 1), d = hash(i + 1, j + 1);
    return a + (b - a) * u + (c - a) * v + (a - b - c + d) * u * v;
  }
  const fbm = (x, y) => 0.55 * vnoise(x / 110, y / 110) + 0.3 * vnoise(x / 40 + 17, y / 40 + 5)
    + 0.15 * vnoise(x / 15 + 3, y / 15 + 31);
  const gauss = (x, y, cx, cy, sx, sy) => Math.exp(-(((x - cx) / sx) ** 2 + ((y - cy) / sy) ** 2));

  const CONES = [
    { x: 480, y: 865, r: 195, top: 2291, crater: 150, gully: 34, pow: 1.15, amp: 900 },
    { x: 585, y: 470, r: 125, top: 1978, crater: 0, gully: 12, pow: 1.5, amp: 400 },
    { x: 675, y: 552, r: 78, top: 1886, crater: 70, gully: 8, pow: 1.4, amp: 250 },
  ];
  const FLATS = [
    { x: 515, y: 610, rx: 78, ry: 44, h: 1660 },
    { x: 722, y: 440, rx: 40, ry: 50, h: 1700 },
    { x: 738, y: 532, rx: 26, ry: 20, h: 1730 },
    { x: 766, y: 352, rx: 34, ry: 24, h: 1720 },
  ];

  function base(x, y) {
    let h = 1170 + 480 * gauss(x, y, 620, 560, 330, 300);
    h += 280 * gauss(x, y, 760, 290, 170, 250);
    h -= 560 * Math.pow(clamp01((380 - y) / 380), 1.35) * (0.55 + 0.45 * clamp01(x / 600));
    h -= 330 * gauss(x, y, 90, 20, 280, 160);
    const vy = 768 - 0.1 * (x - 100);
    h -= 115 * Math.exp(-(((y - vy) / 46) ** 2)) * clamp01((470 - x) / 220);
    h -= 110 * gauss(x, y, 960, 760, 170, 260);
    return h + (fbm(x, y) - 0.5) * 90;
  }
  function coneAt(c, x, y) {
    const dx = x - c.x, dy = y - c.y, r = Math.hypot(dx, dy) / c.r;
    if (r >= 1) return 0;
    const th = Math.atan2(dy, dx);
    const gully = c.gully * Math.sin(th * 23 + 5 * vnoise(x / 28, y / 28)) * r * (1 - r) * 4;
    const crater = c.crater * Math.exp(-((r / 0.1) ** 2));
    return c.amp * Math.pow(1 - r, c.pow) + gully - crater;
  }
  function raw(x, y) {
    let h = base(x, y);
    for (const c of CONES) h += coneAt(c, x, y);
    for (const f of FLATS) {
      const d = Math.hypot((x - f.x) / f.rx, (y - f.y) / f.ry);
      const w = fade(clamp01((1.15 - d) / 0.5));
      h += (f.h + (vnoise(x / 9, y / 9) - 0.5) * 6 - h) * w;
    }
    return h;
  }
  // Tune cone amplitudes so the summit rims land on their published heights.
  for (let k = 0; k < 4; k++) {
    for (const c of CONES) {
      let peak = -1e9;
      for (let a = 0; a < 24; a++) for (const f of [0, 0.06, 0.12, 0.18]) {
        peak = Math.max(peak, raw(c.x + f * c.r * Math.cos(a), c.y + f * c.r * Math.sin(a)));
      }
      c.amp += c.top - peak;
    }
  }

  const grid = new Float32Array(GW * GH);
  for (let j = 0; j < GH; j++) for (let i = 0; i < GW; i++) grid[j * GW + i] = raw(i * STEP, j * STEP);

  function elev(x, y) {
    const gx = Math.max(0, Math.min(GW - 1.001, x / STEP)), gy = Math.max(0, Math.min(GH - 1.001, y / STEP));
    const i = Math.floor(gx), j = Math.floor(gy), u = gx - i, v = gy - j, k = j * GW + i;
    return grid[k] * (1 - u) * (1 - v) + grid[k + 1] * u * (1 - v) + grid[k + GW] * (1 - u) * v + grid[k + GW + 1] * u * v;
  }

  // Marching squares over a 4-unit lattice; segments are emitted as separate subpaths.
  function contours(interval = 20, indexEvery = 100) {
    const S = 2, minor = [], index = [], labels = [];
    const at = (i, j) => grid[j * S * GW + i * S];
    const cols = (GW - 1) / S, rows = (GH - 1) / S, cs = STEP * S;
    const f1 = (n) => n.toFixed(1);
    for (let j = 0; j < rows; j++) for (let i = 0; i < cols; i++) {
      const a = at(i, j), b = at(i + 1, j), c = at(i + 1, j + 1), d = at(i, j + 1);
      const lo = Math.min(a, b, c, d), hi = Math.max(a, b, c, d);
      for (let L = Math.ceil(lo / interval) * interval; L < hi; L += interval) {
        const x0 = i * cs, y0 = j * cs, pts = [];
        const edge = (p, q, ax, ay, bx, by) => {
          if ((p < L) !== (q < L)) { const t = (L - p) / (q - p); pts.push([ax + (bx - ax) * t, ay + (by - ay) * t]); }
        };
        edge(a, b, x0, y0, x0 + cs, y0); edge(b, c, x0 + cs, y0, x0 + cs, y0 + cs);
        edge(c, d, x0 + cs, y0 + cs, x0, y0 + cs); edge(d, a, x0, y0 + cs, x0, y0);
        const out = L % indexEvery === 0 ? index : minor;
        for (let k = 0; k + 1 < pts.length; k += 2) {
          out.push(`M${f1(pts[k][0])} ${f1(pts[k][1])}L${f1(pts[k + 1][0])} ${f1(pts[k + 1][1])}`);
          if (out === index && hash(i * 7 + L, j * 3) > 0.993) {
            const ang = Math.atan2(pts[k + 1][1] - pts[k][1], pts[k + 1][0] - pts[k][0]) * 180 / Math.PI;
            labels.push({ x: (pts[k][0] + pts[k + 1][0]) / 2, y: (pts[k][1] + pts[k + 1][1]) / 2, L, ang });
          }
        }
      }
    }
    const spaced = [];
    for (const l of labels) if (spaced.every((s) => Math.hypot(s.x - l.x, s.y - l.y) > 140)) spaced.push(l);
    return { minor: minor.join(''), index: index.join(''), labels: spaced.slice(0, 18) };
  }

  // Streams follow steepest descent from seeded sources on the upper flanks.
  function streams() {
    const out = [];
    for (let s = 0; s < 70; s++) {
      let x = 60 + hash(s, 1) * 880, y = 80 + hash(s, 2) * 1140;
      const e0 = elev(x, y);
      if (e0 < 1350 || e0 > 1850) continue;
      const pts = [[x, y]];
      for (let n = 0; n < 500; n++) {
        const gx = elev(x + 2, y) - elev(x - 2, y), gy = elev(x, y + 2) - elev(x, y - 2), g = Math.hypot(gx, gy);
        if (g < 0.4) break;
        x -= (gx / g) * 3; y -= (gy / g) * 3;
        if (x < 0 || y < 0 || x > W || y > H || elev(x, y) < 620) break;
        if (n % 3 === 0) pts.push([x, y]);
      }
      if (pts.length > 25) out.push('M' + pts.map((p) => p[0].toFixed(1) + ' ' + p[1].toFixed(1)).join('L'));
    }
    return out.join('');
  }

  const PALETTES = {
    topo: { bush: [196, 220, 184], tussock: [240, 241, 230], alpine: [233, 231, 226], red: [238, 218, 206], relief: 0.55, grain: 2 },
    osm: { bush: [211, 230, 202], tussock: [241, 243, 238], alpine: [237, 236, 232], red: [238, 231, 226], relief: 0.22, grain: 0 },
    img: { bush: [48, 74, 44], tussock: [146, 136, 90], alpine: [108, 100, 94], red: [128, 62, 46], relief: 1.15, grain: 16 },
    relief: { bush: [190, 214, 178], tussock: [236, 235, 222], alpine: [226, 222, 214], red: [232, 204, 190], relief: 1.0, grain: 2 },
  };
  function cover(x, y, e) {
    if (Math.hypot(x - 675, y - 552) < 34 + vnoise(x / 8, y / 8) * 14) return 'red';
    const bushline = 1090 + (vnoise(x / 60 + 40, y / 60) - 0.5) * 220;
    if (e < bushline) return 'bush';
    return e < 1470 + (vnoise(x / 45, y / 45 + 9) - 0.5) * 160 ? 'tussock' : 'alpine';
  }
  function paint(ctx, layer) {
    const pal = PALETTES[layer], img = ctx.createImageData(GW, GH), px = img.data;
    const k = 2.4 / (STEP * 2 * 17), Lx = -0.5, Ly = -0.5, Lz = 0.7071, flat = Lz;
    for (let j = 0; j < GH; j++) for (let i = 0; i < GW; i++) {
      const g = j * GW + i, e = grid[g];
      const dx = (grid[g + (i < GW - 1 ? 1 : 0)] - grid[g - (i > 0 ? 1 : 0)]) * k;
      const dy = (grid[g + (j < GH - 1 ? GW : 0)] - grid[g - (j > 0 ? GW : 0)]) * k;
      const n = Math.hypot(dx, dy, 1), s = (-dx * Lx - dy * Ly + Lz) / n;
      const f = 1 + (s - flat) * pal.relief, grain = (hash(i, j) - 0.5) * pal.grain;
      const c = pal[cover(i * STEP, j * STEP, e)], o = g * 4;
      px[o] = c[0] * f + grain; px[o + 1] = c[1] * f + grain; px[o + 2] = c[2] * f + grain; px[o + 3] = 255;
    }
    ctx.putImageData(img, 0, 0);
  }

  return { W, H, GW, GH, elev, contours, streams, paint };
})();
