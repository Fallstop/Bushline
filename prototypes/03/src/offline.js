// Offline tab: pick sheets or a corridor, choose layers and detail, then a simulated resumable download.
const CELL_KM = 5;
const CELL = (CELL_KM * 1000) / UNIT_M;
const COLS = Math.ceil(MAP_W / CELL), ROWS = Math.ceil(MAP_H / CELL);

const Offline = {
  seg: 'download',
  mode: 'sheets',
  width: 2,
  wifi: true,
  sel: new Set(),
  job: null,
  packs: PACKS.map(p => ({ ...p })),
  cacheMb: 86,
  init() {
    // Default selection: every sheet the track passes through.
    Track.pts.forEach(p => this.sel.add(Math.floor(p.x / CELL) + ',' + Math.floor(p.y / CELL)));
    $('#v-offline').innerHTML = `<div class="view-head"><div class="eyebrow">Offline maps</div><h1 class="title">Carry the map</h1>
      <div class="seg" role="group" aria-label="Offline sections"><button data-s="download" aria-pressed="true">Download area</button>
      <button data-s="storage" aria-pressed="false">Storage</button></div></div>
      <div class="scroll" id="off-scroll"><div id="off-dl"></div><div id="off-st" hidden></div></div><div class="dl-foot" id="dl-foot"></div>`;
    $$('#v-offline .seg button').forEach(b => (b.onclick = () => { this.seg = b.dataset.s; this.show(); }));
    $('#off-dl').innerHTML = `<div class="dl-map"><div class="map-wrap" id="mw-dl"><svg id="map-dl" aria-label="Download coverage map. Tap sheets to add or remove them."></svg></div>
        <div class="seg dl-mode" role="group" aria-label="Coverage type"><button data-m="sheets" aria-pressed="true">Sheets</button><button data-m="corridor" aria-pressed="false">Corridor</button></div>
        <div class="dl-legend" id="dl-legend"></div></div>
      <div class="pad">
        <div class="corridor-row" id="corr-row" hidden><label for="corr">Corridor width each side</label>
          <input type="range" id="corr" min="0.5" max="5" step="0.5" value="${this.width}"><output id="corr-out">${this.width} km</output></div>
        <h3 class="h3">Layers &amp; detail</h3><div id="dl-layers"></div>
        <div class="switch-row"><span>Download on Wi-Fi only</span><button class="switch" role="switch" id="wifi" aria-checked="true" aria-label="Download on Wi-Fi only"></button></div>
        <p class="caveat">Sizes are estimates for this concept. Nothing is downloaded.</p></div>`;
    const M = (this.M = createMap($('#map-dl'), { compact: true, pan: false, pad: { t: 50, b: 40 } }));
    M.setLayer('topo');
    M.svg.classList.add('no-grid');
    M.onTap = p => this.tapCell(p);
    new ResizeObserver(() => { M.apply(); M.fit(200, 370, 910, 1140); }).observe(M.svg);
    $$('.dl-mode button').forEach(b => (b.onclick = () => this.setMode(b.dataset.m)));
    $('#corr').oninput = e => {
      if (this.job) { e.target.value = this.width; return this.locked('coverage'); }
      this.width = +e.target.value;
      $('#corr-out').textContent = this.width + ' km';
      this.draw();
    };
    $('#wifi').onclick = () => { this.wifi = !this.wifi; $('#wifi').setAttribute('aria-checked', String(this.wifi)); };
    this.draw();
  },
  show() {
    $$('#v-offline .seg button').forEach(b => b.setAttribute('aria-pressed', String(b.dataset.s === this.seg)));
    $('#off-dl').hidden = this.seg !== 'download';
    $('#off-st').hidden = this.seg !== 'storage';
    $('#dl-foot').hidden = this.seg !== 'download';
    if (this.seg === 'storage') Storage.render();
    else requestAnimationFrame(() => { this.M.apply(); this.M.fit(200, 370, 910, 1140); });
  },
  // A paused job still owns its coverage and layers, so only cancel or completion unlocks them.
  locked(what) {
    App.toast(`Cancel the download to change ${what}`, 'close');
  },
  setMode(m) {
    if (this.job) return this.locked('coverage');
    this.mode = m;
    this.seg = 'download';
    this.show();
    $$('.dl-mode button').forEach(b => b.setAttribute('aria-pressed', String(b.dataset.m === m)));
    $('#corr-row').hidden = m !== 'corridor';
    this.draw();
  },
  tapCell([x, y]) {
    if (this.mode !== 'sheets') return App.toast('Switch to Sheets to pick tiles by hand', 'map');
    if (this.job) return this.locked('coverage');
    const key = Math.floor(x / CELL) + ',' + Math.floor(y / CELL);
    if (this.sel.has(key)) this.sel.delete(key); else this.sel.add(key);
    this.draw();
  },
  cells() {
    if (this.mode === 'sheets') return [...this.sel];
    const reach = (this.width * 1000) / UNIT_M, out = new Set();
    Track.pts.forEach(p => {
      for (let cx = Math.floor((p.x - reach) / CELL); cx <= Math.floor((p.x + reach) / CELL); cx++)
        for (let cy = Math.floor((p.y - reach) / CELL); cy <= Math.floor((p.y + reach) / CELL); cy++) out.add(cx + ',' + cy);
    });
    return [...out].filter(k => { const [c, r] = k.split(',').map(Number); return c >= 0 && r >= 0 && c < COLS && r < ROWS; });
  },
  areaKm2() {
    return this.mode === 'sheets' ? this.sel.size * CELL_KM * CELL_KM : 60.1 * this.width * 2 + Math.PI * this.width ** 2;
  },
  estimate() {
    const a = this.areaKm2();
    return DL_LAYERS.map(l => ({ l, mb: l.on ? a * l.details[l.pick][1] : 0 }));
  },
  draw() {
    $('#corr').disabled = !!this.job;
    this.drawCells();
    this.drawLayers();
    this.drawFoot();
  },
  drawCells() {
    const M = this.M;
    M.clearScaled(M.over);
    const job = this.job, cells = job ? job.cells.map(c => c.key) : this.cells();
    if (this.mode === 'corridor') {
      el('path', { d: Track.pathD(0, 60.1), class: 'corr-band', 'stroke-width': ((this.width * 2000) / UNIT_M).toFixed(1) }, M.over);
    }
    for (let c = 0; c < COLS; c++) for (let r = 0; r < ROWS; r++) {
      const key = c + ',' + r, on = cells.includes(key);
      const jc = job && job.cells.find(x => x.key === key);
      const g = el('g', { class: 'cell' + (on ? ' on' : '') + (jc ? (jc.p >= 1 ? ' done' : jc.p > 0 ? ' busy' : ' queued') : '') }, M.over);
      el('rect', { x: c * CELL, y: r * CELL, width: CELL, height: CELL }, g);
      if (jc && jc.p > 0 && jc.p < 1) el('rect', { x: c * CELL, y: (r + 1 - jc.p) * CELL, width: CELL, height: jc.p * CELL, class: 'cell-fill' }, g);
      if (on || this.mode === 'sheets') {
        const t = el('text', { x: c * CELL + 8, y: r * CELL + 22, class: 'cell-code' }, g);
        t.textContent = String.fromCharCode(65 + c) + (r + 1);
      }
    }
    const n = cells.length, area = Math.round(this.areaKm2());
    $('#dl-legend').innerHTML = this.mode === 'sheets'
      ? `<b>${n}</b> sheet${n === 1 ? '' : 's'} · ${area} km² · tap to add or remove`
      : `<b>Kepler Track</b> ± ${this.width} km · ${area} km²`;
  },
  drawLayers() {
    const est = this.estimate();
    $('#dl-layers').innerHTML = est.map(({ l, mb }, i) => `<div class="layer-row ${l.on ? '' : 'off'}">
      <div class="lr-top"><button class="switch" role="switch" aria-checked="${l.on}" data-on="${i}" aria-label="Include ${l.name}"></button>
        <div class="lr-name"><b>${l.name}</b><span>${l.note}</span></div><span class="lr-mb">${l.on ? mbText(mb) : '—'}</span></div>
      <div class="seg sm" role="group" aria-label="${l.name} detail">${l.details.map((d, k) => `<button data-l="${i}" data-k="${k}" aria-pressed="${k === l.pick}" ${l.on ? '' : 'disabled'}>${d[0]}</button>`).join('')}</div></div>`).join('');
    $$('#dl-layers [data-on]').forEach(b => (b.onclick = () => {
      if (this.job) return this.locked('layers');
      const l = DL_LAYERS[b.dataset.on];
      l.on = !l.on;
      this.draw();
    }));
    $$('#dl-layers [data-l]').forEach(b => (b.onclick = () => {
      if (this.job) return this.locked('detail');
      DL_LAYERS[b.dataset.l].pick = +b.dataset.k;
      this.draw();
    }));
  },
  drawFoot() {
    const foot = $('#dl-foot'), total = this.estimate().reduce((s, x) => s + x.mb, 0), j = this.job;
    const free = Storage.freeGb();
    if (!j) {
      const empty = total < 0.5;
      foot.innerHTML = `<div class="foot-txt"><b>${mbText(total)}</b><span>estimate · ${free.toFixed(1)} GB free</span></div>
        <button class="btn primary" id="dl-go" ${empty ? 'disabled' : ''}>${icon('offline', 'sm')}Download</button>`;
      $('#dl-go').onclick = () => this.start(total);
      return;
    }
    const done = j.cells.reduce((s, c) => s + c.p, 0) / j.cells.length;
    foot.innerHTML = `<div class="foot-prog"><div class="foot-txt"><b>${mbText(j.total * done)} of ${mbText(j.total)}</b>
        <span>${j.paused ? 'Paused · resumes where it stopped' : `${j.cells.filter(c => c.p >= 1).length} of ${j.cells.length} sheets · simulated`}</span></div>
        <div class="bar"><i style="width:${(done * 100).toFixed(1)}%"></i></div></div>
      <button class="icon-btn ring" id="dl-pause" aria-label="${j.paused ? 'Resume download' : 'Pause download'}">${icon(j.paused ? 'play' : 'pause')}</button>
      <button class="icon-btn ring" id="dl-cancel" aria-label="Cancel download">${icon('close')}</button>`;
    $('#dl-pause').onclick = () => this.pause();
    $('#dl-cancel').onclick = () => this.cancel();
  },
  start(total) {
    const cells = this.cells().map(key => ({ key, p: 0 }));
    // Order sheets along the track so the fill reads as a sweep.
    const order = k => { const [c, r] = k.split(',').map(Number); return Track.nearestKm((c + 0.5) * CELL, (r + 0.5) * CELL).km; };
    cells.sort((a, b) => order(a.key) - order(b.key));
    // Simulated pace: 6–24 s regardless of size, so the sweep is watchable.
    const ticks = Math.min(24, Math.max(6, total / 25)) / 0.14;
    const name = this.mode === 'sheets' ? `Kepler area · ${cells.length} sheets` : `Kepler corridor ± ${this.width} km`;
    const layers = DL_LAYERS.filter(l => l.on).map(l => `${l.name.split(' ')[0]} ${l.details[l.pick][0].toLowerCase()}`).join(' · ');
    this.job = { cells, total, name, layers, paused: false, step: cells.length / ticks / 3 };
    this.draw();
    this.tick();
  },
  tick() {
    const j = this.job;
    if (!j || j.paused) return;
    j.cells.filter(c => c.p < 1).slice(0, 3).forEach(c => (c.p = Math.min(1, c.p + j.step)));
    this.drawCells();
    this.drawFoot();
    if (j.cells.every(c => c.p >= 1)) return this.finish();
    j.timer = setTimeout(() => this.tick(), 140);
  },
  pause() {
    const j = this.job;
    j.paused = !j.paused;
    clearTimeout(j.timer);
    App.toast(j.paused ? 'Download paused' : 'Download resumed', j.paused ? 'pause' : 'play');
    if (!j.paused) this.tick(); else this.drawFoot();
  },
  cancel() {
    clearTimeout(this.job.timer);
    this.job = null;
    App.toast('Download cancelled. Partial sheets discarded.', 'close');
    this.draw();
  },
  finish() {
    const j = this.job;
    this.job = null;
    this.packs.unshift({ id: 'p' + Date.now(), name: j.name, layers: j.layers, mb: Math.round(j.total), date: 'Today', state: 'ok', fresh: true });
    App.toast(`${j.name} saved · ${mbText(j.total)}`);
    this.draw();
  },
};

function mbText(mb) {
  return mb >= 1000 ? (mb / 1000).toFixed(2) + ' GB' : Math.max(0, Math.round(mb)) + ' MB';
}
