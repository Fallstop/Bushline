// Procedural, illustrative Kepler-area terrain. Not survey data.
const MAP_W = 1000;
const MAP_H = 1300;
const UNIT_M = 32; // metres per map unit, used only for the simulated scale bar
const BUSHLINE_M = 1000;

function hash2(i, j) {
  let h = (i * 374761393 + j * 668265263 + 1013904223) | 0;
  h = Math.imul(h ^ (h >>> 13), 1274126177);
  return ((h ^ (h >>> 16)) >>> 0) / 4294967296;
}

function vnoise(x, y) {
  const i = Math.floor(x), j = Math.floor(y);
  const fx = x - i, fy = y - j;
  const u = fx * fx * (3 - 2 * fx), v = fy * fy * (3 - 2 * fy);
  const a = hash2(i, j), b = hash2(i + 1, j), c = hash2(i, j + 1), d = hash2(i + 1, j + 1);
  return a + (b - a) * u + (c - a) * v + (a - b - c + d) * u * v;
}

function fbm(x, y, oct = 5) {
  let s = 0, amp = 0.5, f = 1;
  for (let o = 0; o < oct; o++) {
    s += amp * vnoise(x * f + o * 17.3, y * f - o * 9.1);
    amp *= 0.5;
    f *= 2.03;
  }
  return s;
}

const smooth = (a, b, x) => {
  const t = Math.min(1, Math.max(0, (x - a) / (b - a)));
  return t * t * (3 - 2 * t);
};

// Nearest point on a polyline whose vertices carry a value (height/floor) at index 2.
function nearest(px, py, pts) {
  let best = Infinity, val = 0;
  for (let k = 0; k < pts.length - 1; k++) {
    const [ax, ay, av] = pts[k], [bx, by, bv] = pts[k + 1];
    const dx = bx - ax, dy = by - ay;
    const t = Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)));
    const qx = ax + t * dx - px, qy = ay + t * dy - py;
    const d = qx * qx + qy * qy;
    if (d < best) { best = d; val = av + (bv - av) * t; }
  }
  return [Math.sqrt(best), val];
}

function inPoly(x, y, poly) {
  let inside = false;
  for (let i = 0, j = poly.length - 1; i < poly.length; j = i++) {
    const [xi, yi] = poly[i], [xj, yj] = poly[j];
    if ((yi > y) !== (yj > y) && x < ((xj - xi) * (y - yi)) / (yj - yi) + xi) inside = !inside;
  }
  return inside;
}

const lakeCache = new Map();
function lakeInfo(lake) {
  if (!lakeCache.has(lake)) {
    const xs = lake.poly.map(p => p[0]), ys = lake.poly.map(p => p[1]);
    lakeCache.set(lake, {
      ring: lake.poly.concat([lake.poly[0]]).map(p => [p[0], p[1], 0]),
      box: [Math.min(...xs), Math.min(...ys), Math.max(...xs), Math.max(...ys)],
    });
  }
  return lakeCache.get(lake);
}

function heightAtRaw(x, y) {
  const wx = x + (fbm(x / 140, y / 140, 3) - 0.5) * 110;
  const wy = y + (fbm(x / 140 + 40, y / 140 + 40, 3) - 0.5) * 110;
  const base = 230 + fbm(x / 90, y / 90, 4) * 90;
  let h = base;
  for (const r of RIDGES) {
    const [d, top] = nearest(wx, wy, r.pts);
    const c = base + (top - base) * Math.exp(-((d / r.w) ** 2));
    if (c > h) h = c;
  }
  // Ridged noise adds spurs and gullies, strongest in the alpine zone.
  const rn = 1 - Math.abs(2 * fbm(x / 45, y / 45, 4) - 1);
  h += (rn - 0.55) * 160 * smooth(450, 1300, h) + (fbm(x / 20, y / 20, 3) - 0.5) * 40;
  for (const v of VALLEYS) {
    const [d, floor] = nearest(x, y, v.pts);
    if (h > floor) h = floor + (h - floor) * (0.06 + 0.94 * smooth(v.flat, v.w, d));
  }
  for (const lake of LAKES) {
    const { ring, box } = lakeInfo(lake);
    if (x < box[0] - 90 || x > box[2] + 90 || y < box[1] - 90 || y > box[3] + 90) continue;
    const sd = nearest(x, y, ring)[0];
    if (inPoly(x, y, lake.poly)) return lake.level - 2 - Math.min(60, sd);
    if (sd < 90) h = lake.level + (h - lake.level) * (0.04 + 0.96 * smooth(0, 90, sd));
  }
  return h;
}

