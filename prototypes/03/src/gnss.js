// Satellite status: sky plot, signal strengths and fix quality, all simulated.
const Gnss = {
  sats: [],
  hidden: new Set(),
  init() {
    this.sats = makeSatellites();
    setInterval(() => this.drift(), 1000);
    this.chip();
  },
  used() { return this.sats.filter(s => s.used).length; },
  drift() {
    this.sats.forEach((s, i) => {
      s.az = (s.az + 0.15 + (i % 3) * 0.05) % 360;
      s.cn0 = Math.max(14, Math.min(48, s.cn0 + Math.round((Math.sin(Date.now() / 3000 + i) * 1.4))));
      s.used = s.cn0 > 27 && s.el > 12;
    });
    this.chip();
    if (this.body && this.body.isConnected) this.paint(true);
  },
  chip() {
    const acc = App.follow ? Math.round(App.follow.acc) : 5;
    const t = $('#chip-gnss-txt');
    if (t) t.textContent = `±${acc} m · ${this.used()} sats`;
  },
  open() {
    App.open('Satellites · simulated', body => {
      this.body = body;
      body.innerHTML = `<h2 class="title">Satellite fix</h2>
        <div class="cat" id="gn-sum"></div>
        <div class="sky-card card"><svg class="sky" viewBox="-110 -110 220 220" role="img" aria-label="Sky plot of satellites by direction and elevation" id="sky"></svg>
          <div class="sky-legend" id="gn-filters" role="group" aria-label="Show constellations"></div></div>
        <div class="facts" id="gn-facts"></div>
        <h3 class="h3">Signal strength <span class="muted">C/N₀ dB-Hz</span></h3>
        <div class="bars" id="gn-bars"></div>
        <p class="caveat">Simulated sky. On a device this view would come from Android's GNSS status and measurement APIs.</p>`;
      this.paint();
      return () => (this.body = null);
    });
  },
  paint(live) {
    const b = this.body;
    if (!b) return;
    const vis = this.sats.filter(s => !this.hidden.has(s.c));
    const used = this.sats.filter(s => s.used), dual = used.filter(s => s.dual).length;
    const acc = App.follow ? App.follow.acc : 4.6;
    $('#gn-sum', b).innerHTML = `<b>3D fix</b> · ${used.length} used of ${this.sats.length} in view · ${dual} dual-frequency (L1 + L5/E5a)`;
    let s = '';
    [90, 60, 30].forEach(r => (s += `<circle r="${r}" class="sky-ring"/>`));
    s += '<path d="M0 -96V96M-96 0H96" class="sky-ring"/>';
    [['N', 0, -101], ['E', 102, 0], ['S', 0, 103], ['W', -102, 0]].forEach(([t, x, y]) => (s += `<text x="${x}" y="${y}" class="sky-card-t" text-anchor="middle" dominant-baseline="middle">${t}</text>`));
    ['60°', '30°'].forEach((t, i) => (s += `<text x="3" y="${-(i ? 60 : 30) + 9}" class="sky-el">${t}</text>`));
    vis.forEach(v => {
      const r = 90 * (1 - v.el / 90), a = (v.az * Math.PI) / 180;
      const x = (Math.sin(a) * r).toFixed(1), y = (-Math.cos(a) * r).toFixed(1), C = CONSTELLATIONS[v.c];
      s += `<g transform="translate(${x} ${y})" class="sat ${v.used ? 'used' : ''}" style="--c:${C.color}">${satShape(C.shape)}
        <text y="-9" text-anchor="middle" class="sat-id">${v.id}</text></g>`;
    });
    $('#sky', b).innerHTML = s;
    if (!live) $('#gn-filters', b).innerHTML = Object.entries(CONSTELLATIONS).map(([k, C]) => {
      const n = this.sats.filter(x => x.c === k), u = n.filter(x => x.used).length;
      return `<button class="cons" aria-pressed="${!this.hidden.has(k)}" data-c="${k}" style="--c:${C.color}">
        <svg viewBox="-8 -8 16 16" aria-hidden="true" class="sat used">${satShape(C.shape)}</svg>${C.name}<span>${u}/${n.length}</span></button>`;
    }).join('');
    if (!live) $$('.cons', b).forEach(x => (x.onclick = () => {
      if (this.hidden.has(x.dataset.c)) this.hidden.delete(x.dataset.c); else this.hidden.add(x.dataset.c);
      this.paint();
    }));
    $('#gn-facts', b).innerHTML = `<div><span>Horizontal</span><b>±${acc.toFixed(1)} m</b></div><div><span>Vertical</span><b>±${(acc * 1.7).toFixed(1)} m</b></div>
      <div><span>HDOP</span><b>${(0.5 + 6 / used.length).toFixed(2)}</b></div><div><span>Time to first fix</span><b>7 s</b></div>`;
    $('#gn-bars', b).innerHTML = [...vis].sort((p, q) => q.cn0 - p.cn0).map(v => `<div class="bar-row ${v.used ? 'used' : ''}" style="--c:${CONSTELLATIONS[v.c].color}">
      <span class="bar-id">${v.id}</span><span class="bar-track"><i style="width:${((v.cn0 - 10) / 40 * 100).toFixed(0)}%"></i></span>
      <span class="bar-v">${v.cn0}</span><span class="bar-flag">${v.used ? 'used' : '—'}${v.dual ? ' · L5' : ''}</span></div>`).join('');
  },
};

function satShape(shape) {
  if (shape === 'square') return '<rect x="-5" y="-5" width="10" height="10" rx="1.5"/>';
  if (shape === 'triangle') return '<path d="M0 -6.5L6 5H-6Z"/>';
  if (shape === 'diamond') return '<path d="M0 -6.5L6.5 0L0 6.5L-6.5 0Z"/>';
  return '<circle r="5.5"/>';
}
