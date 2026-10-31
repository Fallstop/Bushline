// Map tab: crosshair readout, nearby list, POI cards and route plotting.
window.BL = window.BL || {};
BL.explore = (() => {
  const G = BL.geo, V = BL.view, M = BL.map, D = BL.data, A = BL.app, S = BL.state, T = BL.terrain;
  const $ = (id) => document.getElementById(id);
  const TYPE = { hut: 'DOC hut', shelter: 'Shelter', park: 'Road end', peak: 'Summit', lake: 'Lake', spring: 'Spring', feature: 'Landmark' };
  let poiOpen = null, plot = { pts: [], snap: true }, raf = 0, plotCount = 0;

  const panel = () => $('panel-map');
  const icon = (t) => `<span class="poi-ic t-${t}" aria-hidden="true"></span>`;

  function render() {
    if (S.mode === 'plot') return renderPlot();
    if (poiOpen) return renderPoi(poiOpen);
    panel().innerHTML = `
      <div class="readout">
        <div><p class="eyebrow">Under crosshair</p><p class="big"><span id="xElev">–</span><small>m</small></p>
          <p class="mono" id="xGrid">–</p></div>
        <div class="readout-side"><p class="eyebrow">From you</p><p class="mid" id="xDist">–</p><p class="mono" id="xBrg">–</p></div>
      </div>
      <div class="btn-row two">
        <button class="btn" data-act="plot-start"><svg class="ic"><use href="#i-pen"/></svg>Plot a route</button>
        <button class="btn" data-act="save-area"><svg class="ic"><use href="#i-pack"/></svg>Save this area</button>
      </div>
      <h3 class="eyebrow sect">Nearby · from crosshair</h3>
      <ul class="list" id="nearList"></ul>
      <p class="fine">Your position, terrain, huts and tracks are simulated for this concept.</p>`;
    readout();
  }

  function readout() {
    if (S.tab !== 'map' || S.mode !== 'explore' || poiOpen) return;
    const v = V.state, e = T.elev(v.cx, v.cy), g = G.nztm(v.cx, v.cy);
    const dist = Math.hypot(v.cx - S.me.x, v.cy - S.me.y) * G.MPU, brg = G.bearing(S.me, { x: v.cx, y: v.cy });
    if (!$('xElev')) return;
    $('xElev').textContent = G.fmt.num(e);
    $('xGrid').textContent = `E ${G.fmt.grid(g.e)} · N ${G.fmt.grid(g.n)}`;
    $('xDist').textContent = G.fmt.km(dist);
    $('xBrg').textContent = dist < 15 ? 'Here' : `${G.fmt.deg(brg)} ${G.cardinal(brg)}`;
    const near = D.POIS.map((p) => ({ p, d: Math.hypot(p.x - v.cx, p.y - v.cy) * G.MPU, b: G.bearing({ x: v.cx, y: v.cy }, p) }))
      .sort((a, b) => a.d - b.d).slice(0, 5);
    $('nearList').innerHTML = near.map(({ p, d, b }) => `<li><button class="row" data-act="poi" data-id="${p.id}">
      ${icon(p.type)}<span class="row-main"><b>${p.name}</b><small>${TYPE[p.type]}${p.height ? ` · ${p.height} m` : ''}</small></span>
      <span class="row-num"><b>${G.fmt.km(d)}</b><small>${G.fmt.deg(b)}</small></span></button></li>`).join('');
  }

  function renderPoi(id) {
    const p = D.POIS.find((q) => q.id === id), g = G.nztm(p.x, p.y), e = p.height || T.elev(p.x, p.y);
    const routes = S.routes.filter((r) => r.pois.some((q) => q.poi.id === id));
    const d = Math.hypot(p.x - S.me.x, p.y - S.me.y) * G.MPU, b = G.bearing(S.me, p);
    panel().innerHTML = `
      <div class="card-head">${icon(p.type)}<div><p class="eyebrow">${TYPE[p.type]}</p><h2>${p.name}</h2></div>
        <button class="icon-btn" data-act="poi-close" aria-label="Close ${p.name}"><svg class="ic"><use href="#i-close"/></svg></button></div>
      <dl class="facts">
        <div><dt>Elevation</dt><dd>${G.fmt.m(e)}</dd></div>
        <div><dt>From you</dt><dd>${G.fmt.km(d)} · ${G.fmt.deg(b)}</dd></div>
        <div class="wide"><dt>NZTM grid</dt><dd class="mono">E ${G.fmt.grid(g.e)} · N ${G.fmt.grid(g.n)}</dd></div>
      </dl>
      <div class="btn-row two">
        ${D.HUTS[id] ? `<button class="btn" data-act="hut" data-id="${id}"><svg class="ic"><use href="#i-hut"/></svg>Hut details</button>` : ''}
        ${routes.map((r) => `<button class="btn" data-act="open-route" data-id="${r.id}"><svg class="ic"><use href="#i-route"/></svg>${G.esc(r.short || r.name)}</button>`).join('')}
        <button class="btn" data-act="plot-to" data-id="${id}"><svg class="ic"><use href="#i-pen"/></svg>Plot from you</button>
      </div>`;
  }
  function openPoi(id) {
    const p = D.POIS.find((q) => q.id === id);
    poiOpen = id;
    if (S.tab !== 'map') A.setTab('map'); else render();
    if (S.sheet === 'peek') A.setSheet('half');
    V.set({ cx: p.x, cy: p.y, s: Math.max(V.state.s, 1.1) });
    M.scrub({ x: p.x, y: p.y });
  }

  // Plotting: points within 60 m of a track snap to it; consecutive snaps on one track follow it.
  function snapPoint(x, y) {
    if (!plot.snap) return { x, y, snap: null };
    let best = null;
    S.routes.filter((r) => r.kind !== 'Your route').forEach((r) => {
      const i = G.nearestIndex(r.pts, x, y), d = Math.hypot(r.pts[i].x - x, r.pts[i].y - y) * G.MPU;
      if (d < 60 && (!best || d < best.d)) best = { d, r, i };
    });
    return best ? { x: best.r.pts[best.i].x, y: best.r.pts[best.i].y, snap: { id: best.r.id, i: best.i } } : { x, y, snap: null };
  }
  function plotCtrl() {
    const out = [];
    plot.pts.forEach((p, k) => {
      const q = plot.pts[k - 1];
      if (q && q.snap && p.snap && q.snap.id === p.snap.id) {
        const r = A.route(p.snap.id), dir = p.snap.i > q.snap.i ? 1 : -1;
        for (let i = q.snap.i + dir; i !== p.snap.i; i += dir) out.push([r.pts[i].x, r.pts[i].y]);
      }
      out.push([p.x, p.y]);
    });
    return out;
  }
  function plotRoute() { return plot.pts.length > 1 ? G.build('plot', 'Plotted route', plotCtrl(), { smooth: false }) : null; }

  function renderPlot() {
    const r = plotRoute();
    M.plot(plot.pts.map((p) => [p.x, p.y]), r ? r.pts : null);
    panel().innerHTML = `
      <div class="card-head"><div><p class="eyebrow">New route · ${plot.pts.length} point${plot.pts.length === 1 ? '' : 's'}</p><h2>Plot a route</h2></div>
        <button class="icon-btn" data-act="plot-cancel" aria-label="Cancel plotting"><svg class="ic"><use href="#i-close"/></svg></button></div>
      <p class="hint">${plot.pts.length ? 'Keep tapping the map to extend the route.' : 'Tap the map to drop your first point.'}</p>
      <div class="stats4">
        <div><small>Distance</small><b>${r ? G.fmt.km(r.len) : '–'}</b></div><div><small>Ascent</small><b>${r ? G.fmt.m(r.up) : '–'}</b></div>
        <div><small>Descent</small><b>${r ? G.fmt.m(r.down) : '–'}</b></div><div><small>Time</small><b>${r ? G.fmt.dur(r.hours) : '–'}</b></div></div>
      <div class="pf" id="plotPf">${r ? '' : '<p class="empty">Add a second point to see the elevation profile.</p>'}</div>
      <button class="toggle-row" data-act="plot-snap" aria-pressed="${plot.snap}"><span><b>Snap to tracks</b><small>Within 60 m, then follow the track</small></span><i class="switch"></i></button>
      <div class="btn-row four">
        <button class="btn" data-act="plot-undo" ${plot.pts.length ? '' : 'disabled'}><svg class="ic"><use href="#i-undo"/></svg>Undo</button>
        <button class="btn" data-act="plot-clear" ${plot.pts.length ? '' : 'disabled'}><svg class="ic"><use href="#i-trash"/></svg>Clear</button>
        <button class="btn primary wide" data-act="plot-save" ${r ? '' : 'disabled'}><svg class="ic"><use href="#i-check"/></svg>Save route</button>
      </div>`;
    if (r) BL.profile.render($('plotPf'), r, { height: 110, labels: false });
  }
  function startPlot(seed) {
    poiOpen = null; M.scrub(null);
    plot = { pts: seed ? [seed] : [], snap: plot.snap };
    if (S.layer === '3d') { V.set({ tilt: 0 }); A.toast('3D pauses while plotting'); }
    A.mode('plot');
    A.setSheet('half');
    renderPlot();
  }
  function endPlot(rerender = true) {
    A.mode('explore');
    M.plot(null);
    if (S.layer === '3d') V.set({ tilt: 52, rot: 0 });
    if (rerender) render();
  }

  Object.assign(A.actions, {
    poi: (el) => openPoi(el.dataset.id),
    'poi-close': () => { poiOpen = null; M.scrub(null); render(); },
    'plot-start': () => startPlot(),
    'plot-to': (el) => { const p = D.POIS.find((q) => q.id === el.dataset.id); startPlot({ x: S.me.x, y: S.me.y, snap: null }); addPoint(p.x, p.y); },
    'plot-cancel': () => { endPlot(); A.toast('Plotting cancelled'); },
    'plot-undo': () => { plot.pts.pop(); renderPlot(); },
    'plot-clear': () => { const old = plot.pts; plot.pts = []; renderPlot(); A.toast('Points cleared', () => { plot.pts = old; renderPlot(); }); },
    'plot-snap': () => { plot.snap = !plot.snap; renderPlot(); },
    'plot-save': () => {
      const r = plotRoute(); plotCount += 1;
      const saved = G.build(`user-${plotCount}`, `My route ${plotCount}`, plotCtrl(), { smooth: false, kind: 'Your route',
        blurb: 'Plotted in this concept. Check conditions and track status before relying on it.' });
      S.routes.push(saved);
      endPlot(false);
      A.toast(`Route saved · ${G.fmt.km(r.len)}`);
      A.emit('routes');
      BL.routes.open(saved.id);
    },
    'save-area': () => { A.setTab('packs'); BL.packs.selectVisible(); },
  });
  function addPoint(x, y) { plot.pts.push(snapPoint(x, y)); renderPlot(); }

  function init() {
    A.register('map', {
      show: () => { render(); M.puck({ ...S.me, heading: S.heading }); M.route(null); },
      hide: () => { M.scrub(null); },
      tap: (w, target) => {
        if (S.mode === 'plot') return addPoint(w.x, w.y);
        if (target && target.dataset.poi) openPoi(target.dataset.poi);
        else if (poiOpen) A.actions['poi-close']();
      },
    });
    V.onChange(() => { cancelAnimationFrame(raf); raf = requestAnimationFrame(readout); });
    A.on('heading', (h) => { if (S.mode !== 'follow') M.puck({ ...S.me, heading: h }); });
    M.others(S.routes);
  }
  return { init, endPlot, openPoi, render };
})();