function bushlineAt(x, y) {
  return BUSHLINE_M + (fbm(x / 70 + 9, y / 70 - 3, 3) - 0.5) * 110;
}

function buildTerrain(step = 4) {
  const nx = Math.floor(MAP_W / step) + 1, ny = Math.floor(MAP_H / step) + 1;
  const H = new Float32Array(nx * ny), D = new Float32Array(nx * ny);
  for (let j = 0; j < ny; j++) {
    for (let i = 0; i < nx; i++) {
      const x = i * step, y = j * step, h = heightAtRaw(x, y);
      H[j * nx + i] = h;
      D[j * nx + i] = h - bushlineAt(x, y);
    }
  }
  const sample = (G, x, y) => {
    const fx = Math.max(0, Math.min(nx - 1.001, x / step));
    const fy = Math.max(0, Math.min(ny - 1.001, y / step));
    const i = Math.floor(fx), j = Math.floor(fy), u = fx - i, v = fy - j;
    const k = j * nx + i;
    return (G[k] * (1 - u) + G[k + 1] * u) * (1 - v) + (G[k + nx] * (1 - u) + G[k + nx + 1] * u) * v;
  };
  const T = { nx, ny, step, H, D };
  T.heightAt = (x, y) => sample(H, x, y);
  T.aboveBushline = (x, y) => sample(D, x, y) > 0;
  const minor = [], index = [];
  for (let lvl = 250; lvl <= 1700; lvl += 50) (lvl % 250 === 0 ? index : minor).push(contourPath(T, H, lvl, 2));
  T.contours = { minor: minor.join(''), index: index.join('') };
  T.bushline = contourPath(T, D, 0, 2);
  return T;
}

// Marching squares on every `skip`-th sample, chained into smoothed paths.
function contourPath(T, G, level, skip) {
  const nx = Math.floor((T.nx - 1) / skip) + 1, ny = Math.floor((T.ny - 1) / skip) + 1;
  const s = T.step * skip;
  const g = (i, j) => G[j * skip * T.nx + i * skip];
  const pts = new Map(), adj = new Map();
  const edgePoint = (i, j, vertical) => {
    const id = (j * nx + i) * 2 + (vertical ? 1 : 0);
    if (!pts.has(id)) {
      const a = g(i, j), b = vertical ? g(i, j + 1) : g(i + 1, j);
      const t = (level - a) / (b - a);
      pts.set(id, vertical ? [i * s, (j + t) * s] : [(i + t) * s, j * s]);
    }
    return id;
  };
  const link = (a, b) => {
    if (!adj.has(a)) adj.set(a, []);
    if (!adj.has(b)) adj.set(b, []);
    adj.get(a).push(b);
    adj.get(b).push(a);
  };
  for (let j = 0; j < ny - 1; j++) {
    for (let i = 0; i < nx - 1; i++) {
      const a = g(i, j), b = g(i + 1, j), c = g(i + 1, j + 1), d = g(i, j + 1);
      const code = (a > level) * 8 + (b > level) * 4 + (c > level) * 2 + (d > level);
      if (code === 0 || code === 15) continue;
      const top = () => edgePoint(i, j, false), bot = () => edgePoint(i, j + 1, false);
      const left = () => edgePoint(i, j, true), right = () => edgePoint(i + 1, j, true);
      const centreHigh = (a + b + c + d) / 4 > level;
      switch (code) {
        case 1: case 14: link(left(), bot()); break;
        case 2: case 13: link(bot(), right()); break;
        case 3: case 12: link(left(), right()); break;
        case 4: case 11: link(top(), right()); break;
        case 6: case 9: link(top(), bot()); break;
        case 7: case 8: link(left(), top()); break;
        case 5: if (centreHigh) { link(left(), top()); link(bot(), right()); } else { link(left(), bot()); link(top(), right()); } break;
        case 10: if (centreHigh) { link(left(), bot()); link(top(), right()); } else { link(left(), top()); link(bot(), right()); } break;
      }
    }
  }
  const seen = new Set();
  const out = [];
  const walk = start => {
    const chain = [start];
    seen.add(start);
    let cur = start;
    for (;;) {
      const next = adj.get(cur).find(n => !seen.has(n));
      if (next === undefined) break;
      seen.add(next);
      chain.push(next);
      cur = next;
    }
    return chain;
  };
  // Open chains first (start at endpoints), then closed loops.
  for (const [id, n] of adj) if (n.length === 1 && !seen.has(id)) out.push(walk(id));
  for (const id of adj.keys()) if (!seen.has(id)) out.push(walk(id));
  const f = v => Math.round(v * 10) / 10;
  return out.filter(c => c.length > 3).map(c => {
    const p = c.map(id => pts.get(id));
    let d = `M${f(p[0][0])} ${f(p[0][1])}`;
    for (let k = 1; k < p.length - 1; k++) {
      d += `Q${f(p[k][0])} ${f(p[k][1])} ${f((p[k][0] + p[k + 1][0]) / 2)} ${f((p[k][1] + p[k + 1][1]) / 2)}`;
    }
    const last = p[p.length - 1];
    return d + `L${f(last[0])} ${f(last[1])}`;
  }).join('');
}

