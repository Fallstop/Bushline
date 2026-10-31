'use strict';
// Sky: simulated GNSS constellation, sky plot, signal bars and fix quality.
(() => {
  const D = BL.data;
  const COLOR = { G: '#1361d6', E: '#0e7a5f', R: '#b3261e', C: '#8f4b00', J: '#6b3fa0' };
  const gs = { t: 0, canopy: false, hide: new Set(), sel: null, timer: 0 };

  function update() {
    gs.t += 1;
    for (const s of D.SATS) {
      s.az = (s.az + 0.08) % 360;
      s.cn0 = s.base + (BL.noise(gs.t / 4, s.az) - 0.5) * 6 - (gs.canopy ? 9 + (s.el < 40 ? 8 : 0) : 0);
      s.used = s.el > 10 && s.cn0 > 27;
    }
    const used = D.SATS.filter((s) => s.used).length;
    gs.used = used;
    gs.hdop = 0.55 + 7 / Math.max(4, used);
    gs.acc = 1.6 + 38 / Math.max(4, used) + (gs.canopy ? 4 : 0);
    BL.sim.acc = gs.acc;
    BL.$$('.fixv').forEach((el) => (el.textContent = `±${Math.round(gs.acc)} m`));
  }
  update();

  function shape(sys, r, cls) {
    const s = D.SYS[sys].shape;
    if (s === 'circle') return `<circle r="${r}" class="${cls}"/>`;
    if (s === 'square') return `<rect x="${-r * 0.88}" y="${-r * 0.88}" width="${r * 1.76}" height="${r * 1.76}" class="${cls}"/>`;
    if (s === 'triangle') return `<path d="M0 ${-r * 1.15}L${r} ${r * 0.75}H${-r}Z" class="${cls}"/>`;
    if (s === 'diamond') return `<path d="M0 ${-r * 1.2}L${r * 1.05} 0L0 ${r * 1.2}L${-r * 1.05} 0Z" class="${cls}"/>`;
    const pts = [...Array(6)].map((_, k) => `${(r * Math.cos((k * Math.PI) / 3)).toFixed(1)},${(r * Math.sin((k * Math.PI) / 3)).toFixed(1)}`).join(' ');
    return `<polygon points="${pts}" class="${cls}"/>`;
  }
  const glyph = (sys, used) => `<svg class="glyph" viewBox="-9 -9 18 18" width="18" height="18" aria-hidden="true" style="--c:${COLOR[sys]}">${shape(sys, 6.5, used ? 'g-used' : 'g-free')}</svg>`;
  const visible = () => D.SATS.filter((s) => !gs.hide.has(s.sys));

  function skyplot() {
    const R = 128, c = 150;
    let s = `<circle cx="${c}" cy="${c}" r="${R}" class="sky-0"/>`;
    for (const el of [30, 60]) s += `<circle cx="${c}" cy="${c}" r="${(R * (90 - el)) / 90}" class="sky-r"/><text x="${c + 4}" y="${c - (R * (90 - el)) / 90 + 13}" class="sky-l">${el}°</text>`;
    s += `<path d="M${c} ${c - R}V${c + R}M${c - R} ${c}H${c + R}" class="sky-r"/>`;
    s += [['N', c, c - R - 8], ['E', c + R + 10, c + 4], ['S', c, c + R + 17], ['W', c - R - 10, c + 4]]
      .map(([t, x, y]) => `<text x="${x}" y="${y}" text-anchor="middle" class="sky-c${t === 'N' ? ' n' : ''}">${t}</text>`).join('');
    const labelled = [];
    for (const sat of visible()) {
      const r = (R * (90 - sat.el)) / 90, a = (sat.az * Math.PI) / 180;
      const x = c + r * Math.sin(a), y = c - r * Math.cos(a);
      // Label only where there is room; the selected satellite is always labelled.
      const room = gs.sel === sat.id || labelled.every(([lx, ly]) => Math.hypot(lx - x, ly - y) > 26);
      if (room) labelled.push([x, y]);
      s += `<g class="sat${gs.sel === sat.id ? ' sel' : ''}" transform="translate(${x.toFixed(1)} ${y.toFixed(1)})" style="--c:${COLOR[sat.sys]}"
        data-act="satInfo" data-id="${sat.id}" role="button" tabindex="0" aria-label="${sat.id}, ${D.SYS[sat.sys].name}, ${sat.used ? 'used in fix' : 'not used'}">
        <circle r="15" class="sat-hit"/>${shape(sat.sys, 7, sat.used ? 'g-used' : 'g-free')}${room ? `<text x="10" y="-8" class="sat-id">${sat.id}</text>` : ''}</g>`;
    }
    return `<svg class="sky" viewBox="0 0 300 300" role="img" aria-label="Sky plot of ${visible().length} simulated satellites">${s}</svg>`;
  }
  function bars() {
    const list = visible().slice().sort((a, b) => b.cn0 - a.cn0);
    return list.map((s) => `<li class="${gs.sel === s.id ? 'sel' : ''}">
      <button class="sigrow" data-act="satInfo" data-id="${s.id}" style="--c:${COLOR[s.sys]}">${glyph(s.sys, s.used)}<span class="sig-id">${s.id}</span>
      <span class="sig-bar"><span style="width:${BL.clamp((s.cn0 - 10) / 40, 0, 1) * 100}%" class="${s.used ? 'u' : ''}"></span></span>
      <span class="sig-v">${Math.round(s.cn0)}</span>${s.used ? '<i data-icon="check"></i>' : '<span class="sig-x">–</span>'}</button></li>`).join('');
  }
  function detail() {
    const s = D.SATS.find((x) => x.id === gs.sel);
    if (!s) return '<p class="note"><i data-icon="info"></i>Tap a satellite for details. Filled symbols are used in the position fix.</p>';
    return `<div class="satcard" style="--c:${COLOR[s.sys]}">${glyph(s.sys, s.used)}<span><b>${s.id} · ${D.SYS[s.sys].name}</b><br>
      Elevation ${Math.round(s.el)}°, azimuth ${Math.round(s.az)}° · ${Math.round(s.cn0)} dB-Hz · ${s.used ? 'used in fix' : 'tracked, not used'}${s.dual ? ' · dual-frequency' : ''}</span></div>`;
  }
  const fixStats = () => `<dl class="stats">
      <div><dt>In fix</dt><dd>${gs.used}<small>/${D.SATS.length}</small></dd></div>
      <div><dt>Accuracy</dt><dd>±${gs.acc.toFixed(0)}<small> m</small></dd></div>
      <div><dt>HDOP</dt><dd>${gs.hdop.toFixed(1)}</dd></div>
      <div><dt>Bands</dt><dd class="sm">L1+L5</dd></div></dl>`;

  function paint() {
    const set = (id, html) => { const el = BL.$(id); if (el) { el.innerHTML = html; BL.hydrateIcons(el); } };
    set('#g-stats', fixStats());
    set('#g-sky', skyplot());
    set('#g-bars', bars());
    set('#g-detail', detail());
  }

  BL.views.gnss = {
    tab: 'gnss', sheet: 'full', label: 'Satellites', handle: false,
    enter() {
      clearInterval(gs.timer);
      gs.timer = setInterval(() => { update(); paint(); }, 1000);
    },
    leave: () => clearInterval(gs.timer),
    body: () => `<div class="row"><h2 class="title title-xl">Sky</h2><span class="badge badge-ok" id="g-fix">3D fix</span></div>
      <p class="lead">Satellites your receiver can hear right now. Positions and signals are simulated.</p>
      <div id="g-stats">${fixStats()}</div>
      <div class="sky-wrap" id="g-sky">${skyplot()}</div>
      <div class="chips" role="group" aria-label="Show constellations">${Object.entries(D.SYS).map(([k, v]) =>
        `<button class="chip chip-sys" data-act="satSys" data-sys="${k}" aria-pressed="${!gs.hide.has(k)}" style="--c:${COLOR[k]}">${glyph(k, true)}${v.name}</button>`).join('')}</div>
      <div id="g-detail">${detail()}</div>
      <button class="toggle" data-act="canopy" role="switch" aria-checked="${gs.canopy}"><span><b>Simulate dense bush</b><small>Weakens signals the way a forest canopy does</small></span><i class="sw"></i></button>
      <h3 class="h3">Signal strength · dB-Hz</h3><ul class="sig" id="g-bars">${bars()}</ul>`,
  };
  Object.assign(BL.act, {
    satInfo: (el) => { gs.sel = gs.sel === el.dataset.id ? null : el.dataset.id; paint(); },
    satSys: (el) => { const k = el.dataset.sys; gs.hide.has(k) ? gs.hide.delete(k) : gs.hide.add(k); el.setAttribute('aria-pressed', String(!gs.hide.has(k))); paint(); },
    canopy: (el) => { gs.canopy = !gs.canopy; el.setAttribute('aria-checked', String(gs.canopy)); update(); paint(); BL.announce(gs.canopy ? 'Dense bush simulated' : 'Open sky simulated'); },
  });
})();
