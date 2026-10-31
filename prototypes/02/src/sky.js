// Sky tab: simulated GNSS sky plot, signal strengths, DOP and a cold-start replay.
window.BL = window.BL || {};
BL.sky = (() => {
  const A = BL.app, S = BL.state;
  const $ = (id) => document.getElementById(id);
  const CONS = {
    G: { name: 'GPS', shape: 'M0-5A5 5 0 1 1 0 5A5 5 0 1 1 0-5Z', prns: [2, 5, 6, 11, 12, 13, 15, 18, 20, 25, 29], dual: [5, 6, 11, 18, 25] },
    E: { name: 'Galileo', shape: 'M0-6L6 0 0 6-6 0Z', prns: [1, 3, 5, 8, 13, 15, 21, 26, 31], dual: 'all' },
    R: { name: 'GLONASS', shape: 'M0-6L5.6 4.5H-5.6Z', prns: [1, 2, 8, 10, 17, 24], dual: [] },
    C: { name: 'BeiDou', shape: 'M-4.6-4.6H4.6V4.6H-4.6Z', prns: [6, 9, 11, 14, 16, 19, 20, 32, 37], dual: [19, 20, 32, 37] },
    J: { name: 'QZSS', shape: 'M0-5.6L4.9-2.8V2.8L0 5.6-4.9 2.8V-2.8Z', prns: [2, 3], dual: 'all' },
  };
  const rnd = (k) => { const x = Math.sin(k * 127.1 + 311.7) * 43758.5453; return x - Math.floor(x); };
  const sats = [];
  Object.entries(CONS).forEach(([c, def], ci) => def.prns.forEach((prn, k) => {
    const seed = ci * 40 + k;
    const el = c === 'J' ? 8 + rnd(seed) * 14 : 5 + Math.pow(rnd(seed + 1), 1.6) * 82;
    sats.push({ id: `${c}${String(prn).padStart(2, '0')}`, c, az: rnd(seed + 2) * 360, el, base: 18 + el * 0.3 + rnd(seed + 3) * 9,
      dual: def.dual === 'all' || def.dual.includes(prn), acquired: true, at: 0 });
  }));
  const K = { filter: Object.fromEntries(Object.keys(CONS).map((c) => [c, true])), picked: null, cold: 0 };
  const cn0 = (s) => (s.acquired ? Math.round(s.base + Math.sin(performance.now() / 1300 + s.az) * 1.5) : 0);
  const used = (s) => s.acquired && s.el > 10 && cn0(s) >= 28;

  function fix() {
    const u = sats.filter(used).length, tracked = sats.filter((s) => s.acquired).length;
    const state = u >= 5 ? '3D' : u === 4 ? '2D' : 'No fix', hdop = u >= 4 ? 3.4 / Math.sqrt(u) : null;
    return { u, tracked, state, hdop, vdop: hdop && hdop * 1.6, pdop: hdop && hdop * 1.9, acc: hdop ? Math.max(2, hdop * 4.6) : null };
  }

  function pos(s, R = 130) {
    const r = R * (1 - s.el / 90), a = (s.az * Math.PI) / 180;
    return { x: 150 + Math.sin(a) * r, y: 150 - Math.cos(a) * r };
  }
  function render() {
    const host = $('panel-sky'), vis = sats.filter((s) => K.filter[s.c]);
    const rings = [0, 30, 60].map((e) => `<circle cx="150" cy="150" r="${130 * (1 - e / 90)}" class="sk-ring"/><text x="${154}" y="${150 - 130 * (1 - e / 90) + 11}" class="sk-el">${e}°</text>`).join('');
    host.innerHTML = `
      <div class="sky-sum" id="skySum"></div>
      <div class="skyplot"><svg viewBox="0 0 300 300" role="img" aria-label="Sky plot of simulated satellites by direction and elevation">
        ${rings}<path d="M150 20V280M20 150H280" class="sk-ax"/>
        ${[['N', 150, 12], ['E', 290, 154], ['S', 150, 297], ['W', 10, 154]].map(([t, x, y]) => `<text x="${x}" y="${y}" class="sk-card">${t}</text>`).join('')}
        ${vis.map((s) => `<g class="sat" id="sat-${s.id}" data-act="sat" data-id="${s.id}" tabindex="0" role="button" aria-label="${CONS[s.c].name} ${s.id}">
          <circle r="13" class="hit"/><path d="${CONS[s.c].shape}" class="mk"/><text y="-9" class="sk-id">${s.id}</text></g>`).join('')}
      </svg></div>
      <p class="sat-pick" id="satPick" aria-live="polite">Tap a satellite for details.</p>
      <ul class="legend shapes">${Object.entries(CONS).map(([c, d]) => `<li><svg viewBox="-7 -7 14 14" width="14" height="14"><path d="${d.shape}" class="mk"/></svg>${d.name}</li>`).join('')}
        <li class="key"><b class="kf"></b>used in fix</li><li class="key"><b class="ko"></b>tracked only</li></ul>
      <div class="chips" role="group" aria-label="Show constellations" id="skyFilters"></div>
      <h3 class="eyebrow sect">Signal strength · C/N0 dB-Hz</h3>
      <div class="snr" id="snr"></div>
      <div class="btn-row two">
        <button class="btn" data-act="cold"><svg class="ic"><use href="#i-refresh"/></svg>Replay cold start</button>
        <button class="btn" data-act="tab" data-tab="map"><svg class="ic"><use href="#i-map"/></svg>Back to map</button></div>
      <p class="fine">Satellite positions and signals are simulated. On Android this view reads GnssStatus and GnssMeasurement.</p>`;
    update();
  }

  function update() {
    const f = fix();
    $('gnssState').textContent = f.state === 'No fix' ? '—' : f.state;
    $('gnssChip').dataset.state = f.state;
    if (S.mode !== 'follow') $('gnssAcc').textContent = f.acc ? `±${Math.round(f.acc)} m` : 'no fix';
    if (S.tab !== 'sky' || !$('skySum')) return;
    $('skySum').innerHTML = `<div class="fix"><span class="fix-badge s-${f.state[0]}">${f.state === 'No fix' ? 'Searching' : f.state + ' fix'}</span>
      <b>${f.acc ? '±' + f.acc.toFixed(1) + ' m' : '—'}</b><small>horizontal</small></div>
      <dl class="dops"><div><dt>Used</dt><dd>${f.u}<small>/${f.tracked}</small></dd></div><div><dt>HDOP</dt><dd>${f.hdop ? f.hdop.toFixed(1) : '—'}</dd></div>
        <div><dt>VDOP</dt><dd>${f.vdop ? f.vdop.toFixed(1) : '—'}</dd></div><div><dt>Dual freq</dt><dd>${sats.filter((s) => used(s) && s.dual).length}</dd></div></dl>`;
    sats.forEach((s) => {
      const g = $(`sat-${s.id}`);
      if (!g) return;
      const p = pos(s);
      g.setAttribute('transform', `translate(${p.x.toFixed(1)} ${p.y.toFixed(1)})`);
      g.setAttribute('class', `sat${used(s) ? ' used' : ''}${s.acquired ? '' : ' lost'}${K.picked === s.id ? ' picked' : ''}`);
    });
    const chips = $('skyFilters');
    if (!chips.children.length) chips.innerHTML = Object.keys(CONS).map((c) => `<button class="chip" data-act="sky-filter" data-c="${c}" aria-pressed="${K.filter[c]}"></button>`).join('');
    [...chips.children].forEach((b) => {
      const all = sats.filter((s) => s.c === b.dataset.c);
      b.textContent = `${CONS[b.dataset.c].name} ${all.filter(used).length}/${all.length}`;
    });
    const rows = sats.filter((s) => K.filter[s.c]).sort((a, b) => cn0(b) - cn0(a));
    $('snr').innerHTML = rows.map((s) => `<div class="snr-row${used(s) ? ' used' : ''}"><span class="snr-id"><svg viewBox="-7 -7 14 14" width="12" height="12"><path d="${CONS[s.c].shape}" class="mk"/></svg>${s.id}</span>
      <span class="snr-bar"><i style="width:${(cn0(s) / 52) * 100}%"></i></span><b>${cn0(s) || '—'}</b><em>${s.dual ? 'L5' : ''}</em></div>`).join('');
    if (K.picked) pick(K.picked);
  }
  function pick(id) {
    const s = sats.find((x) => x.id === id);
    K.picked = id;
    $('satPick').innerHTML = `<b>${s.id}</b> ${CONS[s.c].name} · az ${Math.round(s.az)}° · el ${Math.round(s.el)}° · ${cn0(s) || '—'} dB-Hz · ${used(s) ? 'used in fix' : s.acquired ? 'tracked, not used' : 'searching'}${s.dual ? ' · dual frequency' : ''}`;
  }

  Object.assign(A.actions, {
    sat: (el) => { pick(el.dataset.id); update(); },
    'sky-filter': (el) => { K.filter[el.dataset.c] = !K.filter[el.dataset.c]; render(); },
    cold: () => {
      sats.forEach((s) => { s.acquired = false; s.at = 1 + rnd(s.base) * 9 + (s.el < 15 ? 3 : 0); });
      K.cold = performance.now();
      A.toast('Cold start · almanac cleared (simulated)');
      update();
    },
  });

  function init() {
    A.register('sky', { show: render });
    setInterval(() => {
      const t = (performance.now() - K.cold) / 1000;
      sats.forEach((s) => { s.az = (s.az + 0.05) % 360; if (!s.acquired && t >= s.at) s.acquired = true; });
      update();
    }, 1000);
    $('panel-sky').addEventListener('keydown', (e) => { if (e.key === 'Enter' && e.target.dataset.act === 'sat') A.actions.sat(e.target); });
    update();
  }
  return { init };
})();
