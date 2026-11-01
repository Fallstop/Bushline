// Packs tab: plan an offline pack (corridor or cells), tile pyramid estimate, simulated download.
window.BL = window.BL || {};
BL.packs = (() => {
  const G = BL.geo, V = BL.view, M = BL.map, D = BL.data, A = BL.app, S = BL.state;
  const $ = (id) => document.getElementById(id);
  const ZMIN = 8, ZOOMS = [13, 14, 15, 16, 17];
  const ZNAME = { 12: 'Region overview', 13: 'Valleys & ridges', 14: 'Tracks & huts', 15: 'Streams & spot heights', 16: 'Hut detail', 17: 'Close-up' };
  const P = { view: 'plan', area: 'corridor', routeId: 'tac', width: 2000, cells: new Set(), layers: { osm: true, topo: true, img: false, dem: true }, maxZ: 15, dl: null, confirm: false };
  const layerById = (id) => D.LAYERS.find((l) => l.id === id);
  const CELL_KM = (G.CELL * G.MPU) / 1000;

  // Tile counts use web-mercator tile size at -39.2° latitude; sizes are estimates per layer.
  function estimate(cells, layers, maxZ) {
    const n = cells.length, areaKm2 = n * CELL_KM * CELL_KM, rows = [], mb = {};
    let tiles = 0;
    const tileKm = (z) => 31060 / 2 ** z;
    const levels = [{ z: 12, from: ZMIN }, ...ZOOMS.filter((z) => z <= maxZ).map((z) => ({ z, from: z }))];
    for (const lv of [{ z: 12, from: ZMIN }, ...ZOOMS.map((z) => ({ z, from: z }))]) {
      const row = { z: lv.z, mb: {}, total: 0, tiles: 0, on: lv.z <= maxZ };
      for (let z = lv.from; z <= lv.z; z++) {
        const t = Math.max(1, Math.ceil((areaKm2 / tileKm(z) ** 2) * 1.25 + (z < 12 ? 1 : 0)));
        for (const L of D.LAYERS) {
          if (!layers.includes(L.id) || z > L.maxZ) continue;
          const v = (t * L.kbTile) / 1024;
          row.mb[L.id] = (row.mb[L.id] || 0) + v; row.total += v; row.tiles += t;
        }
      }
      rows.push(row);
      if (row.on) { tiles += row.tiles; for (const k in row.mb) mb[k] = (mb[k] || 0) + row.mb[k]; }
    }
    const total = Object.values(mb).reduce((s, v) => s + v, 0);
    return { rows, mb, total, tiles, areaKm2, levels: levels.length };
  }
  const chosenLayers = () => Object.keys(P.layers).filter((k) => P.layers[k]);
  function selection() {
    if (P.area === 'corridor') return G.corridorCells(A.route(P.routeId), P.width);
    return [...P.cells];
  }

  function drawMap() {
    if (S.tab !== 'packs') return;
    const states = {}, sel = selection(), dl = P.dl;
    if (dl) dl.cells.forEach((id) => { const c = dl.cellDone[id] / dl.levels; states[id] = { s: c >= 1 ? 'done' : 'prog', p: c, busy: dl.busy === id }; });
    else sel.forEach((id) => { states[id] = { s: 'sel' }; });
    let band = '';
    if (P.area === 'corridor' && !dl) {
      const r = A.route(P.routeId);
      band = `<path class="band" d="${M.pathD(r.pts)}" style="stroke-width:${(P.width / G.MPU).toFixed(1)}px"/>`;
    }
    M.cells(states, band);
  }

  function pyramid(est, live) {
    // Width ∝ √bytes, i.e. the side of each level's tile grid: every zoom level doubles it.
    const max = Math.sqrt(Math.max(...est.rows.map((r) => r.total), 0.001));
    return `<div class="pyr" role="group" aria-label="Detail levels. Choose the most detailed level to include.">${est.rows.map((r) => {
      const segs = D.LAYERS.filter((L) => r.mb[L.id]).map((L) => {
        const w = (Math.sqrt(r.total) / max) * (r.mb[L.id] / r.total) * 100, done = live ? live.zDone[r.z] || 0 : 1;
        return `<i style="width:${Math.max(w, 0.8).toFixed(2)}%;--c:${L.color};--f:${(done * 100).toFixed(1)}%"></i>`;
      }).join('');
      const label = r.z === 12 ? 'z8–12' : `z${r.z}`;
      const sel = r.z === P.maxZ;
      const attrs = live ? 'disabled' : `data-act="maxz" data-z="${r.z}" aria-pressed="${sel}"`;
      return `<button class="pyr-row${r.on ? ' on' : ''}${sel ? ' sel' : ''}" ${attrs}
        aria-label="${label}, ${ZNAME[r.z]}, ${G.fmt.mb(r.total)}"><span class="pyr-z">${label}</span>
        <span class="pyr-bar">${segs}</span><span class="pyr-v">${r.on ? '' : '+'}${G.fmt.mb(r.total)}</span>
        <small class="pyr-n">${ZNAME[r.z]}</small></button>`;
    }).join('')}</div>`;
  }

  function renderPlan() {
    const sel = selection(), est = estimate(sel, chosenLayers(), P.maxZ), free = BL.storage.freeGb();
    const routes = S.routes;
    return `
      <div class="seg" role="group" aria-label="Area shape">
        <button data-act="area" data-v="corridor" aria-pressed="${P.area === 'corridor'}">Corridor along route</button>
        <button data-act="area" data-v="grid" aria-pressed="${P.area === 'grid'}">Map cells</button></div>
      ${P.area === 'corridor' ? `
        <div class="chips" role="group" aria-label="Route">${routes.map((r) => `<button class="chip" data-act="pk-route" data-id="${r.id}" aria-pressed="${P.routeId === r.id}">${G.esc(r.short || r.name)}</button>`).join('')}</div>
        <div class="chips" role="group" aria-label="Corridor width">${[500, 1000, 2000, 5000].map((w) => `<button class="chip" data-act="width" data-w="${w}" aria-pressed="${P.width === w}">${w < 1000 ? w + ' m' : w / 1000 + ' km'} wide</button>`).join('')}</div>`
    : `<p class="hint">Tap cells on the map to add or remove them. Each cell is about ${CELL_KM.toFixed(1)} km across.</p>
        <div class="btn-row two"><button class="btn" data-act="cells-visible">Select visible</button><button class="btn" data-act="cells-clear" ${sel.length ? '' : 'disabled'}>Clear cells</button></div>`}
      <h3 class="eyebrow sect">Layers</h3>
      <div class="layer-list">${D.LAYERS.map((L) => `<button class="toggle-row layer" data-act="pk-layer" data-id="${L.id}" aria-pressed="${P.layers[L.id]}">
        <i class="sw" style="--c:${L.color}"></i><span><b>${L.name}</b><small>${L.detail}${L.maxZ < 17 ? ` · to z${L.maxZ}, sharpened beyond` : ''}</small></span>
        <em>${P.layers[L.id] ? G.fmt.mb(est.mb[L.id] || 0) : 'Off'}</em><i class="switch"></i></button>`).join('')}</div>
      <h3 class="eyebrow sect">Detail · tap a level</h3>
      <p class="hint">Each level has four times the tiles of the one above. Bar width shows the tile grid's side.</p>
      ${pyramid(est)}
      <div class="estimate" aria-live="polite">
        <div><small>Estimated size</small><b>${G.fmt.mb(est.total)}</b></div>
        <div><small>Tiles</small><b>${G.fmt.num(est.tiles)}</b></div>
        <div><small>Area</small><b>${Math.round(est.areaKm2)} km²</b></div></div>
      <p class="fine">Estimate from typical tile sizes. Leaves ${free.toFixed(1)} GB free on this simulated device.</p>
      <button class="btn primary block" data-act="dl-start" ${sel.length && est.total > 0 ? '' : 'disabled'}>
        <svg class="ic"><use href="#i-pack"/></svg>${sel.length ? `Download ${G.fmt.mb(est.total)}` : 'Choose an area first'}</button>`;
  }

  function meter(dl) {
    return `<div class="dl-meter"><b>${Math.floor((dl.done / dl.total) * 100)}<small>%</small></b>
        <span><span>${G.fmt.mb(dl.done)} of ${G.fmt.mb(dl.total)}</span><small>${dl.state === 'run' ? `${dl.rate.toFixed(1)} MB/s · ${Math.ceil((dl.total - dl.done) / dl.rate)} s left` : 'Resumes from the last saved tile'}</small></span></div>`;
  }
  function live(dl) {
    const layers = Object.keys(dl.est.mb);
    const phase = dl.zDone[12] >= 1 ? `Overview ready. The pack already works offline while detail fills in (z${dl.curZ}).` : 'Fetching the overview first so the area is usable quickly.';
    return `<div class="stack">${layers.map((k) => `<i style="flex:${dl.est.mb[k]};--c:${layerById(k).color};--f:${((dl.byLayer[k] / dl.est.mb[k]) * 100).toFixed(1)}%"></i>`).join('')}</div>
      <ul class="legend">${layers.map((k) => `<li><i class="sw" style="--c:${layerById(k).color}"></i>${layerById(k).name}<b>${G.fmt.mb(dl.byLayer[k])} / ${G.fmt.mb(dl.est.mb[k])}</b></li>`).join('')}</ul>
      <p class="phase">${phase}</p>${pyramid(dl.est, dl)}`;
  }
  function renderDl() {
    const dl = P.dl;
    const state = dl.state === 'run' ? 'Downloading' : dl.state === 'offline' ? 'Waiting for connection' : 'Paused';
    const run = dl.state === 'run';
    return `<div class="sum">
      <div class="dl-head"><p class="eyebrow"><span class="dot ${dl.state}"></span>${state} · simulated</p><h2>${G.esc(dl.name)}</h2></div>
      <div class="dl-sum"><div id="dlMeter">${meter(dl)}</div>
        <button class="icon-btn solid" data-act="dl-toggle" aria-label="${run ? 'Pause download' : 'Resume download'}"><svg class="ic"><use href="#i-${run ? 'pause' : 'play'}"/></svg></button></div></div>
      <div class="more">${head()}<div id="dlLive">${live(dl)}</div>
      ${P.confirm ? `<div class="confirm" role="alertdialog" aria-label="Cancel download"><p>Cancel this download? Tiles fetched so far are discarded.</p>
        <div class="btn-row two"><button class="btn danger" data-act="dl-discard">Discard download</button><button class="btn" data-act="dl-keep">Keep downloading</button></div></div>`
    : `<div class="btn-row two">
        <button class="btn" data-act="dl-signal" ${run ? '' : 'disabled'}>Drop signal</button>
        <button class="btn" data-act="dl-cancel">Cancel download</button></div>`}</div>`;
  }

  const head = () => `<div class="seg main" role="group" aria-label="Packs view">
      <button data-act="pk-view" data-v="plan" aria-pressed="${P.view === 'plan'}">${P.dl ? 'Download' : 'New pack'}</button>
      <button data-act="pk-view" data-v="storage" aria-pressed="${P.view === 'storage'}">Storage · ${BL.storage.list.length}</button></div>`;
  function planSum() {
    const sel = selection(), est = estimate(sel, chosenLayers(), P.maxZ), r = A.route(P.routeId);
    const what = P.area === 'corridor' ? `${r.short || r.name} · ${P.width < 1000 ? P.width + ' m' : P.width / 1000 + ' km'} corridor` : `${sel.length} map cells`;
    return `<div class="sum"><button class="pk-sum" data-act="sheet" aria-label="${G.esc(what)}. Change area, layers or detail.">
        <span class="eyebrow">New offline pack · simulated</span><b>${G.esc(what)}</b>
        <small>${chosenLayers().map((k) => layerById(k).name).join(' · ')} · to z${P.maxZ} · ${Math.round(est.areaKm2)} km²</small></button>
      <div class="act-row sum-only"><button class="btn primary grow" data-act="dl-start" ${sel.length && est.total > 0 ? '' : 'disabled'}>
          <svg class="ic"><use href="#i-pack"/></svg>${sel.length ? `Download ${G.fmt.mb(est.total)}` : 'Choose an area first'}</button>
        <button class="btn" data-act="pk-view" data-v="storage">Storage · ${BL.storage.list.length}</button></div></div>`;
  }

  function render() {
    const host = $('panel-packs');
    if (P.view === 'storage') { host.innerHTML = head() + '<div id="storageHost"></div>'; BL.storage.render($('storageHost')); }
    else host.innerHTML = P.dl ? renderDl() : planSum() + `<div class="more">${head()}${renderPlan()}</div>`;
    drawMap();
  }

  function startDl() {
    const cells = selection(), layers = chosenLayers(), est = estimate(cells, layers, P.maxZ);
    const r = A.route(P.routeId);
    const name = P.area === 'corridor' ? `${r.name} · ${P.width < 1000 ? P.width + ' m' : P.width / 1000 + ' km'} corridor` : `Custom area · ${cells.length} cells`;
    const origin = P.area === 'corridor' ? r.pts[0] : { x: V.state.cx, y: V.state.cy };
    const order = [...cells].sort((a, b) => {
      const ca = G.cellCenter(a), cb = G.cellCenter(b);
      return P.area === 'corridor' ? G.nearestIndex(r.pts, ca.x, ca.y) - G.nearestIndex(r.pts, cb.x, cb.y)
        : Math.hypot(ca.x - origin.x, ca.y - origin.y) - Math.hypot(cb.x - origin.x, cb.y - origin.y);
    });
    const tasks = [];
    est.rows.filter((row) => row.on).forEach((row) => {
      if (row.z === 12) tasks.push({ z: 12, cells: order, mb: row.mb });
      else order.forEach((id) => tasks.push({ z: row.z, cells: [id], mb: Object.fromEntries(Object.entries(row.mb).map(([k, v]) => [k, v / order.length])) }));
    });
    tasks.forEach((t) => { t.total = Object.values(t.mb).reduce((s, v) => s + v, 0); t.done = 0; });
    P.dl = { name, cells: order, layers, maxZ: P.maxZ, est, tasks, ti: 0, done: 0, total: est.total, rate: 11,
      state: 'run', byLayer: Object.fromEntries(layers.map((k) => [k, 0])), zDone: {}, cellDone: {}, levels: est.levels, busy: null, curZ: 12,
      zTotals: Object.fromEntries(est.rows.map((row) => [row.z, row.total])), zMb: {} };
    order.forEach((id) => { P.dl.cellDone[id] = 0; });
    P.confirm = false;
    render();
    $('sheet').scrollTop = 0;
    A.toast('Download started · simulated');
  }

  function tick() {
    const dl = P.dl;
    if (!dl || dl.state !== 'run') return;
    // Paced so any pack takes ~15 s to watch; the rate shown is part of the simulation.
    dl.rate = Math.max(0.4, dl.total / 16) * (0.8 + Math.random() * 0.4);
    let budget = dl.rate * 0.12;
    while (budget > 0 && dl.ti < dl.tasks.length) {
      const t = dl.tasks[dl.ti], take = Math.min(budget, t.total - t.done), k = t.total ? take / t.total : 1;
      for (const L in t.mb) dl.byLayer[L] += t.mb[L] * k;
      t.done += take; dl.done += take; budget -= take;
      dl.zMb[t.z] = (dl.zMb[t.z] || 0) + take;
      dl.zDone[t.z] = Math.min(1, dl.zMb[t.z] / (dl.zTotals[t.z] || 1));
      dl.busy = t.cells.length === 1 ? t.cells[0] : null; dl.curZ = t.z;
      if (t.done >= t.total - 1e-9) { t.cells.forEach((id) => { dl.cellDone[id] += 1; }); dl.ti += 1; }
    }
    if (dl.ti >= dl.tasks.length) return finish();
    const host = $('dlLive');
    if (host && S.tab === 'packs' && P.view === 'plan') { host.innerHTML = live(dl); $('dlMeter').innerHTML = meter(dl); }
    drawMap();
    tabBadge();
  }
  function finish() {
    const dl = P.dl;
    BL.storage.add({ name: dl.name, cells: dl.cells, layers: dl.layers, maxZ: dl.maxZ, mb: dl.est.mb, areaKm2: dl.est.areaKm2 });
    P.dl = null; P.view = 'storage';
    tabBadge();
    A.toast(`Pack saved · ${G.fmt.mb(dl.total)} · simulated`);
    if (S.tab === 'packs') render();
  }
  function tabBadge() {
    $('packsTabLabel').textContent = P.dl ? `Packs ${Math.floor((P.dl.done / P.dl.total) * 100)}%` : 'Packs';
  }

  Object.assign(A.actions, {
    'pk-view': (el) => { P.view = el.dataset.v; render(); if (P.view === 'storage' && S.sheet === 'peek') A.setSheet('half'); },
    area: (el) => { if (el.dataset.v === 'grid' && P.area === 'corridor') P.cells = new Set(selection()); P.area = el.dataset.v; render(); },
    'pk-route': (el) => { P.routeId = el.dataset.id; render(); fitSelection(); },
    width: (el) => { P.width = +el.dataset.w; render(); },
    'pk-layer': (el) => { P.layers[el.dataset.id] = !P.layers[el.dataset.id]; render(); },
    maxz: (el) => { P.maxZ = +el.dataset.z; render(); },
    'cells-visible': () => selectVisible(),
    'cells-clear': () => { P.cells = new Set(); render(); },
    'dl-start': startDl,
    'dl-toggle': () => { P.dl.state = P.dl.state === 'run' ? 'paused' : 'run'; $('banner').hidden = true; render(); A.toast(P.dl.state === 'run' ? 'Download resumed' : 'Download paused'); },
    'dl-signal': () => {
      P.dl.state = 'offline'; render();
      const b = $('banner');
      b.innerHTML = '<span><b>No connection.</b> Download paused, nothing lost.</span><button class="btn" data-act="dl-reconnect">Reconnect</button>';
      b.hidden = false;
    },
    'dl-reconnect': () => { $('banner').hidden = true; if (P.dl) { P.dl.state = 'run'; render(); A.toast('Back online · resuming from the last tile'); } },
    'dl-cancel': () => { P.confirm = true; render(); },
    'dl-keep': () => { P.confirm = false; render(); },
    'dl-discard': () => { P.dl = null; P.confirm = false; $('banner').hidden = true; tabBadge(); render(); A.toast('Download discarded'); },
  });

  function selectVisible() {
    const vp = $('viewport'), a = V.toWorld(0, 64), b = V.toWorld(vp.clientWidth, vp.clientHeight - V.state.bottom);
    P.area = 'grid'; P.view = 'plan'; P.cells = new Set();
    for (let id = 0; id < G.COLS * G.ROWS; id++) {
      const c = G.cellCenter(id);
      if (c.x > Math.min(a.x, b.x) && c.x < Math.max(a.x, b.x) && c.y > Math.min(a.y, b.y) && c.y < Math.max(a.y, b.y)) P.cells.add(id);
    }
    render();
  }
  function fitSelection() {
    const ids = selection(); if (!ids.length) return;
    const cs = ids.map(G.cellCenter);
    V.fit(cs.map((c) => c.x), cs.map((c) => c.y), 30);
  }

  function init() {
    A.register('packs', {
      show: () => {
        if (V.state.tilt) V.set({ tilt: 0 });
        render(); M.route(P.area === 'corridor' && !P.dl ? A.route(P.routeId) : null); fitSelection();
      },
      hide: () => { M.cells(null); M.route(null); if (S.layer === '3d') V.set({ tilt: 52, rot: 0 }); },
      tap: (w, target) => {
        if (P.dl || P.view !== 'plan') return;
        const id = target && target.dataset.cell !== undefined ? +target.dataset.cell
          : Math.floor(w.y / G.CELL) * G.COLS + Math.floor(w.x / G.CELL);
        if (w.x < 0 || w.y < 0 || w.x >= BL.terrain.W || w.y >= BL.terrain.H) return;
        if (P.area === 'corridor') { P.cells = new Set(selection()); P.area = 'grid'; A.toast('Switched to map cells · edit freely'); M.route(null); }
        if (P.cells.has(id)) P.cells.delete(id); else P.cells.add(id);
        render();
      },
    });
    setInterval(tick, 120);
  }
  return { init, estimate, selectVisible, setRoute: (id) => { P.routeId = id; P.area = 'corridor'; P.view = 'plan'; }, state: P };
})();
