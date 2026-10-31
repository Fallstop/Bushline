// Map tab: layers, search, the track sheet with its scrubbable section, hut cards.
const Explore = {
  M: null,
  mode: 'hike',
  sel: null,
  init() {
    const M = (this.M = createMap($('#map-main'), { pad: () => ({ t: 112, b: this.sheetH() + 8 }) }));
    M.setLayer('topo');
    M.onTap = (p, id) => {
      if (this.mode === 'plot') return Plot.add(p);
      if (id) return this.selectStop(id);
      if (this.sel) this.showHike();
    };
    M.onView = () => this.drawScale();
    el('defs', {}, M.svg).innerHTML = `<radialGradient id="cone-grad" cx="0" cy="0" r="1" gradientUnits="objectBoundingBox">
      <stop offset="0" stop-color="#e2541c" stop-opacity=".55"/><stop offset="1" stop-color="#e2541c" stop-opacity="0"/></radialGradient>`;
    $('#z-in').onclick = () => M.zoomBy(1.5);
    $('#z-out').onclick = () => M.zoomBy(1 / 1.5);
    $('#z-locate').onclick = () => this.locate();
    $('#chip-gnss').onclick = () => Gnss.open();
    $('#btn-layers').onclick = () => this.toggleLayers();
    $('#btn-plot').onclick = () => (this.mode === 'plot' ? Plot.exit() : Plot.start());
    this.initSearch();
    this.showHike();
    new ResizeObserver(() => M.apply()).observe(M.svg);
    requestAnimationFrame(() => M.fit(250, 400, 880, 1110));
  },
  show() { requestAnimationFrame(() => this.M.apply()); },
  drawScale() {
    const s = scaleBar(this.M), box = $('#scale-main');
    $('span', box).textContent = s.label;
    $('i', box).style.width = s.px + 'px';
  },
  sheetH() { return $('#sheet').classList.contains('collapsed') ? 92 : $('#sheet').offsetHeight || 300; },
  placeFab() {
    const h = this.sheetH();
    $('#btn-plot').style.bottom = h + 12 + 'px';
    $('#scale-main').style.bottom = h + 20 + 'px';
  },
  sheet(html) {
    const s = $('#sheet');
    s.classList.remove('collapsed');
    s.innerHTML = `<button class="handle" aria-label="Collapse details" aria-expanded="true"></button>${html}`;
    $('.handle', s).onclick = () => {
      const c = s.classList.toggle('collapsed');
      $('.handle', s).setAttribute('aria-expanded', String(!c));
      $('.handle', s).setAttribute('aria-label', c ? 'Expand details' : 'Collapse details');
      this.placeFab();
    };
    requestAnimationFrame(() => this.placeFab());
  },
  highlight(a, b) {
    const M = this.M;
    $$('.sec-hi, .sec-hi-case', M.over).forEach(n => n.remove());
    M.svg.classList.toggle('dim-track', a != null);
    if (a == null) return;
    const d = Track.pathD(a, b);
    el('path', { d, class: 'sec-hi-case' }, M.over);
    el('path', { d, class: 'sec-hi' }, M.over);
  },
  showHike() {
    this.mode = 'hike';
    this.sel = null;
    $$('.mk.sel', this.M.svg).forEach(n => n.classList.remove('sel'));
    if (!App.follow) this.highlight(null);
    const st = Track.stats(0, 60.1);
    this.sheet(`<div class="eyebrow">Great Walk · Fiordland</div><h2 class="title">Kepler Track</h2>
      <div class="cat"><b>60.1 km</b> loop · ↑ ${fmt.m(st.up)} · 3–4 days · <b>${st.above.toFixed(1)} km</b> above the bushline</div>
      <div class="sec-wrap" id="sh-sec"></div>
      <div class="scrub-read" aria-live="polite"><span id="sr-l">Drag the section to find places on the map</span><span id="sr-r"></span></div>
      <div class="actions">
        <button class="btn ghost" id="a-entry">${icon('guide', 'sm')}Entry</button>
        <button class="btn ghost" id="a-follow">${icon('follow', 'sm')}Follow</button>
        <button class="btn ghost" id="a-off">${icon('offline', 'sm')}Offline</button>
      </div>`);
    this.drawSection(0, 60.1);
    $('#a-entry').onclick = () => Guide.openKepler();
    $('#a-follow').onclick = () => { Follow.setup('luxmore', 'iris'); App.go('follow'); };
    $('#a-off').onclick = () => { App.go('offline'); Offline.setMode('corridor'); };
  },
  drawSection(a, b) {
    const host = $('#sh-sec');
    const samples = Track.slice(a, b);
    const render = cursor => {
      host.innerHTML = sectionSVG(samples, { w: host.clientWidth || 360, h: 104, tags: stopTags(a, b, true), cursor,
        label: 'Kepler Track elevation section coloured by vegetation zone' });
    };
    render(null);
    let dot = null, active = false;
    const at = ev => {
      const km = sectionKmFromEvent(host, ev, a, b), p = Track.at(km);
      render(km);
      if (!dot) dot = this.M.mark(this.M.top, 'scrub', p.x, p.y, { inner: '<circle r="8" class="scrub-dot"/>' });
      this.M.move(dot, p.x, p.y);
      const zone = { forest: 'beech forest', tussock: 'tussock tops', scree: 'scree and rock' }[p.zone];
      $('#sr-l').textContent = `km ${km.toFixed(1)} · ${fmt.m(p.e)}`;
      $('#sr-r').textContent = zone;
    };
    host.onpointerdown = ev => { active = true; host.setPointerCapture(ev.pointerId); at(ev); };
    host.onpointermove = ev => active && at(ev);
    host.onpointerup = () => (active = false);
    host.tabIndex = 0;
    host.setAttribute('role', 'slider');
    host.setAttribute('aria-label', 'Scrub along the track section');
    let kbKm = a;
    host.onkeydown = ev => {
      if (!['ArrowLeft', 'ArrowRight'].includes(ev.key)) return;
      kbKm = Math.max(a, Math.min(b, kbKm + (ev.key === 'ArrowRight' ? 1 : -1)));
      const r = host.getBoundingClientRect();
      at({ clientX: r.left + 4 + ((kbKm - a) / (b - a)) * (r.width - 8) });
    };
  },
  selectStop(id) {
    const s = Track.stop(id), info = HUTS[id];
    if (!s) return;
    this.mode = 'hut';
    this.sel = id;
    $$('.mk.sel', this.M.svg).forEach(n => n.classList.remove('sel'));
    const mk = $(`.mk[data-id="${id}"]`, this.M.svg);
    if (mk) mk.classList.add('sel');
    const rel = Math.round(s.e - BUSHLINE_M);
    const kindLabel = info ? info.kind : s.kind === 'road' ? 'Road end' : 'Track start';
    this.sheet(`<div class="sheet-head"><div><div class="eyebrow">${kindLabel} · km ${s.km}</div><h2 class="title">${s.name}</h2></div>
        <button class="icon-btn" id="h-close" aria-label="Close and show the whole track">${icon('close')}</button></div>
      <div class="cat"><b>${fmt.m(s.e)}</b>${info && info.bunks ? ` · <b>${info.bunks}</b> bunks` : ''} · ${Math.abs(rel)} m ${rel >= 0 ? 'above' : 'below'} the bushline</div>
      <p class="prose">${info ? info.note : 'Car park and track entrance.'}</p>
      <div class="actions">
        <button class="btn ghost" id="h-entry" ${info ? '' : 'disabled'}>${icon('hut', 'sm')}Entry</button>
        <button class="btn ghost" id="h-follow">${icon('follow', 'sm')}Follow</button>
        <button class="btn ghost" id="h-dl">${icon('offline', 'sm')}Offline</button>
      </div>`);
    $('#h-close').onclick = () => this.showHike();
    $('#h-entry').onclick = () => Guide.openStop(id);
    $('#h-follow').onclick = () => {
      const next = STOPS.find(x => x.km > s.km && x.kind === 'hut') || STOPS[STOPS.length - 1];
      Follow.setup(id === 'gates2' ? 'gates' : id, next.id);
      App.go('follow');
    };
    $('#h-dl').onclick = () => { App.go('offline'); Offline.setMode('corridor'); };
    this.M.center(s.x, s.y, Math.min(this.M.vb.w, 420));
  },
  locate() {
    const km = App.follow ? App.follow.km : 15.2, p = Track.at(km);
    this.showMe(p, App.follow ? App.follow.heading : p.heading);
    this.M.center(p.x, p.y, 260);
    App.toast('Simulated position, not from your device', 'locate');
  },
  showMe(p, heading) {
    const M = this.M;
    if (!this.me) {
      this.me = M.mark(M.top, 'me', p.x, p.y, { inner: `<circle r="22" class="me-acc"/>
        <path class="me-cone" d="M0 0L-16 -40A42 42 0 0 1 16 -40Z"/><circle r="8" class="me-dot"/>` });
    }
    M.move(this.me, p.x, p.y);
    $('.me-cone', this.me).setAttribute('transform', `rotate(${heading})`);
  },
  toggleLayers(force) {
    const pop = $('#layer-pop'), btn = $('#btn-layers');
    const open = force != null ? force : pop.hidden;
    pop.hidden = !open;
    btn.setAttribute('aria-expanded', String(open));
    if (!open) return;
    ['osm', 'imagery'].forEach(k => MapKit.paint(k));
    const svg = this.M.svg, layer = this.M.layer;
    const prev = id => `<svg class="map" data-layer="${id}" viewBox="470 360 300 300" aria-hidden="true">
      <use href="#img-${LAYER_IMG[id]}"/><use href="#g-cminor" class="m-cminor"/><use href="#g-cindex" class="m-cindex"/>
      <use href="#g-bushline" class="m-bushline"/><use href="#g-track" class="m-track"/></svg>`;
    const sw = (id, label) => `<div class="switch-row"><span>${label}</span><button class="switch" role="switch" data-ov="${id}"
      aria-checked="${!svg.classList.contains('no-' + id)}" aria-label="${label}"></button></div>`;
    pop.innerHTML = `<div class="sheet-head"><div class="eyebrow">Base map</div>
        <button class="icon-btn" id="lp-close" aria-label="Close layers">${icon('close')}</button></div>
      <div class="layer-grid" role="radiogroup" aria-label="Base map">${LAYERS.map(l => `<button class="layer-opt" role="radio"
        aria-checked="${l.id === layer}" data-layer="${l.id}">${prev(l.id)}${l.short}<span class="ld">${l.desc}</span></button>`).join('')}</div>
      ${sw('contours', 'Contours')}${sw('bushline', 'Bushline')}${sw('grid', '1 km grid')}`;
    $('#lp-close').onclick = () => this.toggleLayers(false);
    $$('.layer-opt', pop).forEach(b => (b.onclick = () => {
      this.M.setLayer(b.dataset.layer);
      $$('.layer-opt', pop).forEach(x => x.setAttribute('aria-checked', String(x === b)));
      const l = LAYERS.find(x => x.id === b.dataset.layer);
      App.toast(`${l.name} · illustrative rendering`, 'layers');
    }));
    $$('.switch', pop).forEach(b => (b.onclick = () => {
      const on = b.getAttribute('aria-checked') !== 'true';
      b.setAttribute('aria-checked', String(on));
      svg.classList.toggle('no-' + b.dataset.ov, !on);
    }));
  },
  initSearch() {
    const q = $('#q'), out = $('#q-results');
    const items = [
      ...HIKES.map(h => ({ name: h.name, meta: `${h.kind} · ${h.km} km`, go: () => openHike(h.id) })),
      ...STOPS.filter(s => s.id !== 'gates2').map(s => ({ name: s.name, meta: `${HUTS[s.id] ? HUTS[s.id].kind : 'Track point'} · ${fmt.m(s.e)}`, go: () => this.selectStop(s.id) })),
      ...PEAKS.filter(p => p.name).map(p => ({ name: p.name, meta: `Peak · ${fmt.m(App.T.heightAt(p.x, p.y))}`, go: () => this.M.center(p.x, p.y, 300) })),
      ...LABELS.filter(l => l.cls !== 'range').map(l => ({ name: l.t, meta: l.cls.includes('water') ? 'Lake' : l.cls === 'town' ? 'Town' : 'River', go: () => this.M.center(l.x, l.y, 500) })),
    ];
    const render = () => {
      const v = q.value.trim().toLowerCase();
      const hits = v ? items.filter(i => i.name.toLowerCase().includes(v)).slice(0, 5) : [];
      out.hidden = !v;
      out.innerHTML = hits.length ? hits.map((h, i) => `<button data-i="${items.indexOf(h)}"><span class="r-name">${h.name}</span><span class="r-meta">${h.meta}</span></button>`).join('')
        : `<button disabled><span class="r-meta">No places match “${q.value}”. Try a hut or lake name.</span></button>`;
      $$('button[data-i]', out).forEach(b => (b.onclick = () => {
        items[b.dataset.i].go();
        q.value = '';
        out.hidden = true;
        q.blur();
      }));
    };
    q.oninput = render;
    q.onkeydown = e => { if (e.key === 'Enter') { const b = $('button[data-i]', out); if (b) b.click(); } };
  },
};
