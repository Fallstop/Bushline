'use strict';
// The sample sheet: raster + vector layers in one SVG world, a screen-space neatline
// collar with NZTM grid labels, and pan / pinch / wheel / tap handling.
(() => {
  const T = BL.terrain, D = BL.data;
  const view = { cx: 200, cy: 300, s: 1, rot: 0 };
  let vw = 400, vh = 600, inset = 0, top = 0, svg, world, neat, tapFn = () => {}, panFn = () => {};
  const state = { layer: 'topo', is3d: false, contours: true, grid: false, pois: true };

  const STREAMS = [
    [[150, 246], [120, 262], [92, 276], [60, 292], [30, 306], [0, 318]],
    [[300, 240], [340, 244], [370, 250], [400, 256]],
    [[336, 398], [360, 392], [400, 382]],
    [[60, 520], [40, 490], [20, 470], [0, 455]],
    [[300, 100], [310, 60], [318, 30], [324, 0]],
  ];
  const ROADS = [
    { cls: 'r-hwy', pts: [[0, 200], [30, 170], [70, 120], [110, 70], [150, 42], [200, 30], [260, 26], [400, 18]] },
    { cls: 'r-hwy', pts: [[392, 0], [388, 200], [384, 400], [392, 560]] },
    { cls: 'r-hwy', pts: [[0, 420], [40, 452], [70, 470]] },
    { cls: 'r-minor', pts: [[36, 182], [38, 232], [48, 290]] },
    { cls: 'r-minor', pts: [[318, 22], [314, 24]] },
  ];
  const WATER = [
    { name: 'Lake Rotoaira', cx: 40, cy: 8, rx: 48, ry: 16, lx: 52, ly: 34 },
    { name: 'Blue Lake', cx: 275, cy: 160, rx: 6, ry: 4, lx: 290, ly: 152 },
    { name: 'Emerald Lakes', cx: 252, cy: 210, rx: 3, ry: 2.4, lx: 270, ly: 207, emerald: true },
    { cx: 258, cy: 215, rx: 2.6, ry: 2, emerald: true }, { cx: 254, cy: 203, rx: 2.2, ry: 1.8, emerald: true },
    { name: 'Tama Lakes', cx: 205, cy: 412, rx: 6, ry: 4, lx: 190, ly: 400 }, { cx: 172, cy: 424, rx: 7, ry: 4.5 },
  ];
  const LABELS = [
    { x: 215, y: 290, t: 'Ngauruhoe', sub: '2291', cls: 'l-peak', peak: 1 },
    { x: 180, y: 190, t: 'Tongariro', sub: '1981', cls: 'l-peak', peak: 1 },
    { x: 233, y: 199, t: 'Red Crater', sub: '1886', cls: 'l-peak', peak: 1, minS: 1.1 },
    { x: 128, y: 300, t: 'Pukekaikiore', cls: 'l-peak', peak: 1, minS: 1.2 },
    { x: 40, y: 342, t: 'Pukeonake', cls: 'l-peak', peak: 1, minS: 1.2 },
    { x: 205, y: 238, t: 'SOUTH CRATER', cls: 'l-area', minS: 1.4 },
    { x: 255, y: 184, t: 'CENTRAL CRATER', cls: 'l-area', minS: 1.6 },
    { x: 95, y: 232, t: 'MANGATEPOPO VALLEY', cls: 'l-area', minS: 0.9 },
    { x: 352, y: 232, t: 'OTURERE VALLEY', cls: 'l-area', minS: 0.9 },
    { x: 362, y: 470, t: 'RANGIPO DESERT', cls: 'l-area' },
    { x: 205, y: 520, t: 'TONGARIRO NATIONAL PARK', cls: 'l-park' },
    { x: 34, y: 548, t: '↙ Ruapehu 2797', cls: 'l-area', minS: 0.6 },
  ];
  const ns = (tag, attrs = {}, html = '') =>
    `<${tag} ${Object.entries(attrs).map(([k, v]) => `${k}="${v}"`).join(' ')}>${html}</${tag}>`;
  const poly = (pts) => 'M' + pts.map((p) => `${p[0].toFixed(1)} ${p[1].toFixed(1)}`).join('L');

  function lbl(x, y, inner, cls, minS = 0, ang = null) {
    return `<g class="lbl ${cls}" data-x="${x}" data-y="${y}" data-mins="${minS}"${ang !== null ? ` data-ang="${ang.toFixed(1)}"` : ''}>${inner}</g>`;
  }
  function build(container) {
    const c = T.contours();
    const water = WATER.map((w) => ns('ellipse', { cx: w.cx, cy: w.cy, rx: w.rx, ry: w.ry, class: w.emerald ? 'w-emerald' : 'w-lake' })).join('');
    const labels = [
      ...LABELS.map((l) => lbl(l.x, l.y,
        (l.peak ? '<path class="pk" d="M0 -4L4 3H-4Z"/>' : '') +
        `<text y="${l.peak ? -8 : 4}" text-anchor="middle">${l.t}</text>` + (l.sub ? `<text class="sub" y="15" text-anchor="middle">${l.sub}</text>` : ''),
        l.cls, l.minS)),
      ...WATER.filter((w) => w.name).map((w) => lbl(w.lx, w.ly, `<text text-anchor="middle">${w.name}</text>`, 'l-water', w.rx < 5 ? 1.3 : 0)),
      ...c.labels.map((l) => lbl(l.x, l.y, `<text text-anchor="middle" y="3.5">${l.text}</text>`, 'l-contour', 1.2, l.ang)),
    ].join('');
    const pois = Object.entries(D.POIS).map(([id, p]) =>
      `<g class="lbl poi poi-${p.type}" data-poi="${id}" data-x="${p.x}" data-y="${p.y}" data-mins="${p.type === 'hut' ? 0 : 1.7}">` +
      `<circle class="hit" r="22"/><rect x="-12" y="-12" width="24" height="24" rx="${p.type === 'hut' ? 5 : 12}"/>` +
      `<g transform="translate(-8 -8) scale(.667)">${BL.icon(p.type === 'hut' ? 'hut' : p.type === 'heritage' ? 'info' : 'flag', 24).replace(/<svg[^>]*>|<\/svg>/g, '')}</g>` +
      `<text x="17" y="4">${p.name}</text></g>`).join('');
    let grid = '';
    for (let x = 0; x <= T.W; x += 20) grid += `M${x} 0V${T.H}`;
    for (let y = 0; y <= T.H; y += 20) grid += `M0 ${y}H${T.W}`;

    container.innerHTML = `
      <svg id="map" class="map-svg" data-layer="topo" role="application" aria-roledescription="map"
        aria-label="Illustrative topographic map of the Tongariro sample sheet. Drag to pan, pinch or use the zoom buttons.">
        <g id="world">
          <image id="m-raster" x="0" y="0" width="${T.W}" height="${T.H}" preserveAspectRatio="none"/>
          <path id="m-grid" class="m-grid" d="${grid}"/>
          <g id="m-contours"><path class="c-minor" d="${c.minor}"/><path class="c-index" d="${c.index}"/></g>
          <g class="m-streams">${STREAMS.map((s) => ns('path', { d: poly(s) })).join('')}</g>
          <g class="m-water">${water}</g>
          <g class="m-roads">${ROADS.map((r) => ns('path', { d: poly(r.pts), class: r.cls + ' case' }) + ns('path', { d: poly(r.pts), class: r.cls })).join('')}</g>
          <g id="m-tracks">${D.HIKES.filter((h) => h.onSheet).map((h) => ns('path', { d: poly(h.line.map((p) => [p.x, p.y])), class: 'trk', 'data-hike': h.id })).join('')}</g>
          <g id="m-cover"></g><g id="m-dl"></g><g id="m-route"></g><g id="m-plot"></g>
          <g id="m-labels">${labels}</g><g id="m-pois">${pois}</g><g id="m-marks"></g>
        </g>
      </svg>
      <svg id="neat" class="neat" aria-hidden="true"></svg>`;
    svg = BL.$('#map');
    world = BL.$('#world');
    neat = BL.$('#neat');
    setLayer('topo');
    bindPointers();
    new ResizeObserver(resize).observe(container);
    resize();
  }

  function resize() {
    const r = svg.getBoundingClientRect();
    vw = r.width || 400;
    vh = r.height || 600;
    apply();
  }
  const minS = () => Math.min(vw / T.W, (vh - inset - top) / T.H) * 0.92;
  function clampView() {
    view.s = BL.clamp(view.s, minS(), 12);
    view.cx = BL.clamp(view.cx, 0, T.W);
    view.cy = BL.clamp(view.cy, 0, T.H);
  }
  function apply() {
    if (!world) return;
    clampView();
    const { cx, cy, s, rot } = view;
    world.setAttribute('transform', `translate(${vw / 2} ${top + (vh - inset - top) / 2}) rotate(${-rot}) scale(${s}) translate(${-cx} ${-cy})`);
    for (const g of world.querySelectorAll('.lbl')) place(g);
    svg.classList.toggle('far', s < 0.75);
    svg.style.transformOrigin = `50% ${top + (vh - inset - top) * 0.55}px`;
    drawNeatline();
    BL.$$('.scalebar').forEach(drawScale);
    panFn(view);
  }

  function place(g) {
    const ang = g.dataset.ang !== undefined ? +g.dataset.ang : view.rot;
    g.setAttribute('transform', `translate(${g.dataset.x} ${g.dataset.y}) rotate(${ang}) scale(${1 / view.s})`);
    g.classList.toggle('hidden', view.s < +(g.dataset.mins || 0));
  }
  function w2s(x, y) {
    const r = (-view.rot * Math.PI) / 180, dx = (x - view.cx) * view.s, dy = (y - view.cy) * view.s;
    return [dx * Math.cos(r) - dy * Math.sin(r) + vw / 2, dx * Math.sin(r) + dy * Math.cos(r) + top + (vh - inset - top) / 2];
  }
  function s2w(px, py) {
    const r = (view.rot * Math.PI) / 180, dx = px - vw / 2, dy = py - top - (vh - inset - top) / 2;
    return [(dx * Math.cos(r) - dy * Math.sin(r)) / view.s + view.cx, (dx * Math.sin(r) + dy * Math.cos(r)) / view.s + view.cy];
  }

  function drawNeatline() {
    // Grid labels live in the collar band, like the margin of a printed sheet.
    const band = 19, m = 6, x0 = band, y0 = top + band, x1 = vw - m, y1 = vh - inset - m;
    let s = `<path class="collar" fill-rule="evenodd" d="M0 ${top}H${vw}V${vh - inset}H0Z M${x0} ${y0}V${y1}H${x1}V${y0}Z"/>`;
    s += `<rect class="frame" x="${x0}" y="${y0}" width="${Math.max(0, x1 - x0)}" height="${Math.max(0, y1 - y0)}"/>`;
    if (view.rot === 0 && !state.is3d) {
      const every = [20, 40, 100, 200].find((n) => n * view.s >= 58) || 200, tick = every >= 100 ? 40 : 20;
      const lab = (km) => `<tspan class="gl-s">${Math.floor(km / 100)}</tspan>${String(km % 100).padStart(2, '0')}`;
      for (let gx = 0; gx <= T.W; gx += tick) {
        const [px] = w2s(gx, view.cy);
        if (px < x0 + 2 || px > x1 - 2) continue;
        s += `<path class="tick" d="M${px} ${y0 - 5}v10"/>`;
        if (gx % every === 0 && px > x0 + 18 && px < x1 - 18) s += `<text class="gl" x="${px}" y="${y0 - 6}" text-anchor="middle">${lab((T.E0 + gx * T.MPU) / 1000)}</text>`;
      }
      for (let gy = 0; gy <= T.H; gy += tick) {
        const [, py] = w2s(view.cx, gy);
        if (py < y0 + 2 || py > y1 - 2) continue;
        s += `<path class="tick" d="M${x0 - 5} ${py}h10"/>`;
        if (gy % every === 0 && py > y0 + 18 && py < y1 - 18) s += `<text class="gl" transform="translate(${x0 - 6} ${py}) rotate(-90)" text-anchor="middle">${lab((T.N0 - gy * T.MPU) / 1000)}</text>`;
      }
    }
    neat.setAttribute('viewBox', `0 0 ${vw} ${vh}`);
    neat.innerHTML = s;
  }
  function drawScale(host) {
    const mpp = T.MPU / view.s, nice = [100, 200, 250, 500, 1000, 2000, 2500, 5000];
    const len = nice.find((n) => n / mpp >= 64) || 5000, px = len / mpp;
    let bars = '';
    for (let k = 0; k < 4; k++) bars += `<rect x="${(k * px) / 4}" y="0" width="${px / 4}" height="5" class="${k % 2 ? 'sb-w' : 'sb-k'}"/>`;
    host.innerHTML = `<svg width="${px + 2}" height="7" viewBox="-1 -1 ${px + 2} 7" aria-hidden="true">${bars}</svg>` +
      `<span>${len >= 1000 ? len / 1000 + ' km' : len + ' m'}</span>`;
    host.setAttribute('aria-label', `Scale bar ${len >= 1000 ? len / 1000 + ' kilometres' : len + ' metres'}`);
  }

  function bindPointers() {
    const pts = new Map();
    let start = null, moved = false, pinch = null, downPoi = null;
    svg.addEventListener('pointerdown', (e) => {
      // Capture retargets pointerup to the svg, so remember what was pressed first.
      downPoi = e.target.closest && e.target.closest('[data-poi]');
      svg.setPointerCapture(e.pointerId);
      pts.set(e.pointerId, [e.clientX, e.clientY]);
      moved = false;
      start = { x: e.clientX, y: e.clientY, cx: view.cx, cy: view.cy };
      if (pts.size === 2) {
        const [a, b] = [...pts.values()];
        pinch = { d: Math.hypot(a[0] - b[0], a[1] - b[1]), s: view.s };
      }
    });
    svg.addEventListener('pointermove', (e) => {
      if (!pts.has(e.pointerId)) return;
      pts.set(e.pointerId, [e.clientX, e.clientY]);
      if (pinch && pts.size === 2) {
        const [a, b] = [...pts.values()];
        view.s = pinch.s * (Math.hypot(a[0] - b[0], a[1] - b[1]) / pinch.d);
        moved = true;
        return apply();
      }
      const dx = e.clientX - start.x, dy = e.clientY - start.y;
      if (!moved && Math.hypot(dx, dy) < 6) return;
      moved = true;
      const r = (view.rot * Math.PI) / 180;
      view.cx = start.cx - (dx * Math.cos(r) - dy * Math.sin(r)) / view.s;
      view.cy = start.cy - (dx * Math.sin(r) + dy * Math.cos(r)) / view.s;
      apply();
      svg.dispatchEvent(new CustomEvent('userpan'));
    });
    const end = (e) => {
      if (!pts.has(e.pointerId)) return;
      pts.delete(e.pointerId);
      if (pts.size < 2) pinch = null;
      if (!moved && pts.size === 0) {
        const r = svg.getBoundingClientRect();
        const [x, y] = s2w(e.clientX - r.left, e.clientY - r.top);
        tapFn(x, y, downPoi ? downPoi.dataset.poi : null);
      }
    };
    svg.addEventListener('pointerup', end);
    svg.addEventListener('pointercancel', (e) => pts.delete(e.pointerId));
    svg.addEventListener('wheel', (e) => {
      e.preventDefault();
      zoomBy(e.deltaY < 0 ? 1.18 : 1 / 1.18);
    }, { passive: false });
  }

  let anim = 0;
  function flyTo(target, ms = 450) {
    cancelAnimationFrame(anim);
    const from = { ...view }, to = { ...view, ...target };
    if (matchMedia('(prefers-reduced-motion: reduce)').matches || ms === 0) {
      Object.assign(view, to);
      return apply();
    }
    let dr = to.rot - from.rot;
    if (dr > 180) dr -= 360;
    if (dr < -180) dr += 360;
    const t0 = performance.now();
    const step = (now) => {
      const t = BL.smooth(0, 1, (now - t0) / ms);
      view.cx = BL.lerp(from.cx, to.cx, t);
      view.cy = BL.lerp(from.cy, to.cy, t);
      view.s = Math.exp(BL.lerp(Math.log(from.s), Math.log(to.s), t));
      view.rot = (from.rot + dr * t + 360) % 360;
      if (t >= 1) view.rot = (to.rot + 360) % 360;
      apply();
      if (t < 1) anim = requestAnimationFrame(step);
    };
    anim = requestAnimationFrame(step);
  }
  const zoomBy = (f) => flyTo({ s: BL.clamp(view.s * f, minS(), 12) }, 180);
  function fitBox(x0, y0, x1, y1, pad = 30) {
    const s = Math.min((vw - pad * 2) / Math.max(10, x1 - x0), (vh - inset - top - pad * 2) / Math.max(10, y1 - y0));
    flyTo({ cx: (x0 + x1) / 2, cy: (y0 + y1) / 2, s: BL.clamp(s, minS(), 6), rot: 0 });
  }
  function fitLine(line, a = 0, b = line.length - 1, pad) {
    const seg = line.slice(a, b + 1);
    fitBox(Math.min(...seg.map((p) => p.x)), Math.min(...seg.map((p) => p.y)), Math.max(...seg.map((p) => p.x)), Math.max(...seg.map((p) => p.y)), pad);
  }

  function setLayer(id) {
    state.layer = id;
    const raster = state.is3d && id === 'topo' ? 'relief' : id;
    BL.$('#m-raster').setAttribute('href', T.rasterFor(raster));
    svg.dataset.layer = id;
  }
  function set3D(on) {
    state.is3d = on;
    svg.classList.toggle('is3d', on);
    setLayer(state.layer);
    apply();
  }
  function setOverlay(key, on) {
    state[key] = on;
    svg.classList.toggle('no-' + key, !on);
  }

  // Selected route, optional highlighted section and walked portion.
  function showRoute(line, opts = {}) {
    const g = BL.$('#m-route');
    if (!line) return void (g.innerHTML = '');
    const { a = 0, b = line.length - 1, walked = -1 } = opts;
    const d = (i, j) => poly(line.slice(i, j + 1).map((p) => [p.x, p.y]));
    let s = `<path class="rt-case" d="${d(0, line.length - 1)}"/>`;
    s += `<path class="rt ${opts.section ? 'rt-dim' : ''}" d="${d(0, line.length - 1)}"/>`;
    if (opts.section) s += `<path class="rt-case" d="${d(a, b)}"/><path class="rt" d="${d(a, b)}"/>`;
    if (walked > a) s += `<path class="rt-walked" d="${d(a, walked)}"/>`;
    g.innerHTML = s;
  }
  function setMark(name, p, kind = 'scrub') {
    let m = BL.$(`#mk-${name}`);
    if (!p) return m && m.remove();
    if (!m) {
      BL.$('#m-marks').insertAdjacentHTML('beforeend', `<g id="mk-${name}" class="mk mk-${kind}"></g>`);
      m = BL.$(`#mk-${name}`);
    }
    const acc = p.acc ? p.acc / T.MPU : 0;
    m.innerHTML = kind === 'you'
      ? `<circle class="acc" cx="${p.x}" cy="${p.y}" r="${acc}"/>` +
        `<g class="lbl" data-x="${p.x}" data-y="${p.y}" data-ang="${p.brg || 0}"><path class="cone" d="M0 0L-16 -40A44 44 0 0 1 16 -40Z"/>` +
        `<circle r="11" class="ring"/><circle r="7.5" class="dot"/></g>`
      : `<g class="lbl" data-x="${p.x}" data-y="${p.y}" data-ang="0"><circle r="9" class="ring"/><circle r="4.5" class="dot"/></g>`;
    place(m.querySelector('.lbl'));
  }

  BL.map = {
    build, view, state, apply, flyTo, zoomBy, fitBox, fitLine, setLayer, set3D, setOverlay, showRoute, setMark, w2s, s2w, poly,
    setInset: (bottom, topPx = top) => { inset = bottom; top = topPx; apply(); },
    visibleBox: () => {
      const a = s2w(0, top), b = s2w(vw, vh - inset);
      return [Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[0], b[0]), Math.max(a[1], b[1])];
    },
    onTap: (fn) => (tapFn = fn),
    onView: (fn) => (panFn = fn),
    selectPoi: (id) => BL.$$('#m-pois .poi').forEach((g) => g.classList.toggle('sel', g.dataset.poi === id)),
    el: () => svg,
  };
})();
