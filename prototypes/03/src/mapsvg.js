// Shared map artwork lives once in hidden <defs>; each map view <use>s it.
const SVGNS = 'http://www.w3.org/2000/svg';
const LAYER_IMG = { osm: 'osm', topo: 'topo', imagery: 'imagery', terrain3d: 'imagery' };

const MapKit = {
  T: null,
  painted: {},
  init(T, host) {
    this.T = T;
    const ring = poly => 'M' + poly.map(p => p.join(' ')).join('L') + 'Z';
    const grid = [];
    const km = 1000 / UNIT_M;
    for (let x = km; x < MAP_W; x += km) grid.push(`M${x.toFixed(1)} 0V${MAP_H}`);
    for (let y = km; y < MAP_H; y += km) grid.push(`M0 ${y.toFixed(1)}H${MAP_W}`);
    const river = r => 'M' + chaikin(r.pts).map(p => p.map(v => v.toFixed(1)).join(' ')).join('L');
    host.insertAdjacentHTML('beforeend', `<svg id="map-defs" width="0" height="0" aria-hidden="true" style="position:absolute">
      <defs>
        <image id="img-topo" width="${MAP_W}" height="${MAP_H}" preserveAspectRatio="none"/>
        <image id="img-osm" width="${MAP_W}" height="${MAP_H}" preserveAspectRatio="none"/>
        <image id="img-imagery" width="${MAP_W}" height="${MAP_H}" preserveAspectRatio="none"/>
        <path id="g-grid" d="${grid.join('')}" vector-effect="non-scaling-stroke"/>
        <path id="g-cminor" d="${T.contours.minor}" vector-effect="non-scaling-stroke"/>
        <path id="g-cindex" d="${T.contours.index}" vector-effect="non-scaling-stroke"/>
        <path id="g-bushline" d="${T.bushline}" vector-effect="non-scaling-stroke"/>
        <path id="g-shore" d="${LAKES.map(l => ring(l.poly)).join('')}" vector-effect="non-scaling-stroke"/>
        <path id="g-rivers" d="${RIVERS.map(river).join('')}" vector-effect="non-scaling-stroke"/>
        <path id="g-track" d="${Track.pathD(0, 60.1)}" vector-effect="non-scaling-stroke"/>
        <pattern id="hatch" width="8" height="8" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
          <rect width="8" height="8" fill="#16211b0d"/><path d="M0 0V8" stroke="#16211b40" stroke-width="2"/></pattern>
      </defs></svg>`);
    this.paint('topo');
  },
  paint(key) {
    if (this.painted[key]) return;
    this.painted[key] = true;
    document.getElementById('img-' + key).setAttribute('href', paintLayer(this.T, key));
  },
};

function el(tag, attrs = {}, parent) {
  const n = document.createElementNS(SVGNS, tag);
  for (const [k, v] of Object.entries(attrs)) n.setAttribute(k, v);
  if (parent) parent.appendChild(n);
  return n;
}

const GLYPHS = {
  hut: '<path d="M-8 3L0 -7L8 3V10H-8Z" class="g-hut"/><rect x="-2" y="4" width="4" height="6" class="g-door"/>',
  shelter: '<path d="M-9 2L0 -7L9 2" class="g-shelter"/><path d="M-6 2V9M6 2V9" class="g-shelter"/>',
  camp: '<path d="M-8 8L0 -6L8 8Z" class="g-camp"/><path d="M0 -6V8" class="g-camp-pole"/>',
  start: '<circle r="7" class="g-start"/><path d="M-2 -4V5M-2 -4H4L2 -1.5L4 1H-2" class="g-flag"/>',
  road: '<circle r="7" class="g-start"/><path d="M-3 -3H3V3H-3Z" class="g-flag"/>',
  peak: '<path d="M-6 5L0 -6L6 5Z" class="g-peak"/>',
};

