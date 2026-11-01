// Elevation profile: single series, hairline grid, selective POI labels, scrub crosshair.
window.BL = window.BL || {};
BL.profile = (() => {
  const G = BL.geo;
  const SYM = { hut: 'M-4 1L0-3 4 1V4H-4Z', peak: 'M0-4L4 3H-4Z', lake: 'M0-3.5A3.5 3.5 0 1 1 0 3.5A3.5 3.5 0 1 1 0-3.5Z' };

  // opts: { section:[a,b], pos:index, travelled:index, height, labels:bool, onScrub(i|null) }
  // Hidden hosts (collapsed plate) render at a fallback width, then redraw once they are laid out.
  const ro = new ResizeObserver((entries) => entries.forEach(({ target }) => {
    const last = target.__pf;
    if (last && target.clientWidth && Math.abs(target.clientWidth - last.W) > 8) render(target, last.route, last.opts);
  }));

  function render(host, route, opts = {}) {
    const W = Math.max(host.clientWidth, opts.strip ? 200 : 280), H = opts.height || 150;
    const padL = opts.strip ? 2 : 40, padR = opts.strip ? 2 : 10, padT = opts.strip ? 4 : opts.labels === false ? 10 : 24, padB = opts.strip ? 4 : 22;
    host.__pf = { W, route, opts };
    ro.observe(host);
    const pts = route.pts, maxD = route.len;
    const lo = opts.strip ? route.minE - 30 : Math.floor((route.minE - 60) / 250) * 250;
    const hi = opts.strip ? route.maxE + 30 : Math.ceil((route.maxE + 40) / 250) * 250;
    const X = (d) => padL + (d / maxD) * (W - padL - padR), Y = (e) => padT + (1 - (e - lo) / (hi - lo)) * (H - padT - padB);
    const line = (a, b) => pts.slice(a, b + 1).map((p, k) => `${k ? 'L' : 'M'}${X(p.d).toFixed(1)} ${Y(p.e).toFixed(1)}`).join('');
    const area = (a, b) => `${line(a, b)}L${X(pts[b].d).toFixed(1)} ${H - padB}L${X(pts[a].d).toFixed(1)} ${H - padB}Z`;
    const yStep = hi - lo > 1000 ? 500 : 250;
    let grid = '';
    for (let e = lo; !opts.strip && e <= hi; e += yStep) {
      grid += `<line x1="${padL}" x2="${W - padR}" y1="${Y(e)}" y2="${Y(e)}" class="pf-grid"/><text x="${padL - 6}" y="${Y(e) + 3.5}" class="pf-ax" text-anchor="end">${G.fmt.num(e)}</text>`;
    }
    const kmStep = maxD > 12000 ? 5000 : maxD > 5000 ? 2000 : 1000;
    for (let d = 0; !opts.strip && d <= maxD; d += kmStep) grid += `<text x="${X(d)}" y="${H - 6}" class="pf-ax" text-anchor="${d ? 'middle' : 'start'}">${d / 1000}${d ? '' : ' km'}</text>`;
    const [a, b] = opts.section || [0, pts.length - 1];
    let marks = `<path d="${area(0, pts.length - 1)}" class="pf-area"/>`;
    if (opts.section) marks += `<path d="${area(a, b)}" class="pf-sec-area"/>`;
    marks += `<path d="${line(0, pts.length - 1)}" class="pf-line"/>`;
    if (opts.section) marks += `<path d="${line(a, b)}" class="pf-sec-line"/>`;
    if (opts.travelled > a) marks += `<path d="${line(a, opts.travelled)}" class="pf-done"/>`;
    let pois = '';
    if (opts.labels !== false && !opts.strip) {
      let lastRight = -99;
      route.pois.forEach(({ poi, i }) => {
        const x = X(pts[i].d), y = Y(pts[i].e), name = shortName(poi.name), w = name.length * 5.3;
        pois += `<line x1="${x}" x2="${x}" y1="${y - 4}" y2="${padT - 6}" class="pf-tick"/>`;
        if (SYM[poi.type]) pois += `<path d="${SYM[poi.type]}" transform="translate(${x} ${y})" class="pf-sym t-${poi.type}"/>`;
        // Keep labels inside the plot and skip any that would collide with the previous one.
        const left = Math.max(4, Math.min(W - padR - w, x - w / 2));
        if (left > lastRight + 6) {
          pois += `<text x="${left.toFixed(1)}" y="${padT - 9}" class="pf-poi">${name}</text>`;
          lastRight = left + w;
        }
      });
    }
    let pos = '';
    if (opts.pos !== undefined && opts.pos !== null) {
      const p = pts[opts.pos];
      pos = `<line x1="${X(p.d)}" x2="${X(p.d)}" y1="${padT}" y2="${H - padB}" class="pf-now-line"/>
        <circle cx="${X(p.d)}" cy="${Y(p.e)}" r="6.5" class="pf-now"/>`;
    }
    host.innerHTML = `<svg viewBox="0 0 ${W} ${H}" width="${W}" height="${H}" role="img"
      aria-label="Elevation profile, ${G.fmt.km(route.len)}, ${G.fmt.m(route.minE)} to ${G.fmt.m(route.maxE)}">
      ${grid}${marks}${pois}${pos}<g class="pf-scrub" hidden><line class="pf-cross" y1="${padT}" y2="${H - padB}"/><circle r="5" class="pf-dot"/></g>
      <rect x="${padL}" y="0" width="${W - padL - padR}" height="${H}" fill="transparent" class="pf-hit"/></svg>
      <div class="pf-tip" hidden></div>`;
    if (opts.onScrub) wireScrub(host, route, { X, Y, padL, padR, W, onScrub: opts.onScrub });
  }

  function shortName(n) {
    return n.replace(' Road End', ' end').replace("Devil's Staircase", 'Staircase');
  }

  function wireScrub(host, route, k) {
    const svg = host.querySelector('svg'), g = svg.querySelector('.pf-scrub'), tip = host.querySelector('.pf-tip');
    const move = (e) => {
      const r = svg.getBoundingClientRect(), x = e.clientX - r.left;
      const d = Math.max(0, Math.min(1, (x - k.padL) / (k.W - k.padL - k.padR))) * route.len;
      const i = route.pts.findIndex((p) => p.d >= d), p = route.pts[Math.max(0, i)];
      const j = Math.min(route.pts.length - 1, Math.max(0, i) + 8), q = route.pts[j];
      const grade = q.d > p.d ? ((q.e - p.e) / (q.d - p.d)) * 100 : 0;
      g.hidden = false;
      g.querySelector('line').setAttribute('x1', k.X(p.d)); g.querySelector('line').setAttribute('x2', k.X(p.d));
      g.querySelector('circle').setAttribute('cx', k.X(p.d)); g.querySelector('circle').setAttribute('cy', k.Y(p.e));
      tip.hidden = false;
      tip.innerHTML = `<b>${G.fmt.m(p.e)}</b> · ${G.fmt.km(p.d)} · ${grade >= 0 ? '+' : ''}${Math.round(grade)}%`;
      tip.style.left = `${Math.min(Math.max(k.X(p.d) - 60, 0), k.W - 150)}px`;
      k.onScrub(Math.max(0, i));
    };
    const leave = () => { g.hidden = true; tip.hidden = true; k.onScrub(null); };
    svg.addEventListener('pointerdown', (e) => { svg.setPointerCapture(e.pointerId); move(e); });
    svg.addEventListener('pointermove', (e) => { if (e.pointerType === 'mouse' || e.buttons) move(e); });
    svg.addEventListener('pointerup', (e) => { if (e.pointerType !== 'mouse') leave(); });
    svg.addEventListener('pointerleave', leave);
  }

  // Tiny inline sparkline for route lists.
  function spark(route, w = 84, h = 28) {
    const lo = route.minE, hi = route.maxE, pts = route.pts, step = Math.max(1, Math.floor(pts.length / 60));
    let d = '';
    for (let i = 0; i < pts.length; i += step) {
      d += `${i ? 'L' : 'M'}${((pts[i].d / route.len) * w).toFixed(1)} ${(h - 2 - ((pts[i].e - lo) / (hi - lo || 1)) * (h - 4)).toFixed(1)}`;
    }
    return `<svg class="spark" viewBox="0 0 ${w} ${h}" width="${w}" height="${h}" aria-hidden="true"><path d="${d}L${w} ${h}L0 ${h}Z" class="sp-area"/><path d="${d}" class="sp-line"/></svg>`;
  }

  return { render, spark };
})();
