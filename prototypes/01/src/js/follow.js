'use strict';
// Follow a section: simulated walker, compass dial, live stats and position on the profile.
(() => {
  const D = BL.data, M = BL.map;
  const fl = { hikeId: 'tnc', a: 0, b: 0, idx: 0, playing: true, headingUp: true, saver: false, panned: false, timer: 0, t: 0, pf: null };
  const h = () => D.hike(fl.hikeId);

  function dial() {
    let ticks = '';
    for (let d = 0; d < 360; d += 10) {
      const major = d % 30 === 0, r0 = major ? 34 : 37;
      ticks += `<path d="M0 ${-r0}V-42" transform="rotate(${d})" class="${major ? 'tk-m' : 'tk'}"/>`;
    }
    const cards = [['N', 0], ['E', 90], ['S', 180], ['W', 270]].map(([c, d]) =>
      `<text transform="rotate(${d}) translate(0 -27.5) rotate(${-d})" class="${c === 'N' ? 'card-n' : 'card'}" text-anchor="middle" dy="4">${c}</text>`).join('');
    return `<svg class="dial" viewBox="-48 -48 96 96" width="96" height="96" aria-hidden="true">
      <circle r="46" class="dial-bg"/><g class="rose">${ticks}${cards}</g><circle r="21" class="dial-in"/><path class="lubber" d="M0 -47L5 -38H-5Z"/></svg>`;
  }
  const secOf = () => BL.sections(h()).find((s) => s.a === fl.a && s.b === fl.b);

  BL.views.follow = {
    tab: 'hikes', nav: false, sheet: 'peek', label: 'Following section', handle: true,
    enter(p) {
      Object.assign(fl, { hikeId: p.id, a: p.a, b: p.b, idx: p.a, playing: true, panned: false, t: 0, arrived: false });
      if (M.state.is3d) { M.set3D(false); BL.$('#mapwrap').classList.remove('sky'); }
      M.setMark('scrub', null);
      M.setMark('pin', null);
      start();
    },
    top() {
      const s = secOf();
      return `<div class="inst">
        <div class="inst-row"><button class="iconbtn flat" data-act="followEnd" aria-label="End following"><i data-icon="close"></i></button>
          <div class="inst-sec"><span class="eyebrow">Following${s ? ' · ' + (h().kind === 'great' ? 'Day ' : 'Leg ') + (s.k + 1) : ''}</span><b>${s ? `${s.from} → ${s.to}` : h().name}</b></div></div>
        <div class="inst-grid"><div class="dial-wrap" role="img" data-f="dial" aria-label="Heading">${dial()}<span class="dial-v"><b data-f="hdg">000°</b><small data-f="card">N</small></span></div>
          <dl class="inst-stats">
            <div><dt>Elevation</dt><dd><span data-f="elev">0</span><small> m</small></dd></div>
            <div><dt>Accuracy</dt><dd><span data-f="acc">±0</span><small> m</small></dd></div>
            <div><dt>To ${BL.esc(s ? s.to : 'end')}</dt><dd><span data-f="togo">0</span><small> km</small></dd></div>
            <div><dt>Climb left</dt><dd><span data-f="climb">0</span><small> m</small></dd></div>
          </dl></div></div>`;
    },
    body() {
      if (fl.idx >= fl.b) {
        const secs = BL.sections(h()), next = secs.find((s) => s.a === fl.b);
        return `<div class="done"><span class="done-ic"><i data-icon="flag"></i></span><h2 class="title">Section complete</h2>
          <p class="lead">You reached ${BL.esc(secOf()?.to || 'the end')} in this simulation.</p>
          <div class="actions">${next ? `<button class="btn btn-route" data-act="follow" data-id="${fl.hikeId}" data-a="${next.a}" data-b="${next.b}"><i data-icon="nav"></i>Follow ${BL.esc(next.to)}</button>` : ''}
          <button class="btn" data-act="followEnd">End following</button></div></div>`;
      }
      return `<div class="pf-host" id="pf-follow"></div>
        <p class="eta" data-f="eta"></p>
        <div class="fctl">
          <button class="fbtn" data-act="followPlay" aria-pressed="${!fl.playing}"><i data-icon="${fl.playing ? 'pause' : 'play'}"></i><span>${fl.playing ? 'Pause walk' : 'Resume walk'}</span></button>
          <button class="fbtn" data-act="followOrient" aria-pressed="${fl.headingUp}"><i data-icon="${fl.headingUp ? 'nav' : 'north'}"></i><span>${fl.headingUp ? 'Heading up' : 'North up'}</span></button>
          <button class="fbtn" data-act="followSaver" aria-pressed="${fl.saver}"><i data-icon="leaf"></i><span>${fl.saver ? 'Saver on' : 'Saver off'}</span></button>
        </div>`;
    },
    mount() {
      const host = BL.$('#pf-follow');
      // Profile is cropped to the section so the climb ahead is legible.
      const line = h().line, d0 = line[fl.a].d, sub = line.slice(fl.a, fl.b + 1).map((p) => ({ ...p, d: p.d - d0 }));
      const prof = host ? BL.profile(host, sub, { height: 108, label: 'Section elevation profile with your simulated position' }) : null;
      fl.pf = prof && { setYou: (k) => prof.setYou(k - fl.a) };
      step(0);
    },
    leave() {
      clearInterval(fl.timer);
      M.setMark('you', null);
      BL.$('.recentre').hidden = true;
      M.flyTo({ rot: 0 }, 0);
    },
    tap(x, y, poi) { if (poi) BL.toast(D.POIS[poi].name); },
  };

  function start() {
    clearInterval(fl.timer);
    // Saver mode models a slower fix rate: fewer, larger jumps.
    fl.timer = setInterval(() => fl.playing && step(fl.saver ? 6 : 1), fl.saver ? 1500 : 250);
  }
  function step(n) {
    const line = h().line;
    fl.idx = Math.min(fl.b, fl.idx + n);
    fl.t += 1;
    const k = Math.round(fl.idx), p = line[k];
    const k0 = Math.max(fl.a, k - 5), k1 = Math.min(fl.b, k + 5);
    const course = ((Math.atan2(line[k1].x - line[k0].x, -(line[k1].y - line[k0].y)) * 180) / Math.PI + 360) % 360;
    const heading = (course + Math.sin(fl.t / 7) * 9 + 360) % 360;
    const acc = 3 + BL.noise(fl.t / 9, 3) * 5 + (fl.saver ? 3 : 0);
    const s = D.stats(line, k, fl.b);
    M.setMark('you', { x: p.x, y: p.y, brg: heading, acc }, 'you');
    M.showRoute(line, { section: true, a: fl.a, b: fl.b, walked: k });
    if (!fl.panned) M.flyTo({ cx: p.x, cy: p.y, s: Math.max(4, Math.min(M.view.s, 7)), rot: fl.headingUp ? course : 0 }, n ? (fl.saver ? 500 : 240) : 600);
    const set = (f, v) => BL.$$(`[data-f="${f}"]`).forEach((el) => (el.textContent = v));
    set('hdg', String(Math.round(heading)).padStart(3, '0') + '°');
    set('card', BL.compass(heading));
    set('elev', BL.fmtInt(p.e + Math.sin(fl.t / 5) * 2));
    set('acc', '±' + Math.round(acc));
    set('togo', (s.dist / 1000).toFixed(1));
    set('climb', '▲ ' + BL.fmtInt(s.up));
    set('eta', `≈ ${BL.fmtDur(s.mins)} to ${secOf()?.to || 'the end'} · km ${((p.d - line[fl.a].d) / 1000).toFixed(1)} of ${((line[fl.b].d - line[fl.a].d) / 1000).toFixed(1)} · ${fl.saver ? 'fix every 15 s' : 'fix every 1 s'}`);
    const rose = BL.$('.rose');
    if (rose) rose.setAttribute('transform', `rotate(${-heading})`);
    const dl = BL.$('[data-f="dial"]');
    if (dl) dl.setAttribute('aria-label', `Heading ${Math.round(heading)} degrees ${BL.compass(heading)}`);
    if (fl.pf) fl.pf.setYou(k);
    BL.sim = { x: p.x, y: p.y, acc };
    if (fl.idx >= fl.b && !fl.arrived) {
      fl.arrived = true;
      clearInterval(fl.timer);
      BL.toast(`Arrived · ${secOf()?.to || 'end of route'}`);
      BL.refresh();
    }
  }

  Object.assign(BL.act, {
    follow: (el) => BL.go('follow', { id: el.dataset.id, a: +el.dataset.a, b: +el.dataset.b }),
    followEnd: () => BL.go('hike', { id: fl.hikeId, sec: secOf()?.k ?? null }),
    followPlay: () => { fl.playing = !fl.playing; BL.refresh(); BL.announce(fl.playing ? 'Walk resumed' : 'Walk paused'); },
    followOrient: () => { fl.headingUp = !fl.headingUp; fl.panned = false; BL.$('.recentre').hidden = true; BL.refresh(); },
    followSaver: () => {
      fl.saver = !fl.saver;
      start();
      BL.refresh();
      BL.toast(fl.saver ? 'Saver on · fewer fixes, map updates less often' : 'Saver off · fix every second');
    },
    recentre: () => { fl.panned = false; BL.$('.recentre').hidden = true; step(0); },
  });
  BL.followPanned = () => {
    if (BL.st.view !== 'follow') return;
    fl.panned = true;
    BL.$('.recentre').hidden = false;
  };
})();
