// Routes tab: hike list, route detail with profile and section picker, hut cards.
window.BL = window.BL || {};
BL.routes = (() => {
  const G = BL.geo, V = BL.view, M = BL.map, D = BL.data, A = BL.app, S = BL.state;
  const $ = (id) => document.getElementById(id);
  const R = { view: 'list', id: null, hut: null, sec: {} };
  const host = () => $('panel-routes');

  function section(r) {
    if (!R.sec[r.id]) {
      const ids = r.sectionIds || [];
      const find = (pid, dflt) => (r.pois.find((p) => p.poi.id === pid) || { i: dflt }).i;
      R.sec[r.id] = [find(ids[0], 0), find(ids[1], r.pts.length - 1)];
    }
    return R.sec[r.id];
  }
  function stops(r) {
    const out = [{ i: 0, name: 'Start' }];
    if (r.pois.length) r.pois.forEach((p) => { if (p.i > 0 && p.i < r.pts.length - 1) out.push({ i: p.i, name: p.poi.name }); });
    else [0.25, 0.5, 0.75].forEach((f) => { const i = Math.round((r.pts.length - 1) * f); out.push({ i, name: `${G.fmt.km(r.pts[i].d)} mark` }); });
    out.push({ i: r.pts.length - 1, name: 'End' });
    return out;
  }
  const meta = (r) => `${G.fmt.km(r.len)} · ↑ ${G.fmt.m(r.up)} · ${G.fmt.dur(r.hours)}`;

  function renderList() {
    const known = S.routes.filter((r) => r.kind !== 'Your route'), mine = S.routes.filter((r) => r.kind === 'Your route');
    const row = (r) => `<li><button class="row route-row" data-act="open-route" data-id="${r.id}">
      ${BL.profile.spark(r)}<span class="row-main"><b>${G.esc(r.name)}</b><small>${r.kind} · ${meta(r)}</small></span></button></li>`;
    host().innerHTML = `<h3 class="eyebrow sect first">On this map · Tongariro</h3><ul class="list">${known.map(row).join('')}</ul>
      <h3 class="eyebrow sect">Your routes</h3>
      ${mine.length ? `<ul class="list">${mine.map(row).join('')}</ul>` : `<div class="empty-card"><p>Routes you plot appear here, ready to follow or download.</p>
        <button class="btn" data-act="rt-plot"><svg class="ic"><use href="#i-pen"/></svg>Plot a route</button></div>`}
      <p class="fine">Track geometry, times and hut details are illustrative. Check DOC before you go.</p>`;
    M.route(null);
  }

  function renderDetail() {
    const r = A.route(R.id), [a, b] = section(r), st = G.stats(r.pts, a, b), list = stops(r);
    const opt = (sel, lim) => list.map((s) => `<option value="${s.i}" ${s.i === sel ? 'selected' : ''} ${lim(s.i) ? '' : 'disabled'}>${G.esc(s.name)}</option>`).join('');
    host().innerHTML = `
      <div class="sum">
        <div class="card-head slim"><button class="icon-btn" data-act="rt-back" aria-label="Back to routes"><svg class="ic"><use href="#i-back"/></svg></button>
          <div><p class="eyebrow">${r.kind} · section ${G.fmt.km(st.dist)}</p><h2>${G.esc(r.name)}</h2></div></div>
        <button class="spark-line" data-act="sheet" aria-label="Route ${G.fmt.km(r.len)}, ascent ${G.fmt.m(r.up)}, about ${G.fmt.dur(r.hours)}. Show elevation profile and section options."><span class="line"><b>${G.fmt.km(r.len)}</b> · ↑ ${G.fmt.m(r.up)} · ${G.fmt.dur(r.hours)}</span>${BL.profile.spark(r, 72, 24)}</button>
        <div class="act-row" style="margin-top:6px">
          <button class="btn primary grow" data-act="rt-follow"><svg class="ic"><use href="#i-play"/></svg>Follow section</button>
          <button class="btn" data-act="rt-download"><svg class="ic"><use href="#i-pack"/></svg>Download</button></div></div>
      <div class="more">
      <p class="blurb">${G.esc(r.blurb || '')}</p>
      <div class="stats4"><div><small>Distance</small><b>${G.fmt.km(r.len)}</b></div><div><small>Ascent</small><b>${G.fmt.m(r.up)}</b></div>
        <div><small>Descent</small><b>${G.fmt.m(r.down)}</b></div><div><small>Time</small><b>${G.fmt.dur(r.hours)}</b></div></div>
      <div class="pf" id="rtPf" aria-describedby="rtPfHint"></div>
      <p class="fine" id="rtPfHint">Drag along the profile to find that point on the map.</p>
      <h3 class="eyebrow sect">Follow a section</h3>
      <div class="sec-pick">
        <label><small>From</small><select data-sec="a" aria-label="Section start">${opt(a, (i) => i < b)}</select></label>
        <label><small>To</small><select data-sec="b" aria-label="Section end">${opt(b, (i) => i > a)}</select></label></div>
      <p class="sec-sum"><b>${G.fmt.km(st.dist)}</b> · ↑ ${G.fmt.m(st.up)} · ↓ ${G.fmt.m(st.down)} · about ${G.fmt.dur(st.hours)}</p>
      ${r.pois.length ? `<h3 class="eyebrow sect">Huts & landmarks</h3><ul class="list">${r.pois.map(({ poi, i }) => `<li>
        <button class="row" data-act="${D.HUTS[poi.id] ? 'hut' : 'rt-poi'}" data-id="${poi.id}" data-i="${i}">
        <span class="poi-ic t-${poi.type}" aria-hidden="true"></span><span class="row-main"><b>${poi.name}</b>
        <small>${D.HUTS[poi.id] ? `${D.HUTS[poi.id].bunks} bunks · ` : ''}${G.fmt.m(r.pts[i].e)}</small></span>
        <span class="row-num"><b>${G.fmt.km(r.pts[i].d)}</b><small>along</small></span></button></li>`).join('')}</ul>` : ''}</div>`;
    requestAnimationFrame(() => BL.profile.render($('rtPf'), r, {
      section: [a, b], height: 150,
      onScrub: (i) => M.scrub(i === null ? null : r.pts[i]),
    }));
    M.route(r, { section: [a, b] });
  }

  function renderHut() {
    const p = D.POIS.find((q) => q.id === R.hut), h = D.HUTS[R.hut];
    const r = S.routes.find((x) => x.pois.some((q) => q.poi.id === p.id)), at = r && r.pois.find((q) => q.poi.id === p.id);
    host().innerHTML = `
      <div class="card-head"><button class="icon-btn" data-act="hut-back" aria-label="Back"><svg class="ic"><use href="#i-back"/></svg></button>
        <div><p class="eyebrow">DOC ${h.kind}</p><h2>${p.name}</h2></div></div>
      <div class="hut-hero" aria-hidden="true"><svg viewBox="0 0 320 90"><path d="M0 70 60 46 110 58 170 22 230 50 320 38V90H0Z" class="hh-ridge"/>
        <path d="M128 80V58l22-16 22 16v22Z" class="hh-hut"/><path d="M144 80V66h12v14" class="hh-door"/></svg></div>
      <dl class="facts">
        <div><dt>Bunks</dt><dd>${h.bunks}</dd></div><div><dt>Elevation</dt><dd>${G.fmt.m(BL.terrain.elev(p.x, p.y))}</dd></div>
        ${at ? `<div class="wide"><dt>On route</dt><dd>${G.esc(r.name)} · ${G.fmt.km(r.pts[at.i].d)}</dd></div>` : ''}</dl>
      <ul class="chips static">${h.facilities.map((f) => `<li class="chip">${f}</li>`).join('')}</ul>
      <p class="blurb">${h.note}</p>
      <p class="fine">Illustrative details for this concept. Check DOC for current hut status and bookings.</p>
      <div class="btn-row two">
        ${at ? `<button class="btn primary" data-act="hut-end" data-id="${p.id}"><svg class="ic"><use href="#i-flag"/></svg>Make section end</button>` : ''}
        <button class="btn" data-act="poi" data-id="${p.id}"><svg class="ic"><use href="#i-map"/></svg>Show on map</button></div>`;
    M.route(r || null, r ? { section: section(r) } : {});
    V.set({ cx: p.x, cy: p.y, s: Math.max(V.state.s, 1) });
  }

  function render() {
    if (R.view === 'detail') renderDetail(); else if (R.view === 'hut') renderHut(); else renderList();
  }
  function open(id) {
    R.view = 'detail'; R.id = id;
    if (S.tab !== 'routes') A.setTab('routes', 'peek'); else { render(); A.setSheet('peek'); }
    const r = A.route(id);
    requestAnimationFrame(() => V.fit(r.pts.map((p) => p.x), r.pts.map((p) => p.y), 24));
  }

  Object.assign(A.actions, {
    'open-route': (el) => open(el.dataset.id),
    'rt-back': () => { R.view = 'list'; render(); if (S.sheet === 'peek') A.setSheet('half'); },
    'rt-plot': () => { A.setTab('map'); A.actions['plot-start'](); },
    'rt-follow': () => { const r = A.route(R.id); BL.follow.start(r, section(r)); },
    'rt-download': () => { BL.packs.setRoute(R.id); A.setTab('packs'); },
    'rt-poi': (el) => { const r = A.route(R.id), p = r.pts[+el.dataset.i]; M.scrub(p); V.set({ cx: p.x, cy: p.y }); },
    hut: (el) => { R.back = S.tab === 'routes' ? R.view : 'list'; R.view = 'hut'; R.hut = el.dataset.id; if (S.tab !== 'routes') A.setTab('routes', 'half'); else { render(); if (S.sheet === 'peek') A.setSheet('half'); } },
    'hut-back': () => { R.view = R.back === 'detail' && R.id ? 'detail' : 'list'; render(); },
    'hut-end': (el) => {
      const r = S.routes.find((x) => x.pois.some((q) => q.poi.id === el.dataset.id)), at = r.pois.find((q) => q.poi.id === el.dataset.id);
      const sec = section(r);
      if (at.i === 0) R.sec[r.id] = [0, Math.max(sec[1], 1)]; else R.sec[r.id] = [Math.min(sec[0], at.i - 1), at.i];
      A.toast(at.i === 0 ? 'This hut is the route start · set as section start' : `Section now ends at ${el.closest('.panel').querySelector('h2').textContent}`);
      R.id = r.id; R.view = 'detail'; render();
    },
  });

  function init() {
    A.register('routes', { show: render, hide: () => M.scrub(null) });
    document.getElementById('app').addEventListener('change', (e) => {
      const k = e.target.dataset.sec;
      if (!k) return;
      const r = A.route(R.id), sec = section(r);
      sec[k === 'a' ? 0 : 1] = +e.target.value;
      renderDetail();
    });
    A.on('routes', () => M.others(S.routes));
  }
  return { init, open, section };
})();
