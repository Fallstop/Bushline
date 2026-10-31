// Follow tab: choose a section, then a focused navigation view driven by a simulated walk.
const SPEEDS = [10, 60, 300];
const FIX_S = [5, 15, 60];

const Follow = {
  pick: { a: 'luxmore', b: 'iris' },
  fix: 1,
  init() { this.renderSetup(); },
  show() { if (!App.follow) this.renderSetup(); },
  setup(a, b) {
    if (App.follow) this.end(true);
    this.pick = { a, b };
    this.renderSetup();
  },
  renderSetup() {
    const A = Track.stop(this.pick.a), B = this.pick.b && Track.stop(this.pick.b);
    const v = $('#v-follow'), prevScroll = $('.scroll', v) ? $('.scroll', v).scrollTop : 0;
    const rows = STOPS.map((s, i) => {
      const inR = B && s.km >= A.km && s.km <= B.km, end = s.id === A.id ? 'start' : B && s.id === B.id ? 'end' : '';
      return `<button class="rung ${inR ? 'in' : ''} ${end}" data-i="${i}" aria-pressed="${!!end}">
        <span class="rung-dot ${s.kind}"></span><span class="rung-name">${s.name}</span>
        <span class="cat">${end ? `<b>${end === 'start' ? 'Start' : 'End'}</b> · ` : ''}km ${s.km} · ${fmt.m(s.e)}</span></button>`;
    }).join('');
    const st = B ? Track.stats(A.km, B.km) : null;
    v.innerHTML = `<div class="view-head"><div class="eyebrow">Follow a section</div><h1 class="title">Choose where to walk</h1>
        <p class="hint">Tap a start, then an end. Following uses the section, not the whole track.</p></div>
      <div class="scroll"><div class="pad">
        <div class="ladder" role="group" aria-label="Kepler Track stops">${rows}</div>
        ${st ? `<div class="card summary"><div class="eyebrow">${A.name} → ${B.name}</div>
          <div class="sec-wrap" id="f-sec"></div>
          <div class="readout"><div><b>${st.dist.toFixed(1)}</b><span>km</span></div><div><b>${Math.round(st.up)}</b><span>m up</span></div>
          <div><b>${Math.round(st.down)}</b><span>m down</span></div><div><b>${fmt.hrs(st.hours)}</b><span>est.</span></div></div>
          <p class="plate-note"><span class="serif">${st.above.toFixed(1)} km above the bushline.</span> ${st.above > 2 ? 'Check the forecast for the tops.' : 'Mostly sheltered by forest.'}</p></div>` : ''}
        <h3 class="h3">Position fixes</h3>
        <div class="seg" role="group" aria-label="Fix interval">${FIX_S.map((s, i) => `<button data-fix="${i}" aria-pressed="${i === this.fix}">Every ${s} s</button>`).join('')}</div>
        <p class="hint">Longer intervals switch the GPS on less often. Savings are not measured in this concept.</p>
        <button class="btn marker block" id="f-start" ${st ? '' : 'disabled'}>${icon('follow', 'sm')}Start following</button>
        <p class="caveat">Simulated walk and position. This prototype does not read your device's GPS or compass.</p>
      </div></div>`;
    $('.scroll', v).scrollTop = prevScroll;
    if (st) { const h = $('#f-sec'); h.innerHTML = sectionSVG(Track.slice(A.km, B.km), { w: h.clientWidth || 330, h: 96, tags: stopTags(A.km, B.km, false) }); }
    $$('.rung', v).forEach(b => (b.onclick = () => {
      const s = STOPS[b.dataset.i];
      if (!this.pick.b && s.km > Track.stop(this.pick.a).km) this.pick.b = s.id;
      else this.pick = { a: s.id === 'gates2' ? 'gates' : s.id, b: null };
      this.renderSetup();
      const again = $(`.rung[data-i="${b.dataset.i}"]`);
      if (again) again.focus({ preventScroll: true });
    }));
    $$('[data-fix]', v).forEach(b => (b.onclick = () => { this.fix = +b.dataset.fix; this.renderSetup(); }));
    $('#f-start', v).onclick = () => this.start();
  },
  start() {
    const A = Track.stop(this.pick.a), B = Track.stop(this.pick.b);
    const p = Track.at(A.km);
    App.follow = { a: A.km, b: B.km, A, B, km: A.km, shownKm: A.km, heading: p.heading, playing: true, speed: 1,
      acc: 5, compass: 'low', orient: 'heading', drift: 0, lastFix: 0, simT: 0 };
    App.setLive(true);
    Explore.highlight(A.km, B.km);
    this.renderActive();
    this.loop();
  },
  renderActive() {
    const f = App.follow, v = $('#v-follow');
    v.innerHTML = `<div class="nav-head"><div><div class="eyebrow">Following</div><div class="nav-title">${f.A.name} → ${f.B.name}</div></div>
        <button class="btn ghost" id="n-end">${icon('stop', 'sm')}End</button></div>
      <div class="scroll"><div class="pad nav">
        <div class="lens-wrap"><div class="lens" id="lens">
          <svg class="map lens-map" id="lens-map" data-layer="topo" viewBox="0 0 64 64" aria-hidden="true"><g id="lens-rot">
            <use href="#img-topo"/><use href="#g-cminor" class="m-cminor"/><use href="#g-cindex" class="m-cindex"/>
            <use href="#g-shore" class="m-shore"/><use href="#g-rivers" class="m-rivers"/><use href="#g-bushline" class="m-bushline"/>
            <use href="#g-track" class="m-track-case"/><use href="#g-track" class="m-track" style="opacity:.4"/>
            <path d="${Track.pathD(f.a, f.b)}" class="sec-hi"/><g id="lens-marks"></g></g>
            <g id="lens-me"><circle r="0" class="me-acc" id="lens-acc"/><path d="M0 -3.4L2.1 1.8L0 .8L-2.1 1.8Z" class="lens-arrow"/></g></svg>
          <svg class="bezel" viewBox="-100 -100 200 200" aria-hidden="true"><g id="bezel-rot">${bezel()}</g>
            <g id="bezel-target"><path d="M0 -97L6 -86H-6Z" class="bz-target"/></g><path d="M0 -100L7 -88H-7Z" class="bz-lubber"/></svg>
          <div class="calib" id="calib" hidden><svg viewBox="-60 -30 120 60"><path d="M0 0C20 -28 50 -28 50 0S20 28 0 0S-50 -28 -50 0S-20 28 0 0" class="calib-path"/></svg>
            <span>Move the phone in a figure 8</span></div></div>
          <div class="heading-row"><b id="n-heading" aria-live="off">—</b>
            <button class="pill-btn" id="n-orient">${icon('compass', 'sm')}<span id="n-orient-t">Heading up</span></button></div></div>
        <div class="alert" id="n-alert" role="status"></div>
        <div class="stats">
          <div><span>Elevation</span><b id="n-ele">—</b><em id="n-ele-sub"></em></div>
          <button id="n-acc" aria-label="Accuracy, open satellite status"><span>Accuracy ${icon('chev', 'sm')}</span><b id="n-acc-v">—</b><em id="n-acc-sub"></em></button>
          <div><span>Next stop</span><b id="n-next">—</b><em id="n-next-sub"></em></div>
          <div><span>Section left</span><b id="n-left">—</b><em id="n-left-sub"></em></div>
        </div>
        <div class="sec-wrap" id="n-sec"></div>
        <div class="controls">
          <button class="btn primary" id="n-play">${icon('pause', 'sm')}Pause walk</button>
          <button class="btn ghost" id="n-speed" aria-label="Simulation speed">${SPEEDS[f.speed]}×</button>
          <button class="btn ghost" id="n-cal">Calibrate</button>
          <button class="btn ghost" id="n-drift">Drift</button>
        </div>
        <p class="caveat">Simulated walk at ${SPEEDS[f.speed]}× · fixes every ${FIX_S[this.fix]} s of walk time.</p>
      </div></div>`;
    const marks = $('#lens-marks');
    STOPS.forEach(s => { marks.insertAdjacentHTML('beforeend', `<g transform="translate(${s.x} ${s.y}) scale(.24)">${GLYPHS[s.kind] || ''}</g>`); });
    $('#n-end').onclick = () => this.end();
    $('#n-play').onclick = () => { f.playing = !f.playing; this.syncControls(); if (f.playing) this.loop(); };
    $('#n-speed').onclick = () => { f.speed = (f.speed + 1) % SPEEDS.length; this.syncControls(); };
    $('#n-orient').onclick = () => { f.orient = f.orient === 'heading' ? 'north' : 'heading'; this.paint(); };
    $('#n-acc').onclick = () => Gnss.open();
    $('#n-cal').onclick = () => this.calibrate();
    $('#n-drift').onclick = () => { f.drift = f.drift ? 0 : 2.8; this.syncControls(); this.paint(); };
    this.syncControls();
    this.paint();
  },
  syncControls() {
    const f = App.follow;
    $('#n-play').innerHTML = f.playing ? `${icon('pause', 'sm')}Pause walk` : `${icon('play', 'sm')}Resume walk`;
    $('#n-speed').textContent = SPEEDS[f.speed] + '×';
    $('#n-drift').textContent = f.drift ? 'Rejoin' : 'Drift';
    $('#n-drift').setAttribute('aria-label', f.drift ? 'Simulate rejoining the track' : 'Simulate drifting off the track');
    $('.nav .caveat').textContent = `Simulated walk at ${SPEEDS[f.speed]}× · fixes every ${FIX_S[this.fix]} s of walk time.`;
  },
  loop() {
    const f = App.follow;
    clearTimeout(this.timer);
    if (!f || !f.playing) return;
    const dt = 0.2 * SPEEDS[f.speed];
    f.simT += dt;
    f.km = Math.min(f.b, f.km + (dt / 3600) * 3.8);
    if (f.simT - f.lastFix >= FIX_S[this.fix] || f.km >= f.b) {
      f.lastFix = f.simT;
      f.shownKm = f.km;
      f.acc = Math.max(3, Math.min(11, f.acc + (Math.random() - 0.5) * 2 + (this.fix === 2 ? 0.6 : 0)));
    }
    const target = Track.at(f.shownKm).heading + Math.sin(f.simT / 40) * 6;
    f.heading = (f.heading + (((target - f.heading + 540) % 360) - 180) * 0.25 + 360) % 360;
    this.paint();
    if (f.km >= f.b) return this.arrive();
    this.timer = setTimeout(() => this.loop(), 200);
  },
  paint() {
    const f = App.follow;
    if (!f || !$('#lens-map')) return;
    const p = Track.at(f.shownKm), up = f.orient === 'heading';
    const nx = Math.cos((p.heading * Math.PI) / 180), ny = Math.sin((p.heading * Math.PI) / 180);
    const x = p.x + nx * f.drift, y = p.y + ny * f.drift;
    $('#lens-map').setAttribute('viewBox', `${x - 32} ${y - 32} 64 64`);
    $('#lens-rot').setAttribute('transform', up ? `rotate(${-f.heading} ${x} ${y})` : '');
    $('#lens-me').setAttribute('transform', `translate(${x} ${y}) rotate(${up ? 0 : f.heading})`);
    $('#lens-acc').setAttribute('r', (f.acc / UNIT_M + 1.2).toFixed(2));
    $('#bezel-rot').setAttribute('transform', up ? `rotate(${-f.heading})` : '');
    const next = Track.nextStop(f.shownKm) || f.B, toNext = Math.max(0, next.km - f.shownKm);
    const brg = (Math.atan2(next.x - x, -(next.y - y)) * 180) / Math.PI;
    $('#bezel-target').setAttribute('transform', `rotate(${up ? brg - f.heading : brg})`);
    $('#n-heading').textContent = fmt.bearing(f.heading);
    $('#n-orient-t').textContent = up ? 'Heading up' : 'North up';
    $('#n-ele').textContent = fmt.m(p.e + (f.drift ? -12 : 0));
    const ahead = Track.slice(f.shownKm, f.b), climb = ahead.length ? Math.max(...ahead.map(q => q.e)) - p.e : 0;
    $('#n-ele-sub').textContent = climb > 20 ? `${Math.round(climb)} m still to climb` : 'Downhill from here';
    $('#n-acc-v').textContent = `±${Math.round(f.acc)} m`;
    $('#n-acc-sub').textContent = `Compass ${f.compass} · ${Gnss.used()} sats`;
    $('#n-next').textContent = `${toNext.toFixed(1)} km`;
    $('#n-next-sub').textContent = `${next.name} · ${fmt.bearing((brg + 360) % 360)}`;
    const left = Track.stats(f.shownKm, f.b);
    $('#n-left').textContent = `${(f.b - f.shownKm).toFixed(1)} km`;
    $('#n-left-sub').textContent = `~${fmt.hrs(left.hours)} at track pace`;
    this.alert(p, f);
    const host = $('#n-sec');
    host.innerHTML = sectionSVG(Track.slice(f.a, f.b), { w: host.clientWidth || 330, h: 92, tags: stopTags(f.a, f.b, false), pos: f.shownKm, done: f.shownKm,
      label: `Section progress, km ${f.shownKm.toFixed(1)}` });
    Explore.showMe({ x, y }, f.heading);
  },
  alert(p, f) {
    const a = $('#n-alert');
    if (f.arrived) { if (!a.classList.contains('arrived')) this.showArrival(f); return; }
    if (f.drift) {
      const back = (Track.at(f.shownKm).heading + 270) % 360;
      a.className = 'alert warn';
      a.innerHTML = `<b>Off track by about ${Math.round(f.drift * UNIT_M)} m.</b> The track bears ${fmt.bearing(back)}.`;
      return;
    }
    const ahead = Track.slice(f.shownKm, f.b);
    const run = ahead.findIndex(q => q.above !== p.above);
    const runKm = (run < 0 ? f.b : ahead[run].km) - f.shownKm;
    a.className = 'alert ' + (p.above ? 'tops' : 'forest');
    a.innerHTML = p.above ? `<b>Above the bushline</b> for the next ${runKm.toFixed(1)} km. Exposed to wind; little shelter.`
      : `<b>In forest</b> for the next ${runKm.toFixed(1)} km${run < 0 ? ', to the end of the section' : ', then open tops'}.`;
  },
  calibrate() {
    const f = App.follow;
    clearTimeout(this.calTimer);
    $('#calib').hidden = false;
    this.calTimer = setTimeout(() => {
      if (App.follow !== f) return;
      $('#calib').hidden = true;
      f.compass = 'high';
      App.toast('Compass calibrated (simulated)', 'compass');
      this.paint();
    }, 2400);
  },
  arrive() {
    const f = App.follow;
    f.playing = false;
    f.arrived = true;
    this.syncControls();
    this.showArrival(f);
  },
  showArrival(f) {
    const next = DAYS.find(d => d.from === f.B.id);
    $('#n-alert').className = 'alert arrived';
    $('#n-alert').innerHTML = `<b>Arrived at ${f.B.name}.</b>
      <span class="btn-row">${HUTS[f.B.id] ? '<button class="btn ghost" id="n-hut">Hut entry</button>' : ''}
      ${next ? '<button class="btn primary" id="n-next-sec">Next section</button>' : ''}</span>`;
    if ($('#n-hut')) $('#n-hut').onclick = () => Guide.openStop(f.B.id);
    if ($('#n-next-sec')) $('#n-next-sec').onclick = () => { this.end(true); this.pick = { a: next.from, b: next.to }; this.start(); };
  },
  end(silent) {
    clearTimeout(this.timer);
    clearTimeout(this.calTimer);
    const f = App.follow;
    App.follow = null;
    App.setLive(false);
    Explore.highlight(null);
    if (Explore.me) { Explore.M.unmark(Explore.me); Explore.me = null; }
    if (!silent && f) App.toast(`Stopped following · ${(f.shownKm - f.a).toFixed(1)} km walked`, 'stop');
    this.renderSetup();
  },
};

function bezel() {
  let s = '<circle r="96" class="bz-ring"/>';
  for (let d = 0; d < 360; d += 10) {
    const r = d % 30 ? 90 : 86, a = (d * Math.PI) / 180;
    s += `<line x1="${(Math.sin(a) * r).toFixed(1)}" y1="${(-Math.cos(a) * r).toFixed(1)}" x2="${(Math.sin(a) * 95).toFixed(1)}" y2="${(-Math.cos(a) * 95).toFixed(1)}" class="bz-tick"/>`;
  }
  ['N', 'E', 'S', 'W'].forEach((t, i) => {
    s += `<text transform="rotate(${i * 90}) translate(0 -73)" class="bz-card ${t === 'N' ? 'n' : ''}" text-anchor="middle" dominant-baseline="middle">${t}</text>`;
  });
  return s;
}
