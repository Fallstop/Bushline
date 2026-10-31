'use strict';
// Map home, hike search/list, hike detail and the layers dialog.
(() => {
  const D = BL.data, M = BL.map, st = () => BL.st;
  const KIND = { great: 'Great Walk', day: 'Day hike', mine: 'My route' };
  const statLine = (s) => `${BL.fmtKm(s.dist)} · ▲ ${BL.fmtInt(s.up)} m`;
  const offline = (id) => (BL.offline ? BL.offline.statusFor(id) : null);
  const FACILITIES = [['bed', 'Bunks with mattresses'], ['water', 'Water supply · treat first'], ['toilet', 'Toilets'], ['fire', 'Gas cooking in season']];

  function sections(h) {
    const out = [];
    for (let k = 0; k < h.stopIdx.length - 1; k++) {
      const a = h.stopIdx[k], b = h.stopIdx[k + 1];
      if (b > a) out.push({ k, a, b, from: h.stopLabels[k], to: h.stopLabels[k + 1], s: D.stats(h.line, a, b) });
    }
    return out;
  }
  BL.sections = sections;
  const showHike = (h, opts) => M.showRoute(h && h.onSheet ? h.line : null, opts);
  const selHike = () => {
    const s = st().sel;
    if (s.type === 'hike') return D.hike(s.id);
    if (s.type === 'poi') return D.HIKES.find((h) => h.onSheet && h.stops.includes(s.id));
    return null;
  };

  BL.views.explore = {
    tab: 'explore', sheet: () => (st().sel.type === 'poi' ? 'mid' : 'peek'), label: 'Map details',
    enter() {
      showHike(selHike());
      M.selectPoi(st().sel.type === 'poi' ? st().sel.id : null);
    },
    body() {
      const s = st().sel;
      if (s.type === 'poi') {
        const p = D.POIS[s.id], h = selHike();
        const facts = p.type === 'hut'
          ? `<p class="lead"><b>${p.bunks} bunks</b> · bookings needed in Great Walk season</p><ul class="facts">${FACILITIES.map(([i, t]) => `<li><i data-icon="${i}"></i>${t}</li>`).join('')}</ul>`
          : `<p class="lead">${p.type === 'heritage' ? 'Heritage building · day visits only' : 'Trailhead · parking and track information'}</p>`;
        return `<div class="eyebrow">${p.type === 'hut' ? 'Hut' : p.type === 'heritage' ? 'Heritage site' : 'Trailhead'} · ${BL.fmtInt(p.e)} m</div>
          <div class="row"><h2 class="title">${p.name}</h2><button class="iconbtn flat" data-act="clearSel" aria-label="Close ${p.name}"><i data-icon="close"></i></button></div>
          ${facts}
          <div class="actions">${h ? `<button class="btn btn-ink" data-act="openHike" data-id="${h.id}"><i data-icon="route"></i>${h.name}</button>` : ''}
          <button class="btn" data-act="plotFrom" data-x="${p.x}" data-y="${p.y}"><i data-icon="plot"></i>Plot from here</button></div>`;
      }
      if (s.type === 'pin') {
        const T = BL.terrain, e = Math.round(T.E0 + s.x * T.MPU), n = Math.round(T.N0 - s.y * T.MPU);
        return `<div class="eyebrow">Dropped pin · NZTM2000</div>
          <div class="row"><h2 class="title mono">E ${BL.fmtInt(e)} · N ${BL.fmtInt(n)}</h2><button class="iconbtn flat" data-act="clearSel" aria-label="Remove pin"><i data-icon="close"></i></button></div>
          <p class="lead"><b>${BL.fmtInt(T.at(s.x, s.y))} m</b> elevation from the sample terrain model</p>
          <div class="actions"><button class="btn btn-ink" data-act="plotFrom" data-x="${s.x}" data-y="${s.y}"><i data-icon="plot"></i>Plot from here</button>
          <button class="btn" data-act="clearSel">Remove pin</button></div>`;
      }
      const h = selHike();
      return `<div class="eyebrow">${KIND[h.kind]} · ${h.region}</div>
        <h2 class="title">${h.name}</h2>
        <div class="row"><p class="meta">${statLine(h.stats)} · ${h.days}</p><button class="btn btn-sm" data-act="openHike" data-id="${h.id}">Details<i data-icon="chev"></i></button></div>
        <div class="pf-host" id="pf-explore"></div>`;
    },
    mount() {
      const host = BL.$('#pf-explore'), h = selHike();
      if (!host || !h) return;
      BL.profile(host, h.line, { height: 112, stops: h.stopIdx, stopLabels: h.stopLabels, label: `${h.name} elevation profile`,
        onScrub: (k) => M.setMark('scrub', h.line[k]) });
    },
    leave: () => M.setMark('scrub', null),
    tap(x, y, poi, fromOther) {
      if (poi) st().sel = { type: 'poi', id: poi };
      else {
        const px = 14 / M.view.s;
        const hit = D.HIKES.find((h) => h.onSheet && h.line.some((p) => Math.hypot(p.x - x, p.y - y) < px));
        st().sel = hit ? { type: 'hike', id: hit.id } : { type: 'pin', x, y };
      }
      M.setMark('pin', st().sel.type === 'pin' ? { x, y } : null, 'pin');
      if (fromOther || st().view !== 'explore') return BL.go('explore');
      this.enter();
      BL.render();
    },
  };

  function hikeRow(h) {
    const o = offline(h.id);
    const pts = h.line.filter((_, k) => k % Math.ceil(h.line.length / 60) === 0);
    const lo = Math.min(...pts.map((p) => p.e)), hi = Math.max(...pts.map((p) => p.e)) + 1;
    const spark = pts.map((p, k) => `${((k / (pts.length - 1)) * 76).toFixed(1)},${(30 - ((p.e - lo) / (hi - lo)) * 26).toFixed(1)}`).join(' ');
    return `<li><button class="hike" data-act="openHike" data-id="${h.id}">
      <span class="hike-main"><span class="hike-kind">${KIND[h.kind]} · ${h.days}</span><span class="hike-name">${h.name}</span>
      <span class="hike-meta">${h.region}</span><span class="hike-meta strong">${statLine(h.stats)}</span></span>
      <span class="hike-side"><svg class="spark" viewBox="0 0 76 32" width="76" height="32" aria-hidden="true"><polyline points="0,32 ${spark} 76,32"/></svg>
      ${o ? `<span class="badge badge-${o.tone}">${o.short}</span>` : h.onSheet ? '<span class="badge">On sample map</span>' : ''}</span></button></li>`;
  }
  BL.views.hikes = {
    tab: 'hikes', sheet: 'tall', label: 'Hikes',
    enter: () => { showHike(null); M.selectPoi(null); },
    top: () => `<label class="search"><i data-icon="search"></i><input id="q" type="search" placeholder="Search huts, tracks" aria-label="Search hikes and huts" value="${BL.esc(st().params.q || '')}"></label>
      <button class="fixchip" data-act="tab" data-tab="gnss" aria-label="Simulated GNSS fix, open satellites"><span class="dotfix"></span><span class="fixv">±${Math.round(BL.sim.acc)} m</span></button>`,
    body() {
      const f = st().params.filter || 'all', q = (st().params.q || '').toLowerCase().trim();
      const chips = [['all', 'All'], ['great', 'Great Walks'], ['day', 'Day hikes'], ['mine', 'My routes']]
        .map(([k, t]) => `<button class="chip" data-act="filterHikes" data-f="${k}" aria-pressed="${f === k}">${t}</button>`).join('');
      const list = D.HIKES.filter((h) => (f === 'all' || h.kind === f) && (!q || (h.name + h.region).toLowerCase().includes(q)));
      const huts = q ? Object.entries(D.POIS).filter(([, p]) => p.name.toLowerCase().includes(q)) : [];
      const empty = f === 'mine' && !list.length
        ? `<div class="empty"><p>Plot a route on the map and it will be saved here.</p><button class="btn btn-ink" data-act="startPlot"><i data-icon="plot"></i>Plot a route</button></div>`
        : !list.length && !huts.length ? `<div class="empty"><p>Nothing matches “${BL.esc(q)}”. Try a hut or track name.</p><button class="btn" data-act="clearSearch">Clear search</button></div>` : '';
      return `<div class="chips" role="group" aria-label="Filter hikes">${chips}</div>
        ${huts.length ? `<h3 class="h3">Huts &amp; places</h3><ul class="list">${huts.map(([id, p]) => `<li><button class="hike" data-act="openPoi" data-id="${id}"><span class="hike-main"><span class="hike-name">${p.name}</span><span class="hike-meta">${BL.fmtInt(p.e)} m · Tongariro sample map</span></span><i data-icon="chev"></i></button></li>`).join('')}</ul>` : ''}
        ${list.length ? `<h3 class="h3">${list.length} ${list.length === 1 ? 'hike' : 'hikes'}</h3><ul class="list">${list.map(hikeRow).join('')}</ul>` : ''}${empty}`;
    },
    mount() {
      const q = BL.$('#q');
      q.oninput = () => {
        st().params.q = q.value;
        BL.refresh();
      };
      if (st().params.focus) {
        q.focus();
        st().params.focus = false;
      }
    },
  };

  BL.views.hike = {
    tab: 'hikes', sheet: 'tall', label: 'Hike details',
    body() {
      const h = D.hike(st().params.id), s = h.stats, sec = st().params.sec, o = offline(h.id);
      const secs = sections(h);
      const offRow = o
        ? `<div class="offrow tone-${o.tone}"><i data-icon="${o.tone === 'ok' ? 'check' : 'download'}"></i><span><b>${o.label}</b><br>${o.detail}</span><button class="btn btn-sm" data-act="tab" data-tab="offline">Manage</button></div>`
        : h.onSheet
          ? `<div class="offrow"><i data-icon="download"></i><span><b>Not saved for offline</b><br>Save a corridor along the track</span><button class="btn btn-sm btn-ink" data-act="downloadCorridor" data-id="${h.id}">Download</button></div>`
          : `<div class="offrow"><i data-icon="download"></i><span><b>Not saved for offline</b><br>Outside the sample map in this concept</span><button class="btn btn-sm btn-ink" data-act="queueOffSheet" data-id="${h.id}">Add to queue</button></div>`;
      return `<button class="back" data-act="tab" data-tab="hikes"><i data-icon="back"></i>Hikes</button>
        <div class="eyebrow">${KIND[h.kind]} · ${h.region}</div>
        <h2 class="title title-xl">${h.name}</h2>
        ${h.blurb ? `<p class="lead">${h.blurb}</p>` : ''}
        <dl class="stats">
          <div><dt>Distance</dt><dd>${(s.dist / 1000).toFixed(1)}<small> km</small></dd></div>
          <div><dt>Ascent</dt><dd>${BL.fmtInt(s.up)}<small> m</small></dd></div>
          <div><dt>High point</dt><dd>${BL.fmtInt(s.hi)}<small> m</small></dd></div>
          <div><dt>Walking</dt><dd>${Math.round(s.mins / 60)}<small> h</small></dd></div>
        </dl>
        <div class="pf-host" id="pf-hike"></div>
        ${h.onSheet ? '' : '<p class="note"><i data-icon="info"></i>Profile is simulated; this track is not on the sample map.</p>'}
        ${offRow}
        <h3 class="h3">${secs.length > 1 ? 'Sections' : 'Route'}</h3>
        <ul class="secs">${secs.map((x) => `<li class="sec${sec === x.k ? ' on' : ''}">
          <button class="sec-main" data-act="previewSection" data-k="${x.k}" aria-pressed="${sec === x.k}">
            ${secs.length > 1 ? `<span class="sec-day">${h.kind === 'great' ? 'Day ' + (x.k + 1) : 'Leg ' + (x.k + 1)}</span>` : ''}
            <span class="sec-name">${x.from} → ${x.to}</span>
            <span class="sec-meta">${BL.fmtKm(x.s.dist)} · ▲ ${BL.fmtInt(x.s.up)} ▼ ${BL.fmtInt(x.s.down)} m · ≈ ${BL.fmtDur(x.s.mins)}</span></button>
          ${h.onSheet ? `<button class="btn btn-route" data-act="follow" data-id="${h.id}" data-a="${x.a}" data-b="${x.b}" aria-label="Follow ${x.from} to ${x.to}"><i data-icon="nav"></i>Follow</button>` : ''}
        </li>`).join('')}</ul>
        ${h.kind === 'mine' ? `<button class="btn btn-quiet wide" data-act="deleteRoute" data-id="${h.id}"><i data-icon="trash"></i>Delete route</button>` : ''}`;
    },
    mount() {
      const h = D.hike(st().params.id), sec = st().params.sec, x = sec != null ? sections(h)[sec] : null;
      BL.profile(BL.$('#pf-hike'), h.line, { height: 140, stops: h.stopIdx, stopLabels: h.stopLabels, label: `${h.name} elevation profile`,
        section: !!x, a: x?.a, b: x?.b, onScrub: (k) => h.onSheet && M.setMark('scrub', h.line[k]) });
      showHike(h, x ? { section: true, a: x.a, b: x.b } : {});
      if (h.onSheet) M.fitLine(h.line, x?.a, x?.b, 28);
    },
    leave: () => M.setMark('scrub', null),
  };

  function layersDialog() {
    const s = M.state, base = [['topo', 'Topo50 style', 'Contours, huts, tracks'], ['osm', 'Outdoor vector', 'Clean, sharp at any zoom'], ['imagery', 'Aerial imagery', 'Ground cover and scree']];
    const tog = (key, label, sub) => `<button class="toggle" data-act="overlay" data-key="${key}" role="switch" aria-checked="${!!s[key]}"><span><b>${label}</b><small>${sub}</small></span><i class="sw"></i></button>`;
    return `<div class="modal-head"><h2 class="title">Map layers</h2><button class="iconbtn flat" data-act="closeModal" aria-label="Close layers"><i data-icon="close"></i></button></div>
      <div class="bases" role="radiogroup" aria-label="Base map">${base.map(([id, t, sub]) => `<button class="base" role="radio" data-act="setBase" data-layer="${id}" aria-checked="${s.layer === id}">
        <span class="thumb" style="background-image:url(${BL.terrain.rasterFor(id)})"></span><b>${t}</b><small>${sub}</small></button>`).join('')}</div>
      ${tog('is3d', '3D terrain', 'Tilt the sheet to read relief')}
      ${tog('contours', 'Contours', '50 m interval, 250 m index')}
      ${tog('pois', 'Huts &amp; trailheads', 'Tap a symbol for details')}
      ${tog('grid', 'NZTM 1 km grid', 'Matches the collar labels')}
      ${tog('coverage', 'Offline coverage', 'Areas saved on this device')}
      <p class="note"><i data-icon="info"></i>Layer looks are drawn on the device for this concept. No real map tiles are used.</p>`;
  }
  Object.assign(BL.act, {
    openHike: (el) => BL.go('hike', { id: el.dataset.id }),
    openPoi: (el) => { st().sel = { type: 'poi', id: el.dataset.id }; const p = D.POIS[el.dataset.id]; BL.go('explore'); M.flyTo({ cx: p.x, cy: p.y, s: 3.2, rot: 0 }); },
    clearSel: () => { st().sel = { type: 'hike', id: selHike()?.id || 'tnc' }; M.setMark('pin', null); BL.go('explore'); },
    filterHikes: (el) => { st().params.filter = el.dataset.f; BL.refresh(); },
    clearSearch: () => { st().params.q = ''; BL.render(); },
    previewSection: (el) => { const k = +el.dataset.k; st().params.sec = st().params.sec === k ? null : k; BL.refresh(); },
    layers: () => BL.openModal(layersDialog()),
    setBase: (el) => { M.setLayer(el.dataset.layer); BL.openModal(layersDialog()); BL.toast(`${el.querySelector('b').textContent} layer`); },
    overlay: (el) => {
      const k = el.dataset.key, on = !M.state[k];
      if (k === 'is3d') {
        M.set3D(on);
        BL.$('#mapwrap').classList.toggle('sky', on);
        if (on) M.flyTo({ cx: 215, cy: 262, s: 1.7, rot: 0 });
      }
      else if (k === 'coverage') { M.state.coverage = on; BL.offline.drawCoverage(); }
      else M.setOverlay(k, on);
      el.setAttribute('aria-checked', String(on));
    },
  });
})();