const PALETTES = {
  topo: { land: [246, 245, 236], forest: [205, 224, 190], tussock: [240, 235, 214], rock: [232, 230, 224], water: [196, 222, 233], shade: 0.32 },
  osm: { land: [238, 240, 229], forest: [194, 218, 178], tussock: [233, 227, 198], rock: [222, 218, 210], water: [170, 204, 220], shade: 0.22 },
  imagery: { land: [74, 92, 58], forest: [38, 66, 42], tussock: [140, 132, 94], rock: [140, 138, 130], water: [30, 64, 78], shade: 0.75 },
};

// Paints a layer into a canvas (browser only) at 2 px per terrain sample.
function paintLayer(T, key) {
  const P = PALETTES[key], scale = 2;
  const w = (T.nx - 1) * scale, h = (T.ny - 1) * scale;
  const cv = document.createElement('canvas');
  cv.width = w;
  cv.height = h;
  const ctx = cv.getContext('2d');
  const img = ctx.createImageData(w, h);
  const unit = T.step / scale;
  for (let py = 0; py < h; py++) {
    for (let px = 0; px < w; px++) {
      const x = px * unit, y = py * unit;
      const e = T.heightAt(x, y);
      const dx = T.heightAt(x + 3, y) - T.heightAt(x - 3, y);
      const dy = T.heightAt(x, y + 3) - T.heightAt(x, y - 3);
      const lum = Math.max(0, Math.min(1.4, 0.82 + (-dx - dy) * 0.0035 * (key === 'imagery' ? 1.5 : 1)));
      let c;
      const water = LAKES.some(l => e < l.level - 1);
      if (water) {
        const depth = Math.min(40, LAKES[0].level - e) * 0.45;
        const ripple = key === 'imagery' ? (fbm(x / 30, y / 30, 2) - 0.5) * 16 : 0;
        c = P.water.map(v => v - depth + ripple);
      } else {
        const grain = key === 'imagery' ? (vnoise(x / 2.2, y / 2.2) - 0.5) * 34 + (fbm(x / 18, y / 18, 3) - 0.5) * 40 : 0;
        const d = T.heightAt(x, y) - bushlineAt(x, y);
        const forestMix = 1 - smooth(-15, 25, d + (key === 'imagery' ? grain * 0.8 : 0));
        const rockMix = smooth(1380, 1520, e + grain * 2);
        c = P.tussock.map((v, i) => v + (P.forest[i] - v) * forestMix);
        c = c.map((v, i) => v + (P.rock[i] - v) * rockMix + grain);
        if (key === 'imagery' && e > 1560) c = c.map(v => v + (232 - v) * smooth(1560, 1640, e + grain * 3));
      }
      const shadeK = water ? 0.15 : P.shade;
      const k = 1 + (lum - 0.82) * shadeK * 2.2;
      const o = (py * w + px) * 4;
      img.data[o] = c[0] * k;
      img.data[o + 1] = c[1] * k;
      img.data[o + 2] = c[2] * k;
      img.data[o + 3] = 255;
    }
  }
  ctx.putImageData(img, 0, 0);
  return cv.toDataURL('image/png');
}

if (typeof module !== 'undefined') module.exports = { buildTerrain, heightAtRaw, bushlineAt };
