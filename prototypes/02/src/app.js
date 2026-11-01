// App shell: state, action dispatch, tabs, sheet, heading tape, layers and toasts.
window.BL = window.BL || {};
BL.app = (() => {
  const G = BL.geo, V = BL.view, M = BL.map, D = BL.data;
  const $ = (id) => document.getElementById(id);
  const S = (BL.state = {
    tab: 'map', sheet: 'peek', mode: 'explore', layer: 'topo', northUp: true, heading: 42, bug: null,
    overlays: { contours: true, labels: true, grid: false, coverage: true },
    routes: D.HIKES.map((h) => G.build(h.id, h.name, h.pts, { kind: h.kind, short: h.short, blurb: h.blurb, sectionIds: h.section })),
    me: { x: 362, y: 700, acc: 4 },
  });
  const actions = {}, handlers = {}, panels = {};
  let toastTimer = 0, app;

  const emit = (ev, data) => (handlers[ev] || []).forEach((fn) => fn(data));
  const on = (ev, fn) => (handlers[ev] = handlers[ev] || []).push(fn);
  const route = (id) => S.routes.find((r) => r.id === id);

  function toast(msg, undo) {
    const t = $('toast');
    t.innerHTML = `<span>${msg}</span>${undo ? '<button data-act="toast-undo">Undo</button>' : ''}`;
    actions['toast-undo'] = () => { undo(); t.classList.remove('show'); };
    t.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => t.classList.remove('show'), undo ? 6000 : 3200);
  }

  function setSheet(state) {
    S.sheet = state; app.dataset.sheet = state;
    const label = { peek: 'Show details', half: 'Expand panel fully', full: 'Collapse panel' }[state];
    $('edge').setAttribute('aria-label', label);
    $('edge').setAttribute('aria-expanded', String(state !== 'peek'));
    requestAnimationFrame(syncInsets);
    setTimeout(syncInsets, 320);
  }
  function syncInsets() {
    const h = $('plate').offsetHeight;
    app.style.setProperty('--plate-h', `${h}px`);
    app.style.setProperty('--app-h', `${app.clientHeight}px`);
    V.setInsets(64, h);
  }

  function setTab(tab, sheet) {
    if (S.mode === 'plot') BL.explore.endPlot(false);
    const prev = S.tab;
    S.tab = tab; app.dataset.tab = tab;
    document.querySelectorAll('.tabs [role=tab]').forEach((b) => b.setAttribute('aria-selected', String(b.dataset.tab === tab)));
    ['map', 'packs', 'routes', 'sky'].forEach((t) => { $(`panel-${t}`).hidden = t !== tab; });
    if (prev !== tab && panels[prev] && panels[prev].hide) panels[prev].hide();
    setSheet(sheet || { map: 'peek', packs: 'peek', routes: 'half', sky: 'full' }[tab]);
    if (panels[tab]) panels[tab].show();
    $('sheet').scrollTop = 0;
  }

  // Heading tape: ticks every 5°, labels every 30°, tiled so it wraps seamlessly.
  const PPD = 3.2;
  function buildTape() {
    let html = '';
    for (let d = -360; d <= 720; d += 5) {
      const n = ((d % 360) + 360) % 360, x = (d + 360) * PPD;
      const lbl = { 0: 'N', 90: 'E', 180: 'S', 270: 'W' }[n] ?? (n % 30 === 0 ? String(n) : '');
      html += `<i class="${n % 15 === 0 ? 'mj' : ''}" style="left:${x}px"></i>`;
      if (lbl) html += `<b class="${lbl.length === 1 ? 'card' : ''}" style="left:${x}px">${lbl}</b>`;
    }
    $('tapeStrip').innerHTML = html + '<em class="bug" id="tapeBug" hidden></em>';
  }
  function setHeading(deg) {
    S.heading = (deg + 360) % 360;
    const w = $('tape').clientWidth;
    $('tapeStrip').style.transform = `translateX(${(w / 2 - (S.heading + 360) * PPD).toFixed(1)}px)`;
    $('tapeDeg').textContent = G.fmt.deg(S.heading);
    $('tapeCard').textContent = G.cardinal(S.heading);
    $('tape').setAttribute('aria-label', `Heading ${Math.round(S.heading)} degrees ${G.cardinal(S.heading)}`);
    const bug = $('tapeBug');
    if (S.bug === null) bug.hidden = true;
    else {
      bug.hidden = false;
      let b = S.bug;
      if (b - S.heading > 180) b -= 360; else if (S.heading - b > 180) b += 360;
      bug.style.left = `${(b + 360) * PPD}px`;
    }
    $('orientIc').style.transform = `rotate(${-V.state.rot}deg)`;
    if (!S.northUp && !V.state.tilt) { V.state.rot = S.heading; V.apply(); }
    emit('heading', S.heading);
  }

  function renderLayers() {
    const pop = $('layersPop');
    const bases = [['topo', 'Topo50 style', 'Concept styling, not LINZ data'], ['osm', 'OSM vector', 'Clean tracks & labels'],
      ['img', 'Imagery', 'Illustrative colour, not aerial photos'], ['3d', '3D relief', 'Tilted relief preview']];
    const ov = [['contours', 'Contours', '20 m interval'], ['labels', 'Huts & labels', 'DOC-style symbols'],
      ['grid', 'NZTM grid', '1 km squares'], ['coverage', 'Offline coverage', 'Simulated packs']];
    pop.innerHTML = `<div class="pop-head"><h2>Map layers</h2>
      <button class="icon-btn" data-act="layers" aria-label="Close layers"><svg class="ic"><use href="#i-close"/></svg></button></div>
      <div class="base-grid">${bases.map(([id, n, d]) => `<button class="base${S.layer === id ? ' on' : ''}" data-act="base" data-id="${id}" aria-pressed="${S.layer === id}">
        <img src="${M.thumb(id)}" alt="" class="${id === '3d' ? 'tilt' : ''}"><b>${n}</b><small>${d}</small></button>`).join('')}</div>
      <div class="ov-list">${ov.map(([id, n, d]) => `<button class="toggle-row" data-act="overlay" data-id="${id}" aria-pressed="${S.overlays[id]}">
        <span><b>${n}</b><small>${d}</small></span><i class="switch"></i></button>`).join('')}</div>`;
  }
  function applyOverlays() {
    for (const k in S.overlays) app.classList.toggle(`no-${k}`, !S.overlays[k]);
  }

  Object.assign(actions, {
    tab: (el) => setTab(el.dataset.tab),
    sheet: () => setSheet({ peek: 'half', half: 'full', full: 'peek' }[S.sheet]),
    'go-sky': () => { if (S.mode !== 'follow') setTab('sky'); else toast('Sky view opens after you end following'); },
    'zoom-in': () => V.zoomBy(1.5),
    'zoom-out': () => V.zoomBy(1 / 1.5),
    orient: (el) => {
      S.northUp = !S.northUp;
      el.setAttribute('aria-pressed', String(!S.northUp));
      el.setAttribute('aria-label', S.northUp ? 'North up. Switch to heading up.' : 'Heading up. Switch to north up.');
      V.set({ rot: S.northUp ? 0 : S.heading, tilt: 0 });
      if (S.layer === '3d') actions.base({ dataset: { id: 'topo' } });
      toast(S.northUp ? 'North up' : 'Heading up · map turns with you');
      if (S.mode === 'follow') BL.follow.refresh();
    },
    locate: () => { const p = S.mode === 'follow' ? BL.follow.position() : S.me; V.set({ cx: p.x, cy: p.y, s: Math.max(V.state.s, 1.3) }); },
    layers: () => {
      const pop = $('layersPop'), open = pop.hidden;
      if (open) renderLayers();
      pop.hidden = !open;
      $('layersBtn').setAttribute('aria-expanded', String(open));
    },
    base: (el) => {
      const id = el.dataset.id;
      S.layer = id; M.setLayer(id);
      const tilt = id === '3d' && S.mode !== 'plot' && S.tab !== 'packs';
      V.set({ tilt: tilt ? 52 : 0, rot: tilt ? 0 : V.state.rot });
      if (id === '3d' && !tilt) toast('3D pauses while selecting on the map');
      if (!$('layersPop').hidden) renderLayers();
      syncInsets();
    },
    overlay: (el) => { const k = el.dataset.id; S.overlays[k] = !S.overlays[k]; applyOverlays(); renderLayers(); },
  });

  function start() {
    app = $('app');
    M.build(); V.init(); V.ruler($('ruler'));
    buildTape();
    app.addEventListener('click', (e) => {
      const el = e.target.closest('[data-act]');
      if (!el || el.disabled) return;
      const fn = actions[el.dataset.act];
      if (fn) fn(el, e); else console.warn('No action for', el.dataset.act);
    });
    app.addEventListener('keydown', (e) => { if (e.key === 'Escape' && !$('layersPop').hidden) actions.layers(); });
    V.onTap((w, target) => { if (panels[S.tab] && panels[S.tab].tap && S.mode !== 'follow') panels[S.tab].tap(w, target); });
    const ro = new ResizeObserver(syncInsets);
    ro.observe($('plate')); ro.observe(app);
    applyOverlays();
    ['explore', 'packs', 'storage', 'routes', 'follow', 'sky'].forEach((m) => BL[m] && BL[m].init && BL[m].init());
    setTab('map');
    syncInsets();
    const t0 = performance.now();
    setInterval(() => {
      const t = performance.now() - t0;
      if (S.mode !== 'follow') setHeading(42 + Math.sin(t / 5200) * 9 + Math.sin(t / 1700) * 2);
    }, 120);
  }

  return {
    start, emit, on, toast, setTab, setSheet, setHeading, syncInsets, route, actions, panels,
    setBug: (b) => { S.bug = b; },
    register: (name, obj) => { panels[name] = obj; },
    mode: (m) => { S.mode = m; app.dataset.mode = m; syncInsets(); },
  };
})();