function createMap(svg, opt = {}) {
  svg.setAttribute('class', 'map');
  svg.innerHTML = `<g class="m-base">
      <use href="#img-topo" class="m-img"/><use href="#g-grid" class="m-grid"/>
      <use href="#g-cminor" class="m-cminor"/><use href="#g-cindex" class="m-cindex"/>
      <use href="#g-shore" class="m-shore"/><use href="#g-rivers" class="m-rivers"/>
      <use href="#g-bushline" class="m-bushline"/>
      <use href="#g-track" class="m-track-case"/><use href="#g-track" class="m-track"/>
      <rect width="${MAP_W}" height="${MAP_H}" class="m-neat"/>
    </g><g class="m-over"></g><g class="m-labels"></g><g class="m-marks"></g><g class="m-top"></g>`;
  const [base, over, labels, marks, top] = svg.children;
  const M = { svg, over, marks, top, vb: { x: 0, y: 0, w: MAP_W, h: MAP_H }, k: 1, layer: 'topo', onTap: null, onView: null };
  const scaled = [];

  M.setLayer = id => {
    M.layer = id;
    MapKit.paint(LAYER_IMG[id]);
    base.querySelector('.m-img').setAttribute('href', '#img-' + LAYER_IMG[id]);
    svg.dataset.layer = id;
    svg.parentElement.classList.toggle('tilt', id === 'terrain3d');
  };
  M.size = () => {
    const r = svg.getBoundingClientRect();
    return { w: r.width || 360, h: r.height || 500 };
  };
  M.apply = () => {
    const { w, h } = M.size();
    const v = M.vb;
    v.h = (v.w * h) / w;
    v.x = Math.max(-v.w * 0.5, Math.min(MAP_W - v.w * 0.5, v.x));
    v.y = Math.max(-v.h * 0.5, Math.min(MAP_H - v.h * 0.5, v.y));
    svg.setAttribute('viewBox', `${v.x.toFixed(2)} ${v.y.toFixed(2)} ${v.w.toFixed(2)} ${v.h.toFixed(2)}`);
    M.k = v.w / w;
    svg.style.setProperty('--k', M.k);
    svg.classList.toggle('far', M.k > 1.5);
    for (const g of scaled) g.setAttribute('transform', `translate(${g._x} ${g._y}) scale(${M.k})`);
    if (M.onView) M.onView(M);
  };
  // pad: screen px hidden by chrome, so centring and fitting use the visible part.
  const pad = () => (typeof opt.pad === 'function' ? opt.pad() : opt.pad || { t: 0, b: 0 });
  M.center = (cx, cy, w = M.vb.w) => {
    const { w: pw, h: ph } = M.size(), p = pad();
    M.vb.w = Math.max(60, Math.min(MAP_W * 1.4, w));
    const k = M.vb.w / pw;
    M.vb.x = cx - M.vb.w / 2;
    M.vb.y = cy - (p.t + (ph - p.t - p.b) / 2) * k;
    M.apply();
  };
  M.fit = (x0, y0, x1, y1) => {
    const { w: pw, h: ph } = M.size(), p = pad();
    const w = Math.max(x1 - x0, ((y1 - y0) * pw) / Math.max(120, ph - p.t - p.b)) * 1.08;
    M.center((x0 + x1) / 2, (y0 + y1) / 2, w);
  };
  M.zoomBy = (f, cx, cy) => {
    const v = M.vb;
    if (cx == null) { cx = v.x + v.w / 2; cy = v.y + v.h / 2; }
    const nw = Math.max(60, Math.min(MAP_W * 1.4, v.w / f));
    const r = nw / v.w;
    v.x = cx - (cx - v.x) * r;
    v.y = cy - (cy - v.y) * r;
    v.w = nw;
    M.apply();
  };
  M.toMap = (clientX, clientY) => {
    const r = svg.getBoundingClientRect();
    return [M.vb.x + ((clientX - r.left) / r.width) * M.vb.w, M.vb.y + ((clientY - r.top) / r.height) * M.vb.h];
  };
  M.mark = (parent, kind, x, y, attrs = {}) => {
    const { inner = '', ...rest } = attrs;
    const g = el('g', { class: 'mk mk-' + kind, ...rest }, parent || marks);
    g._x = x; g._y = y;
    g.innerHTML = (rest['data-id'] ? '<circle r="22" class="mk-hit"/>' : '') + (GLYPHS[kind] || '') + inner;
    scaled.push(g);
    g.setAttribute('transform', `translate(${x} ${y}) scale(${M.k})`);
    return g;
  };
  M.move = (g, x, y) => { g._x = x; g._y = y; g.setAttribute('transform', `translate(${x} ${y}) scale(${M.k})`); };
  M.unmark = g => { const i = scaled.indexOf(g); if (i >= 0) scaled.splice(i, 1); g.remove(); };
  M.clearScaled = parent => {
    for (let i = scaled.length - 1; i >= 0; i--) if (parent.contains(scaled[i])) scaled.splice(i, 1);
    parent.innerHTML = '';
  };

  if (opt.labels !== false) {
    LABELS.forEach(l => {
      const t = el('text', { x: l.x, y: l.y, class: 'lbl ' + l.cls, transform: `rotate(${l.r} ${l.x} ${l.y})` }, labels);
      t.textContent = l.t;
    });
    PEAKS.forEach(p => M.mark(labels, 'peak', p.x, p.y, {
      inner: `<text x="9" y="4" class="mk-label peak">${p.name} <tspan class="mk-num">${Math.round(MapKit.T.heightAt(p.x, p.y))}</tspan></text>` }));
  }
  if (opt.stops !== false) {
    STOPS.filter(s => s.id !== 'gates2').forEach(s => {
      const label = opt.compact ? '' : `<text x="12" y="4" class="mk-label">${s.name}</text>`;
      M.mark(marks, s.kind, s.x, s.y, { 'data-id': s.id, role: 'button', tabindex: '0', 'aria-label': s.name, inner: label });
    });
  }
  attachGestures(M, opt);
  return M;
}

