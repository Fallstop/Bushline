'use strict';
// Offline packs: simulated storage, progress ticker, coverage overlay and the storage screen.
(() => {
  const D = BL.data, M = BL.map, T = BL.terrain;
  const LNAME = { topo: 'Topo50', osm: 'Vector', imagery: 'Imagery', terrain: 'Terrain' };
  const FREE = 18.4e9;

  function areaKm2(p) {
    if (p.area === 'grid') return p.cells.length * 6.25;
    const w = p.width / 1000, h = D.hike(p.hikeId);
    const len = h.onSheet && p.a != null ? h.line[p.b].d - h.line[p.a].d : h.stats.dist;
    return (len / 1000) * 2 * w + Math.PI * w * w;
  }
  function price(p) {
    const area = areaKm2(p);
    p.parts = {};
    for (const [id, z] of Object.entries(p.layers)) p.parts[id] = D.estimate(area, id, z).bytes;
    p.bytes = Object.values(p.parts).reduce((a, b) => a + b, 0);
    p.km2 = area;
    return p;
  }
  const packs = [
    { id: 'p1', name: 'Tongariro Northern Circuit', area: 'corridor', hikeId: 'tnc', width: 1000, layers: { topo: 15, osm: 14, terrain: 12 }, status: 'ready', progress: 1, updated: '12 Oct' },
    { id: 'p2', name: 'Routeburn Track', area: 'corridor', hikeId: 'routeburn', width: 1000, layers: { topo: 15, osm: 14 }, status: 'paused', progress: 0.64, updated: '' },
    { id: 'p3', name: 'Whakapapa day walks', area: 'grid', cells: ['0,8', '1,8', '0,9', '1,9'], layers: { topo: 16, imagery: 16 }, status: 'update', progress: 1, updated: '3 Aug' },
  ].map(price);

  function statusFor(hikeId) {
    const p = packs.find((x) => x.hikeId === hikeId && x.area === 'corridor');
    if (!p) return null;
    const pct = Math.round(p.progress * 100), layers = Object.keys(p.layers).map((k) => LNAME[k]).join(', ');
    if (p.status === 'ready') return { tone: 'ok', short: 'Offline', label: 'Offline ready', detail: `${BL.fmtBytes(p.bytes)} · ${layers} · updated ${p.updated}` };
    if (p.status === 'downloading') return { tone: 'fix', short: `${pct}%`, label: `Downloading · ${pct}%`, detail: `${BL.fmtBytes(p.bytes * p.progress)} of ${BL.fmtBytes(p.bytes)}` };
    if (p.status === 'update') return { tone: 'warn', short: 'Update', label: 'Update available', detail: `${BL.fmtBytes(p.bytes)} · ${layers}` };
    return { tone: 'warn', short: `Paused ${pct}%`, label: `Paused at ${pct}%`, detail: `${BL.fmtBytes(p.bytes * p.progress)} of ${BL.fmtBytes(p.bytes)} · resumes where it stopped` };
  }

  // One ticker drives every active pack so progress continues across screens.
  let ticker = 0;
  function tick() {
    let active = false;
    for (const p of packs) {
      if (p.status !== 'downloading') continue;
      active = true;
      if (p.stalled) continue;
      // Compressed time: every pack takes 5–25 s; the speed shown matches that pace.
      const inc = BL.clamp((4.5e6 * 0.16) / p.bytes, 0.007, 0.03) * (0.8 + Math.random() * 0.4);
      p.speed = (p.bytes * inc) / 0.16;
      p.progress = Math.min(1, p.progress + inc);
      if (p.progress >= 1) {
        p.status = 'ready';
        p.updated = 'Today';
        if (!(BL.st.view === 'download' && BL.dl.packId === p.id)) BL.toast(`Saved offline · ${p.name}`);
        BL.announce(`${p.name} saved offline`);
        if (['offline', 'download'].includes(BL.st.view)) BL.refresh();
      }
    }
    paint();
    if (!active) { clearInterval(ticker); ticker = 0; }
  }
  const ensureTicker = () => { if (!ticker) ticker = setInterval(tick, 160); };
  function paint() {
    for (const p of packs) {
      BL.$$(`[data-prog="${p.id}"]`).forEach((el) => (el.style.width = (p.progress * 100).toFixed(1) + '%'));
      BL.$$(`[data-pcttxt="${p.id}"]`).forEach((el) => (el.textContent = Math.round(p.progress * 100) + '%'));
      BL.$$(`[data-progtxt="${p.id}"]`).forEach((el) => (el.textContent = progText(p)));
      BL.$$(`[data-layerprog="${p.id}"]`).forEach((el) => {
        const share = layerShare(p, el.dataset.layer);
        el.style.width = (share * 100).toFixed(1) + '%';
      });
    }
    drawCoverage();
    if (BL.st.view === 'download' && BL.dl) BL.dl.paintMap();
  }
  function layerShare(p, id) {
    // Layers download in order, so earlier layers fill first.
    let start = 0;
    for (const [k, b] of Object.entries(p.parts)) {
      if (k === id) return BL.clamp((p.progress * p.bytes - start) / b, 0, 1);
      start += b;
    }
    return 0;
  }
  function progText(p) {
    if (p.status === 'ready') return `${BL.fmtBytes(p.bytes)} · updated ${p.updated}`;
    if (p.stalled) return `Waiting for connection · ${Math.round(p.progress * 100)}%`;
    const left = (p.bytes * (1 - p.progress)) / (p.speed || 3e6);
    return p.status === 'downloading'
      ? `${BL.fmtBytes(p.bytes * p.progress)} of ${BL.fmtBytes(p.bytes)} · ${((p.speed || 3e6) / 1e6).toFixed(1)} MB/s · ${left > 60 ? Math.ceil(left / 60) + ' min' : Math.ceil(left) + ' s'} left`
      : `Paused at ${Math.round(p.progress * 100)}% · ${BL.fmtBytes(p.bytes * p.progress)} of ${BL.fmtBytes(p.bytes)}`;
  }

  function coverageSvg(p, cls) {
    if (p.area === 'grid') return p.cells.map((c) => { const [i, j] = c.split(','); return `<rect class="${cls}" x="${i * 50}" y="${j * 50}" width="50" height="50"/>`; }).join('');
    const h = D.hike(p.hikeId);
    if (!h.onSheet) return '';
    const seg = h.line.slice(p.a ?? 0, (p.b ?? h.line.length - 1) + 1);
    return `<path class="${cls} cov-line" d="${M.poly(seg.map((q) => [q.x, q.y]))}" stroke-width="${(p.width * 2) / T.MPU}"/>`;
  }
  function drawCoverage() {
    const g = BL.$('#m-cover');
    if (!g) return;
    const show = M.state.coverage || BL.st.view === 'offline';
    g.innerHTML = show ? packs.filter((p) => p.progress > 0).map((p) => coverageSvg(p, 'cov ' + (p.status === 'ready' ? 'cov-ok' : 'cov-part'))).join('') : '';
  }

  function thumb(p) {
    const h = p.hikeId && D.hike(p.hikeId);
    if (h && !h.onSheet) return `<span class="pk-thumb off"><i data-icon="peak"></i></span>`;
    return `<svg class="pk-thumb" viewBox="0 0 400 560" aria-hidden="true"><image href="${T.rasterFor('topo')}" width="400" height="560"/>${coverageSvg(p, 'th-cov')}</svg>`;
  }
  function packRow(p) {
    const st = p.status, onSheet = !p.hikeId || D.hike(p.hikeId).onSheet;
    const badge = { ready: ['ok', 'Ready'], paused: ['warn', 'Paused'], downloading: ['fix', 'Downloading'], update: ['warn', 'Update available'] }[st];
    const btns = [
      st === 'downloading' ? `<button class="btn btn-sm" data-act="packPause" data-id="${p.id}"><i data-icon="pause"></i>Pause</button>` : '',
      st === 'paused' ? `<button class="btn btn-sm btn-ink" data-act="packResume" data-id="${p.id}"><i data-icon="play"></i>Resume</button>` : '',
      st === 'update' ? `<button class="btn btn-sm btn-ink" data-act="packUpdate" data-id="${p.id}"><i data-icon="refresh"></i>Update</button>` : '',
      onSheet ? `<button class="btn btn-sm" data-act="packShow" data-id="${p.id}"><i data-icon="map"></i>Show</button>` : '',
      `<button class="btn btn-sm btn-quiet" data-act="packDelete" data-id="${p.id}" aria-label="Delete ${BL.esc(p.name)}"><i data-icon="trash"></i></button>`,
    ].join('');
    return `<li class="pack">${thumb(p)}<div class="pk-main">
      <div class="pk-top"><b>${BL.esc(p.name)}</b><span class="badge badge-${badge[0]}">${badge[1]}</span></div>
      <div class="pk-meta">${p.area === 'grid' ? `${p.cells.length} squares` : `${(p.width / 1000).toFixed(p.width % 1000 ? 2 : 0)} km corridor`} · ${Math.round(p.km2)} km² · ${Object.keys(p.layers).map((k) => LNAME[k]).join(', ')}</div>
      ${st !== 'ready' ? `<div class="bar"><span data-prog="${p.id}" style="width:${p.progress * 100}%"></span></div>` : ''}
      <div class="pk-meta strong" data-progtxt="${p.id}">${progText(p)}</div>
      <div class="pk-actions">${btns}</div></div></li>`;
  }
  function storageBar() {
    const used = { topo: 0, osm: 0, imagery: 0, terrain: 0 };
    for (const p of packs) for (const [k, b] of Object.entries(p.parts)) used[k] += b * p.progress;
    const total = Object.values(used).reduce((a, b) => a + b, 0) || 1;
    return `<div class="store">
      <div class="store-head"><span><b>${BL.fmtBytes(total)}</b> used by Bushline</span><span>${BL.fmtBytes(FREE - total)} free</span></div>
      <div class="store-bar" role="img" aria-label="Storage by layer">${Object.entries(used).map(([k, b]) => `<span class="sb-${k}" style="width:${(b / total) * 100}%"></span>`).join('')}</div>
      <ul class="legend">${Object.entries(used).map(([k, b]) => `<li><i class="sb-${k}"></i>${LNAME[k]} <b>${BL.fmtBytes(b)}</b></li>`).join('')}</ul></div>`;
  }

  BL.views.offline = {
    tab: 'offline', sheet: 'mid', label: 'Offline maps',
    enter() { M.showRoute(null); M.selectPoi(null); },
    body: () => `<div class="row"><h2 class="title title-xl">Offline maps</h2></div>
      ${storageBar()}
      <button class="btn btn-ink wide" data-act="newArea"><i data-icon="download"></i>New offline area</button>
      <h3 class="h3">On this device · ${packs.length}</h3>
      ${packs.length ? `<ul class="list packs">${packs.map(packRow).join('')}</ul>` : '<div class="empty"><p>No offline maps yet. Save an area before you lose signal.</p></div>'}
      <button class="toggle" data-act="wifiOnly" role="switch" aria-checked="${!!BL.st.wifiOnly}"><span><b>Download on Wi-Fi only</b><small>Mobile data is used when this is off</small></span><i class="sw"></i></button>
      <p class="note"><i data-icon="info"></i>Sizes use planning estimates per tile; transfers and storage here are simulated.</p>`,
    mount() { drawCoverage(); M.fitBox(40, 150, 360, 490, 20); },
    leave: () => setTimeout(drawCoverage, 0),
  };

  const byId = (id) => packs.find((p) => p.id === id);
  Object.assign(BL.act, {
    newArea: () => BL.go('download', { mode: 'corridor', hikeId: 'tac' }),
    downloadCorridor: (el) => BL.go('download', { mode: 'corridor', hikeId: el.dataset.id }),
    wifiOnly: (el) => { BL.st.wifiOnly = !BL.st.wifiOnly; el.setAttribute('aria-checked', String(BL.st.wifiOnly)); },
    packPause: (el) => { byId(el.dataset.id).status = 'paused'; BL.refresh(); BL.announce('Download paused'); },
    packResume: (el) => { const p = byId(el.dataset.id); p.status = 'downloading'; p.stalled = false; ensureTicker(); BL.refresh(); BL.announce('Download resumed'); },
    packUpdate: (el) => { const p = byId(el.dataset.id); p.status = 'downloading'; p.progress = 0.9; ensureTicker(); BL.refresh(); },
    packShow: (el) => {
      const p = byId(el.dataset.id);
      M.state.coverage = true;
      BL.go('explore');
      if (p.area === 'grid') {
        const xs = p.cells.map((c) => +c.split(',')[0] * 50), ys = p.cells.map((c) => +c.split(',')[1] * 50);
        M.fitBox(Math.min(...xs), Math.min(...ys), Math.max(...xs) + 50, Math.max(...ys) + 50);
      } else M.fitLine(D.hike(p.hikeId).line, p.a, p.b);
      drawCoverage();
    },
    packDelete: (el) => {
      const p = byId(el.dataset.id);
      BL.openModal(`<div class="modal-head"><h2 class="title">Delete offline map?</h2></div>
        <p class="lead"><b>${BL.esc(p.name)}</b> frees ${BL.fmtBytes(p.bytes * p.progress)}. You will need a connection to download it again.</p>
        <div class="actions"><button class="btn btn-danger" data-act="packDeleteYes" data-id="${p.id}"><i data-icon="trash"></i>Delete</button><button class="btn" data-act="closeModal">Keep</button></div>`);
    },
    packDeleteYes: (el) => {
      const k = packs.findIndex((p) => p.id === el.dataset.id), [p] = packs.splice(k, 1);
      BL.closeModal();
      BL.refresh();
      drawCoverage();
      BL.toast(`Deleted ${p.name}`, 'Undo', () => { packs.splice(k, 0, p); BL.refresh(); drawCoverage(); });
    },
    queueOffSheet: (el) => {
      const h = D.hike(el.dataset.id);
      packs.push(price({ id: 'p' + Date.now(), name: h.name, area: 'corridor', hikeId: h.id, width: 1000, layers: { topo: 15, osm: 14 }, status: 'downloading', progress: 0 }));
      ensureTicker();
      BL.refresh();
      BL.toast(`Downloading ${h.name}`, 'View', () => BL.go('offline'));
    },
  });

  BL.offline = { packs, price, statusFor, drawCoverage, ensureTicker, progText, layerShare, areaKm2, coverageSvg, LNAME, FREE };
})();
