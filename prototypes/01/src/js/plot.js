'use strict';
// Quick route plotting: tap to add points, optionally snapping along existing tracks.
(() => {
  const D = BL.data, M = BL.map, T = BL.terrain;
  const pl = { pts: [], snap: true, line: null, n: 1 };

  function snapPoint(x, y) {
    if (!pl.snap) return { x, y, snap: null };
    let best = null, bd = 16 / M.view.s;
    for (const h of D.HIKES) {
      if (!h.onSheet || h.kind === 'mine') continue;
      h.line.forEach((p, k) => {
        const d = Math.hypot(p.x - x, p.y - y);
        if (d < bd) { bd = d; best = { x: p.x, y: p.y, snap: { id: h.id, k } }; }
      });
    }
    return best || { x, y, snap: null };
  }
  function build() {
    if (pl.pts.length < 2) return (pl.line = null);
    const xy = [[pl.pts[0].x, pl.pts[0].y]];
    for (let i = 1; i < pl.pts.length; i++) {
      const a = pl.pts[i - 1], b = pl.pts[i];
      if (a.snap && b.snap && a.snap.id === b.snap.id) {
        const line = D.hike(a.snap.id).line, dir = b.snap.k >= a.snap.k ? 1 : -1;
        for (let k = a.snap.k + dir; k !== b.snap.k + dir; k += dir) xy.push([line[k].x, line[k].y]);
      } else {
        const n = Math.max(1, Math.ceil(Math.hypot(b.x - a.x, b.y - a.y)));
        for (let s = 1; s <= n; s++) xy.push([a.x + ((b.x - a.x) * s) / n, a.y + ((b.y - a.y) * s) / n]);
      }
    }
    pl.line = D.measure(xy);
  }
  function draw() {
    const g = BL.$('#m-plot');
    if (!g) return;
    if (BL.st.view !== 'plot') return void (g.innerHTML = '');
    const path = pl.line ? M.poly(pl.line.map((p) => [p.x, p.y])) : '';
    g.innerHTML = (path ? `<path class="rt-case" d="${path}"/><path class="plot-line" d="${path}"/>` : '') +
      pl.pts.map((p, k) => `<g class="lbl plot-pt${p.snap ? ' snapped' : ''}" data-x="${p.x}" data-y="${p.y}" data-ang="0"><circle r="12"/><text y="4.5" text-anchor="middle">${k + 1}</text></g>`).join('');
    M.apply();
  }

  BL.views.plot = {
    tab: 'explore', nav: false, sheet: 'peek', label: 'Plot a route',
    enter(p) {
      pl.pts = p.x != null ? [snapPoint(+p.x, +p.y)] : [];
      build();
      M.showRoute(null);
      M.setMark('pin', null);
      M.setMark('scrub', null);
      if (M.state.is3d) { M.set3D(false); BL.$('#mapwrap').classList.remove('sky'); }
    },
    top: () => `<button class="iconbtn flat" data-act="plotCancel" aria-label="Cancel plotting"><i data-icon="close"></i></button>
      <div class="top-title"><span class="eyebrow">Plot a route</span><b>Tap the map to add points</b></div>`,
    body() {
      const s = pl.line ? D.stats(pl.line) : null;
      return `<div class="plot-stats"><div><b>${pl.pts.length}</b><small>points</small></div><div><b>${s ? (s.dist / 1000).toFixed(1) : '0.0'}</b><small>km</small></div>
          <div><b>${s ? BL.fmtInt(s.up) : 0}</b><small>m ascent</small></div><div><b>${s ? BL.fmtDur(s.mins) : '–'}</b><small>walking</small></div></div>
        ${pl.line ? '<div class="pf-host" id="pf-plot"></div>' : `<p class="note"><i data-icon="info"></i>${pl.pts.length ? 'Add another point to draw the route.' : 'Tap near a track to follow it, or anywhere to draw a straight leg.'}</p>`}
        <button class="toggle" data-act="plotSnap" role="switch" aria-checked="${pl.snap}"><span><b>Follow tracks</b><small>Points near a track snap to it</small></span><i class="sw"></i></button>
        <div class="actions plot-actions">
          <button class="btn" data-act="plotUndo" ${pl.pts.length ? '' : 'disabled'}><i data-icon="undo"></i>Undo</button>
          <button class="btn btn-quiet" data-act="plotClear" ${pl.pts.length ? '' : 'disabled'}>Clear</button>
          <button class="btn btn-ink" data-act="plotSave" ${pl.line ? '' : 'disabled'}><i data-icon="check"></i>Save route</button></div>`;
    },
    mount() {
      const host = BL.$('#pf-plot');
      if (host) BL.profile(host, pl.line, { height: 96, label: 'Planned route elevation profile', onScrub: (k) => M.setMark('scrub', pl.line[k]) });
      draw();
    },
    leave() { setTimeout(draw, 0); M.setMark('scrub', null); },
    tap(x, y) {
      if (x < 0 || y < 0 || x > T.W || y > T.H) return;
      pl.pts.push(snapPoint(x, y));
      build();
      BL.refresh();
      BL.announce(`Point ${pl.pts.length} added`);
    },
  };

  Object.assign(BL.act, {
    startPlot: () => BL.go('plot'),
    plotFrom: (el) => BL.go('plot', { x: el.dataset.x, y: el.dataset.y }),
    plotCancel: () => BL.go('explore'),
    plotSnap: (el) => { pl.snap = !pl.snap; el.setAttribute('aria-checked', String(pl.snap)); },
    plotUndo: () => { pl.pts.pop(); build(); BL.refresh(); },
    plotClear: () => { pl.pts = []; build(); BL.refresh(); },
    plotSave: () => {
      const line = pl.line, s = D.stats(line), id = 'mine-' + pl.n;
      D.HIKES.push({ id, name: `My route ${pl.n++}`, kind: 'mine', region: 'Tongariro sample map', days: BL.fmtDur(s.mins),
        line, onSheet: true, stops: [], stopIdx: [0, line.length - 1], stopLabels: ['Start', 'Finish'], stats: s,
        blurb: 'Plotted on this device. Check the terrain and conditions before relying on a planned line.' });
      pl.pts = [];
      pl.line = null;
      BL.go('hike', { id });
      BL.toast('Route saved to My routes');
    },
    deleteRoute: (el) => {
      const k = D.HIKES.findIndex((h) => h.id === el.dataset.id), [h] = D.HIKES.splice(k, 1);
      BL.go('hikes', { filter: 'mine' });
      BL.toast(`Deleted ${h.name}`, 'Undo', () => { D.HIKES.splice(k, 0, h); BL.go('hike', { id: h.id }); });
    },
  });
})();
