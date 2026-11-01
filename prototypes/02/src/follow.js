// Follow mode: simulated walk along a section with live compass, fixes and profile progress.
window.BL = window.BL || {};
BL.follow = (() => {
  const G = BL.geo, V = BL.view, M = BL.map, A = BL.app, S = BL.state, T = BL.terrain;
  const $ = (id) => document.getElementById(id);
  let F = null, timer = 0;

  function idxAt(d) {
    const pts = F.route.pts;
    let i = F.a;
    while (i < F.b && pts[i + 1].d <= d) i++;
    return i;
  }
  function next() {
    const i = idxAt(F.d), poi = F.route.pois.find((p) => p.i > i && p.i <= F.b);
    return poi ? { i: poi.i, name: poi.poi.name } : { i: F.b, name: 'Section end' };
  }

  function start(route, [a, b]) {
    if (S.mode === 'plot') BL.explore.endPlot(false);
    F = { route, a, b, d: route.pts[a].d, clock: 9 * 60 + 12, startClock: 9 * 60 + 12, playing: true, speed: 30,
      fixEvery: 5, sinceFix: 99, fix: null, off: 0, heading: 0, done: false };
    S.northUp = false;
    const o = document.querySelector('[data-act=orient]');
    o.setAttribute('aria-pressed', 'true'); o.setAttribute('aria-label', 'Heading up. Switch to north up.');
    A.mode('follow');
    document.querySelectorAll('.sheet > .panel').forEach((p) => { p.hidden = p.id !== 'panel-follow'; });
    A.setSheet('peek');
    M.cells(null);
    if (V.state.tilt) V.set({ tilt: 0 });
    takeFix();
    V.set({ cx: F.fix.x, cy: F.fix.y, s: 1.9, rot: F.heading });
    render();
    clearInterval(timer);
    timer = setInterval(tick, 100);
    A.toast('Following · simulated walk at 30×');
  }

  function takeFix() {
    const pts = F.route.pts, i = idxAt(F.d), p = pts[i], q = pts[Math.min(F.b, i + 6)];
    const along = q === p ? G.bearing(pts[Math.max(F.a, i - 6)], p) : G.bearing(p, q);
    const n = ((Math.random() - 0.5) * 6) / G.MPU, rad = ((along + 90) * Math.PI) / 180;
    const off = F.off / G.MPU;
    F.fix = { x: p.x + Math.sin(rad) * off + n, y: p.y - Math.cos(rad) * off + n * 0.6, acc: Math.round(3 + Math.random() * 4),
      e: T.elev(p.x, p.y) + (Math.random() - 0.5) * 6, i, along };
    F.sinceFix = 0;
  }

  function tick() {
    if (!F) return;
    const dt = 0.1 * F.speed;
    if (F.playing && !F.done) {
      const pts = F.route.pts, i = idxAt(F.d), j = Math.min(F.b, i + 1);
      const slope = (pts[j].e - pts[i].e) / Math.max(1, pts[j].d - pts[i].d);
      F.d = Math.min(pts[F.b].d, F.d + (G.tobler(slope) / 3.6) * dt);
      F.clock += dt / 60;
      F.sinceFix += dt;
      if (F.off > 0 && F.rejoin) F.off = Math.max(0, F.off - 1.2 * dt);
      if (F.sinceFix >= F.fixEvery) {
        takeFix();
        V.set({ cx: F.fix.x, cy: F.fix.y });
        if (F.off === 0 && F.rejoin) { F.rejoin = false; $('banner').hidden = true; A.toast('Back on route'); render(); }
        if (F.d >= pts[F.b].d - 0.5) F.done = true;
        update();
      } else live();
    }
    // Compass is continuous between fixes; the position only moves on each fix.
    const sway = Math.sin(performance.now() / 900) * 4 + Math.sin(performance.now() / 260) * 1.2;
    F.heading = (F.fix.along + sway + 360) % 360;
    A.setHeading(F.heading);
    M.puck({ x: F.fix.x, y: F.fix.y, acc: F.fix.acc, heading: F.heading });
  }

  function live() {
    const el = $('fClock');
    if (el) el.textContent = G.fmt.clock(F.clock);
    const nf = $('fNextFix');
    if (nf) nf.textContent = F.playing ? `Next fix in ${Math.max(0, Math.ceil(F.fixEvery - F.sinceFix))} s` : 'Paused';
  }

  function parts() {
    const r = F.route, pts = r.pts, i = F.fix.i, nx = next();
    const toNext = G.stats(pts, i, Math.max(i, nx.i)), rest = G.stats(pts, i, Math.max(i, F.b));
    const brg = G.bearing(F.fix, pts[nx.i]);
    A.setBug(brg);
    $('gnssAcc').textContent = `±${F.fix.acc} m`;
    return {
      next: `<span><span class="eyebrow">Next · ${G.esc(nx.name)}</span>
        <span class="f-big">${G.fmt.km(toNext.dist)}<small>↑ ${G.fmt.m(toNext.up)} · ${G.fmt.deg(brg)} ${G.cardinal(brg)}</small></span></span>
        <span class="f-eta"><span class="eyebrow">Arrive</span><b>${G.fmt.clock(F.clock + rest.hours * 60)}</b><small>${G.fmt.kmShort(rest.dist)} km left</small></span>`,
      grid: `<div><small>Elevation</small><b>${G.fmt.num(F.fix.e)}<i>m</i></b><em>GNSS ±${F.fix.acc + 3} m</em></div>
        <div><small>Accuracy</small><b>±${F.fix.acc}<i>m</i></b><em id="fNextFix">Next fix in ${F.fixEvery} s</em></div>
        <div><small>To end</small><b>${G.fmt.kmShort(rest.dist)}<i>km</i></b><em>↑ ${G.fmt.m(rest.up)} left</em></div>
        <div><small>Arrive</small><b>${G.fmt.clock(F.clock + rest.hours * 60)}</b><em>Now <span id="fClock">${G.fmt.clock(F.clock)}</span></em></div>`,
    };
  }
  function update() {
    if (F.done) return render();
    const host = $('fNext');
    if (!host) return render();
    const p = parts();
    host.innerHTML = p.next; $('fGrid').innerHTML = p.grid;
    drawTrack();
  }
  function drawTrack() {
    const i = F.fix.i;
    BL.profile.render($('fStrip'), F.route, { section: [F.a, F.b], pos: i, travelled: i, height: 40, strip: true });
    BL.profile.render($('fPf'), F.route, { section: [F.a, F.b], pos: i, travelled: i, height: 104, labels: true });
    if (Math.abs(i - (F.drawn ?? -99)) > 2) { M.route(F.route, { section: [F.a, F.b], travelled: i }); F.drawn = i; }
  }

  function render() {
    const host = $('panel-follow'), pts = F.route.pts;
    if (F.done) {
      const all = G.stats(pts, F.a, F.b);
      A.setBug(null);
      host.innerHTML = `<div class="done-card"><svg class="ic big"><use href="#i-check"/></svg><p class="eyebrow">Section complete · simulated</p>
        <h2>${G.fmt.km(all.dist)} in ${G.fmt.dur((F.clock - F.startClock) / 60)}</h2>
        <p class="blurb">↑ ${G.fmt.m(all.up)} · ↓ ${G.fmt.m(all.down)} · arrived ${G.fmt.clock(F.clock)}</p>
        <div class="btn-row two"><button class="btn primary" data-act="f-end">Finish</button><button class="btn" data-act="f-restart">Walk it again</button></div></div>`;
      $('simChip').hidden = true;
      return;
    }
    const p = parts();
    host.innerHTML = `
      <div class="sum f-sum"><div class="pf strip" id="fStrip" aria-label="Section progress on the elevation profile"></div>
        <button class="f-row" id="fNext" data-act="sheet" aria-label="Next waypoint and arrival. Show follow controls.">${p.next}</button></div>
      <div class="more">
      <div class="f-grid" id="fGrid">${p.grid}</div>
      <div class="pf" id="fPf"></div>
      <div class="btn-row four">
        <button class="btn sm" data-act="f-speed" aria-label="Simulation speed ${F.speed} times. Change speed.">${F.speed}× sim</button>
        <button class="btn sm" data-act="orient-f" aria-label="${S.northUp ? 'North up. Switch to heading up.' : 'Heading up. Switch to north up.'}">${S.northUp ? 'North-up' : 'Head-up'}</button>
        <button class="btn sm" data-act="f-off" ${F.off ? 'disabled' : ''}>Leave track</button>
        <button class="btn sm danger" data-act="f-end">End</button></div>
      <h3 class="eyebrow sect">Position fixes</h3>
      <div class="chips" role="group" aria-label="Fix interval">${[1, 5, 15].map((s) => `<button class="chip" data-act="f-fix" data-s="${s}" aria-pressed="${F.fixEvery === s}">Every ${s} s</button>`).join('')}</div>
      <p class="fine">Fewer fixes should save battery; this concept does not measure it. The compass stays live between fixes.</p></div>`;
    simChip();
    F.drawn = null;
    drawTrack();
  }

  // On-map chip both labels the walk as simulated and carries its pause control.
  function simChip() {
    const c = $('simChip');
    c.hidden = false;
    c.setAttribute('aria-label', `${F.playing ? 'Pause' : 'Resume'} simulated walk at ${F.speed} times`);
    c.innerHTML = `<svg class="ic"><use href="#i-${F.playing ? 'pause' : 'play'}"/></svg><span>Simulated walk<small>${F.speed}× · ${F.playing ? 'tap to pause' : 'paused'}</small></span>`;
  }

  function end(msg = 'Following ended') {
    clearInterval(timer);
    $('banner').hidden = true; $('simChip').hidden = true;
    const r = F.route;
    F = null;
    A.setBug(null);
    S.northUp = true;
    const o = document.querySelector('[data-act=orient]');
    o.setAttribute('aria-pressed', 'false'); o.setAttribute('aria-label', 'North up. Switch to heading up.');
    V.set({ rot: 0 });
    M.puck(null);
    A.mode('explore');
    $('panel-follow').hidden = true;
    BL.routes.open(r.id);
    A.toast(msg);
  }

  Object.assign(A.actions, {
    'f-play': () => { F.playing = !F.playing; render(); },
    'f-speed': () => { F.speed = { 10: 30, 30: 60, 60: 300, 300: 10 }[F.speed]; render(); },
    'f-fix': (el) => { F.fixEvery = +el.dataset.s; render(); },
    'orient-f': () => { S.northUp = !S.northUp; V.set({ rot: S.northUp ? 0 : F.heading }); render(); },
    'f-off': () => {
      F.off = 110; F.rejoin = false; takeFix(); V.set({ cx: F.fix.x, cy: F.fix.y }); render();
      const back = (F.fix.along + 270) % 360, b = $('banner');
      b.innerHTML = `<span><b>Off route · ${F.off} m</b> right of the track. Head ${G.fmt.deg(back)} to rejoin.</span><button class="btn" data-act="f-rejoin">Rejoin</button>`;
      b.hidden = false;
    },
    'f-rejoin': () => { F.rejoin = true; $('banner').innerHTML = '<span>Heading back to the track…</span>'; },
    'f-end': () => end(F.done ? 'Section complete · simulated walk ended' : 'Following ended'),
    'f-restart': () => { const { route, a, b } = F; start(route, [a, b]); },
  });

  function init() {}
  return { init, start, refresh: () => F && render(), position: () => (F ? F.fix : S.me) };
})();
