'use strict';
// Illustrative terrain for the Tongariro sample sheet: a height field built from
// shaped bumps plus noise, then rendered to shaded rasters and vector contours.
// Map units: 400 x 560, 1 unit = 50 m. Nothing here is survey data.
(() => {
  const W = 400, H = 560, MPU = 50;
  const NG = { x: 215, y: 290 };
  const g = (x, y, cx, cy, sx, sy, a) => {
    const dx = (x - cx) / sx, dy = (y - cy) / sy;
    return a * Math.exp(-0.5 * (dx * dx + dy * dy));
  };
  const gr = (x, y, cx, cy, sx, sy, ang, a) => {
    const c = Math.cos(ang), s = Math.sin(ang), dx = x - cx, dy = y - cy;
    return g(dx * c + dy * s, -dx * s + dy * c, 0, 0, sx, sy, a);
  };
  const valley = (x, y, ax, ay, bx, by, w, a) => {
    const vx = bx - ax, vy = by - ay;
    const t = BL.clamp(((x - ax) * vx + (y - ay) * vy) / (vx * vx + vy * vy), 0, 1);
    const d = Math.hypot(x - (ax + vx * t), y - (ay + vy * t));
    return a * Math.exp(-0.5 * (d / w) ** 2);
  };

  function base(x, y) {
    let h = 1080;
    h += g(x, y, 70, 780, 170, 170, 850); // Ruapehu's northern flank
    h -= 380 * BL.smooth(170, 10, y); // falls toward Lake Rotoaira
    h -= 150 * BL.smooth(300, 400, x); // Rangipo Desert
    h += gr(x, y, 225, 190, 78, 38, -0.5, 740); // Tongariro massif
    h += gr(x, y, 292, 250, 52, 26, 0.35, 260); // eastern lava shoulder
    h += g(x, y, 180, 190, 13, 12, 350); // Tongariro summit
    h += g(x, y, 232, 200, 9, 9, 60) + g(x, y, 237, 203, 3, 3, -45); // Red Crater
    h += g(x, y, 205, 234, 20, 11, -80); // South Crater floor
    h += g(x, y, 255, 180, 16, 12, -110); // Central Crater
    h += g(x, y, 230, 160, 12, 10, 80) + g(x, y, 230, 160, 5, 5, -60); // North Crater
    h += g(x, y, 275, 160, 7, 6, -45); // Blue Lake basin
    h += g(x, y, 252, 210, 4, 3, -40) + g(x, y, 258, 214, 3, 3, -40) + g(x, y, 254, 202, 3, 3, -30);
    h += valley(x, y, 25, 305, 160, 238, 15, -120); // Mangatepopo Valley
    h += valley(x, y, 275, 228, 400, 252, 17, -110); // Oturere Valley
    h += valley(x, y, 330, 395, 400, 380, 14, -70); // Waihohonu Stream
    h += g(x, y, 128, 300, 16, 12, 420); // Pukekaikiore
    h += g(x, y, 40, 342, 11, 11, 190); // Pukeonake
    h += gr(x, y, 190, 425, 90, 34, 0.15, 230); // Tama saddle
    h += g(x, y, 205, 412, 6, 4, -60) + g(x, y, 172, 424, 8, 5, -70); // Tama Lakes
    h += g(x, y, 50, 18, 70, 28, -140); // Lake Rotoaira basin
    h += (BL.fbm(x / 46, y / 46, 4) - 0.5) * 110;
    h += (BL.fbm(x / 9, y / 9, 3) - 0.5) * 26;
    return h;
  }
  const coneA = 2291 + 45 - base(NG.x, NG.y);
  function height(x, y) {
    let h = base(x, y);
    const r = Math.hypot(x - NG.x, y - NG.y), R = 66;
    if (r < R) {
      const t = 1 - r / R, th = Math.atan2(y - NG.y, x - NG.x);
      h += coneA * t ** 1.55 * (1 + 0.035 * Math.sin(th * 13) * (1 - t));
    }
    return h - 45 * Math.exp(-((r / 4) ** 2));
  }

  const GW = W + 1, GH = H + 1;
  const grid = new Float32Array(GW * GH);
  for (let j = 0; j < GH; j++) for (let i = 0; i < GW; i++) grid[j * GW + i] = height(i, j);
  const node = (i, j) => grid[BL.clamp(j, 0, H) * GW + BL.clamp(i, 0, W)];
  function at(x, y) {
    x = BL.clamp(x, 0, W - 0.001);
    y = BL.clamp(y, 0, H - 0.001);
    const i = Math.floor(x), j = Math.floor(y), fx = x - i, fy = y - j;
    const a = node(i, j), b = node(i + 1, j), c = node(i, j + 1), d = node(i + 1, j + 1);
    return a + (b - a) * fx + (c - a) * fy + (a - b - c + d) * fx * fy;
  }

  // Hillshade per node, lit from the north-west as cartographic convention expects.
  const shade = new Float32Array(GW * GH);
  const L = [-0.52, -0.62, 0.59];
  for (let j = 0; j < GH; j++) {
    for (let i = 0; i < GW; i++) {
      const dx = ((node(i + 1, j) - node(i - 1, j)) / (2 * MPU)) * 1.7;
      const dy = ((node(i, j + 1) - node(i, j - 1)) / (2 * MPU)) * 1.7;
      const len = Math.hypot(dx, dy, 1);
      const dot = (-dx * L[0] - dy * L[1] + L[2]) / len;
      shade[j * GW + i] = BL.clamp((dot - L[2]) * 1.8, -1, 1);
    }
  }
  const shadeAt = (x, y) => {
    const i = Math.min(W - 1, Math.floor(x)), j = Math.min(H - 1, Math.floor(y)), fx = x - i, fy = y - j;
    const a = shade[j * GW + i], b = shade[j * GW + i + 1], c = shade[(j + 1) * GW + i], d = shade[(j + 1) * GW + i + 1];
    return a + (b - a) * fx + (c - a) * fy + (a - b - c + d) * fx * fy;
  };

  const PALETTES = {
    topo: { forest: [200, 222, 180], scrub: [223, 229, 196], tussock: [237, 232, 205], scoria: [233, 221, 213], summit: [246, 243, 239], red: [232, 196, 184], desert: [239, 231, 214], k: 0.5, grain: 0 },
    relief: { forest: [196, 219, 176], scrub: [222, 228, 194], tussock: [236, 230, 203], scoria: [232, 219, 211], summit: [247, 244, 240], red: [232, 194, 182], desert: [238, 229, 212], k: 0.95, grain: 0 },
    osm: { forest: [212, 232, 196], scrub: [235, 238, 214], tussock: [242, 240, 222], scoria: [236, 233, 228], summit: [240, 238, 234], red: [236, 226, 220], desert: [243, 238, 226], k: 0.14, grain: 0 },
    imagery: { forest: [50, 77, 45], scrub: [96, 106, 64], tussock: [146, 136, 96], scoria: [108, 88, 82], summit: [176, 168, 160], red: [142, 66, 50], desert: [158, 142, 118], k: 1.15, grain: 0.13 },
  };
  const mix = (a, b, t) => [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t];

  function raster(style) {
    const p = PALETTES[style], S = 2;
    const cv = document.createElement('canvas');
    cv.width = W * S;
    cv.height = H * S;
    const ctx = cv.getContext('2d');
    const img = ctx.createImageData(cv.width, cv.height), d = img.data;
    for (let py = 0; py < cv.height; py++) {
      for (let px = 0; px < cv.width; px++) {
        const x = (px + 0.5) / S, y = (py + 0.5) / S, h = at(x, y);
        const n = BL.noise(x / 11, y / 11);
        let c = mix(p.forest, p.scrub, BL.smooth(1090, 1150, h + (n - 0.5) * 240));
        c = mix(c, p.tussock, BL.smooth(1340, 1440, h + (n - 0.5) * 140));
        c = mix(c, p.desert, BL.smooth(315, 375, x + n * 40) * (1 - BL.smooth(1300, 1450, h)));
        c = mix(c, p.scoria, BL.smooth(1560, 1660, h + (n - 0.5) * 110));
        c = mix(c, p.red, Math.exp(-((x - 232) ** 2 + (y - 202) ** 2) / 120));
        c = mix(c, p.summit, BL.smooth(2060, 2180, h + (n - 0.5) * 120));
        let f = 1 + p.k * shadeAt(x, y);
        if (p.grain) f *= 1 + (BL.noise(x * 1.7, y * 1.7) - 0.5) * p.grain * 2;
        const o = (py * cv.width + px) * 4;
        d[o] = c[0] * f;
        d[o + 1] = c[1] * f;
        d[o + 2] = c[2] * f;
        d[o + 3] = 255;
      }
    }
    ctx.putImageData(img, 0, 0);
    return cv.toDataURL('image/png');
  }
  const rasterCache = {};
  const rasterFor = (style) => (rasterCache[style] ||= raster(style));

  // Marching squares on a 2-unit lattice, chained into polylines so they can be labelled.
  const SEG = { 1: [[3, 2]], 2: [[2, 1]], 3: [[3, 1]], 4: [[0, 1]], 5: [[3, 0], [2, 1]], 6: [[0, 2]], 7: [[3, 0]],
    8: [[3, 0]], 9: [[0, 2]], 10: [[0, 1], [3, 2]], 11: [[0, 1]], 12: [[3, 1]], 13: [[2, 1]], 14: [[3, 2]] };
  function contourLevel(level, step = 2) {
    const cw = Math.floor(W / step), ch = Math.floor(H / step), nw = cw + 1;
    const v = (i, j) => node(i * step, j * step);
    const pts = new Map(), adj = new Map();
    const edgePoint = (i, j, e) => {
      const key = e === 0 ? (j * nw + i) * 2 : e === 2 ? ((j + 1) * nw + i) * 2 : e === 3 ? (j * nw + i) * 2 + 1 : (j * nw + i + 1) * 2 + 1;
      if (!pts.has(key)) {
        const [ai, aj, bi, bj] = e === 0 ? [i, j, i + 1, j] : e === 2 ? [i, j + 1, i + 1, j + 1] : e === 3 ? [i, j, i, j + 1] : [i + 1, j, i + 1, j + 1];
        const a = v(ai, aj), b = v(bi, bj), t = (level - a) / (b - a);
        pts.set(key, [(ai + (bi - ai) * t) * step, (aj + (bj - aj) * t) * step]);
      }
      return key;
    };
    const link = (a, b) => {
      (adj.get(a) || adj.set(a, []).get(a)).push(b);
      (adj.get(b) || adj.set(b, []).get(b)).push(a);
    };
    for (let j = 0; j < ch; j++) {
      for (let i = 0; i < cw; i++) {
        const code = (v(i, j) > level) << 3 | (v(i + 1, j) > level) << 2 | (v(i + 1, j + 1) > level) << 1 | (v(i, j + 1) > level);
        const segs = SEG[code];
        if (segs) for (const [e1, e2] of segs) link(edgePoint(i, j, e1), edgePoint(i, j, e2));
      }
    }
    const seen = new Set(), chains = [];
    const walk = (start) => {
      const chain = [start];
      seen.add(start);
      let cur = start;
      for (;;) {
        const nb = adj.get(cur).find((k) => !seen.has(k));
        if (nb === undefined) break;
        seen.add(nb);
        chain.push(nb);
        cur = nb;
      }
      if (chain.length > 2 && adj.get(cur).includes(start)) chain.push(start);
      chains.push(chain.map((k) => pts.get(k)));
    };
    for (const [k, list] of adj) if (list.length === 1 && !seen.has(k)) walk(k);
    for (const k of adj.keys()) if (!seen.has(k)) walk(k);
    return chains;
  }
  const toPath = (chains) => {
    let s = '';
    for (const c of chains) {
      if (c.length < 3) continue;
      let last = c[0];
      s += `M${last[0].toFixed(1)} ${last[1].toFixed(1)}`;
      for (let k = 1; k < c.length; k++) {
        const p = c[k];
        if (Math.hypot(p[0] - last[0], p[1] - last[1]) < 1.4 && k < c.length - 1) continue;
        s += `L${p[0].toFixed(1)} ${p[1].toFixed(1)}`;
        last = p;
      }
    }
    return s;
  };
  function contours() {
    let minor = '', index = '';
    const labels = [];
    for (let lv = 600; lv <= 2250; lv += 50) {
      const chains = contourLevel(lv);
      if (lv % 250 === 0) {
        index += toPath(chains);
        for (const c of chains) {
          if (c.length < 50) continue;
          const m = Math.floor(c.length / 2), a = c[m - 2], b = c[m + 2];
          let ang = (Math.atan2(b[1] - a[1], b[0] - a[0]) * 180) / Math.PI;
          if (ang > 90) ang -= 180;
          if (ang < -90) ang += 180;
          const [x, y] = c[m];
          if (labels.every((l) => Math.hypot(l.x - x, l.y - y) > 70)) labels.push({ x, y, ang, text: String(lv) });
        }
      } else minor += toPath(chains);
    }
    return { minor, index, labels };
  }

  BL.terrain = { W, H, MPU, NG, at, rasterFor, contours, E0: 1810000, N0: 5676000 };
})();
