// Quick route plotting on the main map. Points near the Kepler Track snap to it.
const SNAP_UNITS = 26;

const Plot = {
  pts: [],
  snap: true,
  seq: 0,
  start() {
    const E = Explore;
    E.mode = 'plot';
    E.toggleLayers(false);
    this.pts = [];
    $('#plot-hint').hidden = false;
    $('#chip-gnss').hidden = true;
    $('#btn-plot').innerHTML = icon('close') + 'Cancel';
    $('#btn-plot').setAttribute('aria-label', 'Cancel route plotting');
    E.highlight(null);
    E.M.svg.classList.add('dim-track');
    this.render();
  },
  exit() {
    const E = Explore;
    E.M.clearScaled(E.M.over);
    E.M.svg.classList.remove('dim-track');
    $('#plot-hint').hidden = true;
    $('#chip-gnss').hidden = false;
    $('#btn-plot').innerHTML = icon('route') + 'Plot route';
    $('#btn-plot').removeAttribute('aria-label');
    E.showHike();
    if (App.follow) E.highlight(App.follow.a, App.follow.b);
  },
  add([x, y]) {
    let p = { x, y, km: null };
    if (this.snap) {
      const n = Track.nearestKm(x, y);
      if (n.dist < SNAP_UNITS) {
        const q = Track.at(n.km);
        p = { x: q.x, y: q.y, km: n.km };
      }
    }
    this.pts.push(p);
    $('#plot-hint').hidden = true;
    this.render();
  },
  // Expands waypoints into a polyline; consecutive snapped points follow the track.
  line() {
    const out = [];
    this.pts.forEach((p, i) => {
      const prev = this.pts[i - 1];
      if (prev && prev.km != null && p.km != null && Math.abs(p.km - prev.km) > 0.2) {
        const a = Math.min(prev.km, p.km), b = Math.max(prev.km, p.km);
        let seg = Track.slice(a, b).map(q => [q.x, q.y]);
        if (prev.km > p.km) seg = seg.reverse();
        out.push(...seg);
      }
      out.push([p.x, p.y]);
    });
    return out;
  },
  render() {
    const E = Explore, M = E.M;
    M.clearScaled(M.over);
    const line = this.line();
    if (line.length > 1) el('path', { d: 'M' + line.map(p => p.map(v => v.toFixed(1)).join(' ')).join('L'), class: 'plot-line' }, M.over);
    this.pts.forEach((p, i) => M.mark(M.over, 'node', p.x, p.y, { inner: `<circle r="${i ? 6 : 7}" class="plot-node ${i ? '' : 'first'}"/>` }));
    const samples = line.length > 1 ? samplePolyline(App.T, line) : [];
    const st = profileStats(samples);
    const n = this.pts.length;
    E.sheet(`<div class="sheet-head"><div><div class="eyebrow">New route · ${n} point${n === 1 ? '' : 's'}</div>
        <h2 class="title md">${n < 2 ? 'Tap the map to start' : 'Route draft'}</h2></div></div>
      <div class="readout">
        <div><b>${st.dist.toFixed(1)}</b><span>km</span></div><div><b>${Math.round(st.up)}</b><span>m up</span></div>
        <div><b>${Math.round(st.down)}</b><span>m down</span></div><div><b>${n < 2 ? '–' : fmt.hrs(st.hours)}</b><span>est.</span></div>
      </div>
      <div class="sec-wrap" id="plot-sec"></div>
      <div class="switch-row"><span>Follow known tracks</span><button class="switch" role="switch" id="snap" aria-checked="${this.snap}" aria-label="Follow known tracks"></button></div>
      <div class="btn-row">
        <button class="btn ghost" id="p-undo" ${n ? '' : 'disabled'}>${icon('undo', 'sm')}Undo</button>
        <button class="btn ghost" id="p-clear" ${n ? '' : 'disabled'}>${icon('trash', 'sm')}Clear</button>
        <button class="btn primary" id="p-save" ${n > 1 ? '' : 'disabled'}>${icon('check', 'sm')}Save</button>
      </div>`);
    const host = $('#plot-sec');
    host.innerHTML = sectionSVG(samples, { w: host.clientWidth || 360, h: 84, label: 'Elevation section of the plotted route' });
    $('#snap').onclick = () => { this.snap = !this.snap; $('#snap').setAttribute('aria-checked', String(this.snap)); };
    $('#p-undo').onclick = () => { this.pts.pop(); this.render(); };
    $('#p-clear').onclick = () => { this.pts = []; this.render(); };
    $('#p-save').onclick = () => this.save(samples, st);
  },
  save(samples, st) {
    // Never reuse a number after deletion, or a delete could target the wrong route.
    const n = ++this.seq;
    App.routes.push({ id: 'r' + n, name: `Route ${n}`, samples, line: this.line(), stats: st, date: 'Today' });
    App.toast(`Route ${n} saved · ${st.dist.toFixed(1)} km. Find it in Guide.`);
    this.exit();
  },
};
