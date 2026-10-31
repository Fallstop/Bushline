'use strict';
// Visual downloader: corridor along a track or 2.5 km grid squares, per-layer detail,
// live size estimates and a simulated, pausable transfer drawn onto the map.
(() => {
  const D = BL.data, M = BL.map, T = BL.terrain, O = () => BL.offline;
  const COLS = 8, ROWS = 12;
  const dl = (BL.dl = {
    mode: 'corridor', hikeId: 'tac', width: 1000, cells: new Set(), packId: null, fit: true,
    layers: { topo: { on: true, z: 15 }, osm: { on: true, z: 14 }, imagery: { on: false, z: 16 }, terrain: { on: true, z: 12 } },
  });
  const onSheet = () => D.HIKES.filter((h) => h.onSheet);
  const pack = () => O().packs.find((p) => p.id === dl.packId);

  function draft() {
    const layers = {};
    for (const [id, l] of Object.entries(dl.layers)) if (l.on) layers[id] = l.z;
    const h = D.hike(dl.hikeId);
    return O().price({
      name: dl.mode === 'grid' ? `Custom area · ${dl.cells.size} squares` : h.name,
      area: dl.mode, hikeId: dl.mode === 'corridor' ? dl.hikeId : null, width: dl.width, cells: [...dl.cells], layers,
    });
  }
  const empty = (p) => !Object.keys(p.layers).length || (p.area === 'grid' && !p.cells.length);

  function setupBody() {
    const p = draft(), widthKm = (dl.width / 1000).toFixed(dl.width % 1000 ? 2 : 1);
    const coverage = dl.mode === 'corridor'
      ? `<h3 class="h3">Track</h3><div class="chips" role="group" aria-label="Track">${onSheet().map((h) => `<button class="chip" data-act="dlHike" data-id="${h.id}" aria-pressed="${dl.hikeId === h.id}">${BL.esc(h.name)}</button>`).join('')}</div>
        <label class="range"><span class="range-top"><b>Corridor width</b><output id="dl-w">± ${widthKm} km</output></span>
        <input id="dl-width" type="range" min="250" max="3000" step="250" value="${dl.width}" aria-label="Corridor width either side of the track"></label>`
      : `<p class="lead" id="dl-cells"><b>${dl.cells.size} squares</b> · 2.5 km each · tap the map to add or remove</p>
        <div class="actions"><button class="btn btn-sm" data-act="dlVisible"><i data-icon="target"></i>Select visible</button><button class="btn btn-sm btn-quiet" data-act="dlClear">Clear</button></div>`;
    const rows = D.LAYERS.map((l) => {
      const st = dl.layers[l.id];
      return `<div class="lyr${st.on ? ' on' : ''}">
        <button class="lyr-tog" data-act="dlLayer" data-id="${l.id}" role="switch" aria-checked="${st.on}">
          <span class="lyr-sw" style="background-image:url(${T.rasterFor(l.id === 'terrain' ? 'relief' : l.id)})"></span>
          <span class="lyr-name"><b>${l.name}</b><small>${l.src}</small></span><span class="lyr-size" data-size="${l.id}">${st.on ? BL.fmtBytes(p.parts[l.id]) : 'Off'}</span><i class="sw"></i></button>
        ${st.on ? `<div class="seg seg-sm" role="group" aria-label="${l.name} detail">${l.details.map((d) => `<button data-act="dlDetail" data-id="${l.id}" data-z="${d.z}" aria-pressed="${st.z === d.z}">${d.label}<small>${d.note}</small></button>`).join('')}</div>` : ''}
      </div>`;
    }).join('');
    return `<div class="seg" role="group" aria-label="Coverage type">
        <button data-act="dlMode" data-m="corridor" aria-pressed="${dl.mode === 'corridor'}"><i data-icon="route"></i>Along a track</button>
        <button data-act="dlMode" data-m="grid" aria-pressed="${dl.mode === 'grid'}"><i data-icon="map"></i>Grid squares</button></div>
      ${coverage}
      <h3 class="h3">Layers &amp; detail</h3>${rows}
      <div class="dl-foot">
        <div class="dl-foot-txt"><b class="dl-total" id="dl-total">${BL.fmtBytes(p.bytes)}</b><span class="dl-sum" id="dl-sum">${summary(p)}</span></div>
        <button class="btn btn-ink" id="dl-go" data-act="dlStart" ${empty(p) ? 'disabled' : ''}><i data-icon="download"></i>Download</button>
      </div>`;
  }
  const summary = (p) => empty(p)
    ? (p.area === 'grid' && !p.cells.length ? 'Tap squares on the map' : 'Turn on at least one layer')
    : `${Math.round(p.km2)} km² · ${Object.keys(p.layers).length} ${Object.keys(p.layers).length === 1 ? 'layer' : 'layers'} · ${BL.fmtBytes(O().FREE - p.bytes)} free after`;

  function runBody() {
    const p = pack();
    if (p.status === 'ready') {
      return `<div class="done"><span class="done-ic"><i data-icon="check"></i></span><h2 class="title">Saved offline</h2>
        <p class="lead">${BL.esc(p.name)} · ${BL.fmtBytes(p.bytes)}. It stays on this device until you delete it.</p>
        <div class="actions"><button class="btn btn-ink" data-act="packShow" data-id="${p.id}"><i data-icon="map"></i>Show on map</button><button class="btn" data-act="tab" data-tab="offline">Offline maps</button></div></div>`;
    }
    const paused = p.status === 'paused';
    return `<div class="eyebrow">${paused ? 'Paused' : p.stalled ? 'Connection dropped' : 'Downloading'} · simulated</div>
      <div class="row"><h2 class="title">${BL.esc(p.name)}</h2><span class="dl-pct" data-pcttxt="${p.id}">${Math.round(p.progress * 100)}%</span></div>
      <div class="bar bar-lg${paused ? ' paused' : ''}"><span data-prog="${p.id}" style="width:${p.progress * 100}%"></span></div>
      <p class="pk-meta strong" data-progtxt="${p.id}">${O().progText(p)}</p>
      <ul class="lyr-prog">${Object.keys(p.parts).map((k) => `<li><span>${O().LNAME[k]}</span><div class="bar thin"><span data-layerprog="${p.id}" data-layer="${k}" style="width:${O().layerShare(p, k) * 100}%"></span></div><small>${BL.fmtBytes(p.parts[k])}</small></li>`).join('')}</ul>
      <div class="actions">${paused
        ? `<button class="btn btn-ink" data-act="packResume" data-id="${p.id}"><i data-icon="play"></i>Resume</button>`
        : `<button class="btn btn-ink" data-act="packPause" data-id="${p.id}"><i data-icon="pause"></i>Pause</button>`}
        <button class="btn" data-act="dlDrop" ${paused || p.stalled ? 'disabled' : ''}><i data-icon="wifi"></i>Drop connection</button>
        <button class="btn btn-quiet" data-act="dlCancel">Cancel</button></div>
      <p class="note"><i data-icon="info"></i>Finished tiles are kept, so a paused or interrupted download continues from where it stopped.</p>`;
  }

  function paintMap() {
    const g = BL.$('#m-dl');
    if (!g) return;
    if (BL.st.view !== 'download') return void (g.innerHTML = '');
    const p = dl.packId ? pack() : null, prog = p ? p.progress : 0;
    if (dl.mode === 'grid') {
      let lines = '';
      for (let i = 0; i <= COLS; i++) lines += `M${i * 50} 0V${T.H}`;
      for (let j = 0; j <= ROWS; j++) lines += `M0 ${Math.min(j * 50, T.H)}H${T.W}`;
      const cells = [...dl.cells].sort((a, b) => a.split(',')[1] - b.split(',')[1] || a.split(',')[0] - b.split(',')[0]);
      const done = Math.floor(prog * cells.length);
      g.innerHTML = `<path class="dl-lines" d="${lines}"/>` + cells.map((c, k) => {
        const [i, j] = c.split(',').map(Number), cls = !p ? 'c-sel' : k < done || prog >= 1 ? 'c-done' : k === done ? 'c-active' : 'c-sel';
        return `<rect class="dl-cell ${cls}" x="${i * 50}" y="${j * 50}" width="50" height="${Math.min(50, T.H - j * 50)}"/>`;
      }).join('');
      return;
    }
    const h = D.hike(dl.hikeId), d = M.poly(h.line.map((q) => [q.x, q.y])), w = (dl.width * 2) / T.MPU, e = 3 / M.view.s;
    g.innerHTML = `<mask id="cor-m" maskUnits="userSpaceOnUse" x="-80" y="-80" width="560" height="720">
        <path d="${d}" class="cor-mask" stroke="#fff" stroke-width="${w + e}"/><path d="${d}" class="cor-mask" stroke="#000" stroke-width="${w}"/></mask>
      <path class="cor" d="${d}" stroke-width="${w}"/>
      ${p ? `<path class="cor cor-done" d="${d}" stroke-width="${w}" pathLength="1" stroke-dasharray="${prog.toFixed(3)} 2"/>` : ''}
      <rect class="cor-edge" mask="url(#cor-m)" x="-80" y="-80" width="560" height="720"/>`;
  }
  function updateNumbers() {
    const p = draft();
    for (const id of Object.keys(dl.layers)) {
      const el = BL.$(`[data-size="${id}"]`);
      if (el) el.textContent = dl.layers[id].on ? BL.fmtBytes(p.parts[id]) : 'Off';
    }
    BL.$('#dl-sum').textContent = summary(p);
    BL.$('#dl-total').textContent = BL.fmtBytes(p.bytes);
    BL.$('#dl-go').disabled = empty(p);
    const cells = BL.$('#dl-cells');
    if (cells) cells.firstChild.textContent = `${dl.cells.size} squares`;
    paintMap();
  }

  BL.views.download = {
    tab: 'offline', nav: false, sheet: 'mid', label: 'New offline area',
    enter(params) {
      if (params.mode) dl.mode = params.mode;
      if (params.hikeId && D.hike(params.hikeId).onSheet) dl.hikeId = params.hikeId;
      dl.packId = null;
      dl.fit = true;
      if (M.state.is3d) { M.set3D(false); BL.$('#mapwrap').classList.remove('sky'); }
      M.showRoute(null);
    },
    top: () => `<button class="iconbtn flat" data-act="dlBack" aria-label="Back to offline maps"><i data-icon="back"></i></button>
      <div class="top-title"><span class="eyebrow">New offline area</span><b>${dl.packId ? (pack()?.status === 'ready' ? 'Saved to this device' : 'Saving to this device') : dl.mode === 'grid' ? 'Tap squares on the map' : 'Corridor along a track'}</b></div>`,
    body: () => (dl.packId ? runBody() : setupBody()),
    mount() {
      const r = BL.$('#dl-width');
      if (r) r.oninput = () => {
        dl.width = +r.value;
        BL.$('#dl-w').textContent = `± ${(dl.width / 1000).toFixed(dl.width % 1000 ? 2 : 1)} km`;
        updateNumbers();
      };
      paintMap();
      if (dl.fit) {
        dl.fit = false;
        if (dl.mode === 'grid') M.fitBox(0, 0, T.W, T.H, 22);
        else M.fitLine(D.hike(dl.hikeId).line, undefined, undefined, 30);
      }
    },
    leave: () => setTimeout(paintMap, 0),
    tap(x, y) {
      if (dl.packId) return;
      if (dl.mode === 'grid') {
        const key = `${Math.floor(x / 50)},${Math.floor(y / 50)}`;
        if (x < 0 || y < 0 || x > T.W || y > T.H) return;
        dl.cells.has(key) ? dl.cells.delete(key) : dl.cells.add(key);
        return updateNumbers();
      }
      const hit = onSheet().find((h) => h.line.some((p) => Math.hypot(p.x - x, p.y - y) < 14 / M.view.s));
      if (hit) BL.act.dlHike({ dataset: { id: hit.id } });
    },
  };

  Object.assign(BL.act, {
    dlBack: () => BL.go('offline'),
    dlMode: (el) => { dl.mode = el.dataset.m; dl.fit = true; BL.render(); },
    dlHike: (el) => { dl.hikeId = el.dataset.id; dl.fit = true; BL.refresh(); },
    dlLayer: (el) => { const l = dl.layers[el.dataset.id]; l.on = !l.on; BL.refresh(); },
    dlDetail: (el) => { dl.layers[el.dataset.id].z = +el.dataset.z; BL.refresh(); },
    dlClear: () => { dl.cells.clear(); updateNumbers(); },
    dlVisible: () => {
      const [x0, y0, x1, y1] = M.visibleBox();
      for (let i = 0; i < COLS; i++) for (let j = 0; j < ROWS; j++) {
        if ((i + 1) * 50 > x0 && i * 50 < x1 && (j + 1) * 50 > y0 && j * 50 < y1 && j * 50 < T.H) dl.cells.add(`${i},${j}`);
      }
      updateNumbers();
    },
    dlStart: () => {
      const p = draft();
      if (empty(p)) return;
      p.id = 'p' + Date.now();
      p.status = 'downloading';
      p.progress = 0;
      if (BL.st.wifiOnly) BL.toast('Wi-Fi only is on · simulated Wi-Fi connected');
      O().packs.unshift(p);
      dl.packId = p.id;
      O().ensureTicker();
      BL.render();
    },
    dlDrop: () => {
      const p = pack();
      p.stalled = true;
      BL.refresh();
      BL.announce('Connection dropped. The download will continue when it returns.');
      setTimeout(() => { p.stalled = false; if (BL.st.view === 'download') BL.refresh(); BL.announce('Connection back. Download continuing.'); }, 2600);
    },
    dlCancel: () => {
      const k = O().packs.findIndex((p) => p.id === dl.packId);
      if (k >= 0) O().packs.splice(k, 1);
      dl.packId = null;
      BL.render();
      BL.toast('Download cancelled · partial files removed');
    },
  });
  BL.dl.paintMap = paintMap;
})();
