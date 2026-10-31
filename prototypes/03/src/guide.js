// Guide tab: track and hut entries in a field-guide register, plus saved routes.
const Guide = {
  seg: 'tracks',
  init() {
    $('#v-guide').innerHTML = `<div class="view-head"><div class="eyebrow">Field guide · Aotearoa</div>
        <h1 class="title">Tracks &amp; huts</h1>
        <div class="seg" role="group" aria-label="Guide sections">
          <button data-s="tracks" aria-pressed="true">Tracks</button><button data-s="huts" aria-pressed="false">Huts</button>
          <button data-s="routes" aria-pressed="false">My routes</button></div></div>
      <div class="scroll"><div class="list" id="g-list"></div></div>`;
    $$('#v-guide .seg button').forEach(b => (b.onclick = () => { this.seg = b.dataset.s; this.show(); }));
  },
  show() {
    $$('#v-guide .seg button').forEach(b => b.setAttribute('aria-pressed', String(b.dataset.s === this.seg)));
    const list = $('#g-list');
    if (this.seg === 'tracks') {
      list.innerHTML = HIKES.map(h => `<button class="entry" data-h="${h.id}">
        <span class="entry-main"><span class="eyebrow">${h.kind} · ${h.region}</span><span class="entry-name">${h.name}</span>
        <span class="cat"><b>${h.km} km</b> · ${h.days}${h.mapped ? '' : ' · not mapped in concept'}</span></span>
        ${h.mapped ? `<span class="entry-spark">${sectionSVG(Track.pts, { w: 96, h: 40, axis: false })}</span>` : ''}
        ${icon('chev')}</button>`).join('');
      $$('[data-h]', list).forEach(b => (b.onclick = () => openHike(b.dataset.h)));
    } else if (this.seg === 'huts') {
      const stops = STOPS.filter(s => HUTS[s.id]);
      list.innerHTML = `<p class="list-note">Kepler Track · in walking order</p>` + stops.map(s => `<button class="entry" data-s="${s.id}">
        <span class="zone-tab ${s.above ? 'above' : 'below'}" aria-hidden="true"></span>
        <span class="entry-main"><span class="eyebrow">${HUTS[s.id].kind}</span><span class="entry-name">${s.name}</span>
        <span class="cat"><b>${fmt.m(s.e)}</b> · ${s.above ? 'above' : 'below'} the bushline${HUTS[s.id].bunks ? ` · ${HUTS[s.id].bunks} bunks` : ''}</span></span>
        ${icon('chev')}</button>`).join('');
      $$('[data-s]', list).forEach(b => (b.onclick = () => this.openStop(b.dataset.s)));
    } else {
      list.innerHTML = App.routes.length ? App.routes.map(r => `<div class="entry static">
        <span class="entry-main"><span class="eyebrow">Plotted · ${r.date}</span><span class="entry-name">${r.name}</span>
        <span class="cat"><b>${r.stats.dist.toFixed(1)} km</b> · ↑ ${fmt.m(r.stats.up)} · ~${fmt.hrs(r.stats.hours)}</span>
        <span class="entry-wide">${sectionSVG(r.samples, { w: 300, h: 56, axis: false })}</span></span>
        <button class="icon-btn" data-del="${r.id}" aria-label="Delete ${r.name}">${icon('trash')}</button></div>`).join('')
        : `<div class="empty"><p class="serif">No routes yet.</p><p class="prose">Plot one on the map. Points near a known track follow it, so a day route takes a few taps.</p>
          <button class="btn primary" id="g-plot">${icon('route', 'sm')}Plot a route</button></div>`;
      const plot = $('#g-plot');
      if (plot) plot.onclick = () => { App.go('map'); Plot.start(); };
      $$('[data-del]', list).forEach(b => (b.onclick = () => {
        const r = App.routes.find(x => x.id === b.dataset.del);
        App.routes = App.routes.filter(x => x !== r);
        App.toast(`${r.name} deleted`, 'trash');
        this.show();
      }));
    }
  },
  openKepler() {
    App.open('Great Walk · Fiordland', body => {
      const h = HIKES[0], st = Track.stats(0, 60.1);
      body.innerHTML = `<h2 class="title">${h.name}</h2>
        <div class="cat"><b>${h.km} km</b> loop · ${h.days} · ${h.season}</div>
        <p class="prose">${h.blurb}</p>
        <div class="plate"><div class="sec-wrap" id="k-sec"></div>${zoneKey()}</div>
        <div class="facts">
          <div><span>Ascent</span><b>${fmt.m(st.up)}</b></div><div><span>Descent</span><b>${fmt.m(st.down)}</b></div>
          <div><span>High point</span><b>${fmt.m(st.max)}</b></div><div><span>Above bushline</span><b>${st.above.toFixed(1)} km</b></div>
        </div>
        <h3 class="h3">Days</h3>
        <div class="days">${DAYS.map(d => {
          const a = Track.stop(d.from), b = Track.stop(d.to), s = Track.stats(a.km, b.km);
          return `<button class="day" data-a="${d.from}" data-b="${d.to}" aria-label="Follow ${d.label}, ${a.name} to ${b.name}">
            <span class="day-main"><span class="eyebrow">${d.label} · ${(b.km - a.km).toFixed(1)} km · ~${fmt.hrs(s.hours)}</span>
            <span class="day-route">${a.name} → ${b.name}</span>
            <span class="cat">↑ ${fmt.m(s.up)} · ↓ ${fmt.m(s.down)} · ${s.above.toFixed(1)} km on the tops</span></span>
            <span class="day-go">${icon('follow')}</span></button>`;
        }).join('')}</div>
        <h3 class="h3">Huts &amp; shelters</h3>
        <div class="chips">${STOPS.filter(s => HUTS[s.id]).map(s => `<button class="chip" data-s="${s.id}">${icon('hut', 'sm')}${s.name}</button>`).join('')}</div>
        <p class="caveat">Simulated entry. Check DOC for current track conditions, bookings and alerts.</p>
        <div class="btn-row sticky-actions">
          <button class="btn ghost" id="k-map">${icon('map', 'sm')}Show on map</button>
          <button class="btn primary" id="k-dl">${icon('offline', 'sm')}Save offline</button>
        </div>`;
      const host = $('#k-sec', body);
      host.innerHTML = sectionSVG(Track.pts, { w: host.clientWidth || 360, h: 150, tags: stopTags(0, 60.1, true), label: 'Kepler Track section' });
      $$('.day', body).forEach(b => (b.onclick = () => { Follow.setup(b.dataset.a, b.dataset.b); App.go('follow'); }));
      $$('.chip', body).forEach(b => (b.onclick = () => this.openStop(b.dataset.s)));
      $('#k-map', body).onclick = () => { App.go('map'); Explore.showHike(); Explore.M.fit(250, 400, 880, 1110); };
      $('#k-dl', body).onclick = () => { App.go('offline'); Offline.setMode('corridor'); };
    });
  },
  openStop(id) {
    const s = Track.stop(id), info = HUTS[id];
    App.open(info.kind + ' · Kepler Track', body => {
      const rel = Math.round(s.e - BUSHLINE_M);
      const huts = STOPS.filter(x => x.kind === 'hut' || x.kind === 'start');
      const prev = [...huts].reverse().find(x => x.km < s.km), next = huts.find(x => x.km > s.km);
      const a = Math.max(0, s.km - 6), b = Math.min(60.1, s.km + 6);
      body.innerHTML = `<h2 class="title">${s.name}</h2>
        <div class="cat"><b>${fmt.m(s.e)}</b> · km ${s.km} · grid ref <b>CD${String(Math.round(s.x)).padStart(4, '0')} ${String(Math.round(s.y)).padStart(4, '0')}</b> (sim.)</div>
        <div class="plate"><div class="eyebrow">Where it sits</div><div class="sec-wrap" id="s-sec"></div>
          <p class="plate-note"><span class="serif">${Math.abs(rel)} m ${rel >= 0 ? 'above' : 'below'} the bushline.</span>
          ${rel >= 0 ? 'Open ground nearby: expect wind and little shelter.' : 'Sheltered by forest; views open up higher.'}</p></div>
        <div class="facts">
          <div><span>Bunks</span><b>${info.bunks || 'None'}</b></div><div><span>Booking</span><b>${info.booking}</b></div>
          <div><span>Heating</span><b>${info.heating}</b></div><div><span>Cooking</span><b>${info.cooking}</b></div>
          <div class="wide"><span>Water</span><b>${info.water}</b></div>
        </div>
        <p class="prose">${info.note}</p>
        <div class="neighbours">
          ${prev ? `<div><span class="eyebrow">Previous</span><span class="serif">${prev.name}</span><span class="cat">${(s.km - prev.km).toFixed(1)} km back</span></div>` : ''}
          ${next ? `<div><span class="eyebrow">Next</span><span class="serif">${next.name}</span><span class="cat">${(next.km - s.km).toFixed(1)} km on</span></div>` : ''}
        </div>
        <p class="caveat">Simulated hut data. Facilities change; check DOC before you go.</p>
        <div class="btn-row">
          <button class="btn ghost" id="s-map">${icon('map', 'sm')}Show on map</button>
          <button class="btn primary" id="s-follow" ${next ? '' : 'disabled'}>${icon('follow', 'sm')}Follow to next</button>
        </div>`;
      const host = $('#s-sec', body);
      host.innerHTML = sectionSVG(Track.slice(a, b), { w: host.clientWidth || 360, h: 110, tags: stopTags(a, b, true), cursor: s.km, label: `Section around ${s.name}` });
      $('#s-map', body).onclick = () => { App.go('map'); Explore.selectStop(id); };
      $('#s-follow', body).onclick = () => { Follow.setup(id, next.id); App.go('follow'); };
    });
  },
};