function attachGestures(M, opt) {
  const svg = M.svg, pts = new Map();
  let start = null, pinch = null;
  svg.addEventListener('pointerdown', e => {
    pts.set(e.pointerId, [e.clientX, e.clientY]);
    svg.setPointerCapture(e.pointerId);
    if (pts.size === 1) start = { x: e.clientX, y: e.clientY, vx: M.vb.x, vy: M.vb.y, t: Date.now(), target: e.target, moved: false };
    if (pts.size === 2) {
      const [a, b] = [...pts.values()];
      pinch = { d: Math.hypot(a[0] - b[0], a[1] - b[1]), w: M.vb.w };
    }
  });
  svg.addEventListener('pointermove', e => {
    if (!pts.has(e.pointerId)) return;
    pts.set(e.pointerId, [e.clientX, e.clientY]);
    if (pinch && pts.size === 2) {
      const [a, b] = [...pts.values()];
      const d = Math.hypot(a[0] - b[0], a[1] - b[1]);
      const c = M.toMap((a[0] + b[0]) / 2, (a[1] + b[1]) / 2);
      M.zoomBy(M.vb.w / (pinch.w * pinch.d / d), c[0], c[1]);
      if (start) start.moved = true;
      return;
    }
    if (!start || opt.pan === false) return;
    const dx = e.clientX - start.x, dy = e.clientY - start.y;
    if (Math.hypot(dx, dy) > 6) start.moved = true;
    if (!start.moved) return;
    const tilt = svg.parentElement.classList.contains('tilt') ? 1.6 : 1;
    M.vb.x = start.vx - dx * M.k;
    M.vb.y = start.vy - dy * M.k * tilt;
    M.apply();
  });
  const end = e => {
    pts.delete(e.pointerId);
    if (pts.size < 2) pinch = null;
    if (pts.size === 0 && start) {
      if (!start.moved && M.onTap) {
        const mk = start.target.closest && start.target.closest('[data-id]');
        M.onTap(M.toMap(e.clientX, e.clientY), mk ? mk.dataset.id : null, mk);
      }
      start = null;
    }
  };
  svg.addEventListener('pointerup', end);
  svg.addEventListener('pointercancel', e => { pts.delete(e.pointerId); start = null; pinch = null; });
  svg.addEventListener('wheel', e => {
    e.preventDefault();
    const c = M.toMap(e.clientX, e.clientY);
    M.zoomBy(e.deltaY < 0 ? 1.18 : 1 / 1.18, c[0], c[1]);
  }, { passive: false });
  svg.addEventListener('keydown', e => {
    const mk = e.target.closest && e.target.closest('[data-id]');
    if (mk && (e.key === 'Enter' || e.key === ' ') && M.onTap) { e.preventDefault(); M.onTap([mk._x, mk._y], mk.dataset.id, mk); }
  });
}

function scaleBar(M) {
  const mPerPx = M.k * UNIT_M;
  const nice = [100, 200, 500, 1000, 2000, 5000, 10000].find(v => v / mPerPx >= 56) || 10000;
  return { px: Math.round(nice / mPerPx), label: nice >= 1000 ? `${nice / 1000} km` : `${nice} m` };
}
