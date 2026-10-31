// Map content: painted terrain canvas plus SVG vectors, symbols and dynamic overlays.
window.BL = window.BL || {};
BL.map = (() => {
  const T = BL.terrain, G = BL.geo, D = BL.data, V = BL.view;
  const NS = 'http://www.w3.org/2000/svg';
  let svg, canvas, ctx, cache = {}, thumbs = {};
  const $ = (id) => document.getElementById(id);

  const ICONS = {
    hut: '<path d="M-7 1L0-6 7 1V7H-7Z" class="sym-fill"/><path d="M-2.2 7V2.5H2.2V7" class="sym-cut"/>',
    shelter: '<path d="M-7 1L0-6 7 1" class="sym-line"/><path d="M-5 7V1M5 7V1" class="sym-line"/>',
    park: '<rect x="-6.5" y="-6.5" width="13" height="13" rx="2.5" class="sym-fill"/><text y="4.2" class="sym-txt">P</text>',
    peak: '<path d="M0-6.5L6.5 5H-6.5Z" class="sym-fill"/>',
    lake: '<circle r="3.4" class="sym-water"/>',
    spring: '<circle r="3.4" class="sym-water"/>',
    feature: '<circle r="2.6" class="sym-dot"/>',
  };

  function el(tag, attrs = {}, html = '') {
    const n = document.createElementNS(NS, tag);
    for (const k in attrs) n.setAttribute(k, attrs[k]);
    if (html) n.innerHTML = html;
    return n;
  }
  function pathD(pts) { return 'M' + pts.map((p) => `${p.x.toFixed(1)} ${p.y.toFixed(1)}`).join('L'); }

  function build() {
    svg = $('vec'); canvas = $('terrain'); ctx = canvas.getContext('2d');
    canvas.width = T.GW; canvas.height = T.GH;
    const c = T.contours();
    const gridLines = [];
    const step = 1000 / G.MPU, e0 = G.nztm(0, 0);
    const offX = (Math.ceil(e0.e / 1000) * 1000 - e0.e) / G.MPU, offY = (e0.n - Math.floor(e0.n / 1000) * 1000) / G.MPU;
    for (let x = offX; x < T.W; x += step) gridLines.push(`M${x.toFixed(1)} 0V${T.H}`);
    for (let y = offY; y < T.H; y += step) gridLines.push(`M0 ${y.toFixed(1)}H${T.W}`);
    svg.innerHTML = `
      <defs>
        <pattern id="hatch" width="7" height="7" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
          <rect width="7" height="7" fill="rgba(19,34,46,.035)"/><path d="M0 0V7" stroke="rgba(19,34,46,.16)" stroke-width="1.2"/></pattern>
      </defs>
      <rect width="1000" height="1300" class="sheet-edge"/>
      <g id="g-grid" class="ov-grid"><path class="nztm" d="${gridLines.join('')}"/></g>
      <g id="g-contours" class="ov-contours">
        <path class="c-minor" d="${c.minor}"/><path class="c-index" d="${c.index}"/></g>
      <g id="g-water"><path class="stream" d="${T.streams()}"/>
        ${D.LAKES.map((l) => `<path class="lake${l.emerald ? ' emerald' : ''}" d="${l.d}"><title>${l.name}</title></path>`).join('')}</g>
      <g id="g-coverage"></g>
      <g id="g-cells"></g>
      <g id="g-others"></g>
      <g id="g-route"></g>
      <g id="g-plot"></g>
      <g id="g-acc"></g>
      <g id="g-pins" class="ov-labels"></g>
      <g id="g-dyn"></g>
      <g id="g-puck"></g>`;
    const pins = $('g-pins');
    c.labels.forEach((l) => {
      let ang = l.ang; if (ang > 90) ang -= 180; if (ang < -90) ang += 180;
      pins.append(el('g', { class: 'pin clabel ov-contours', 'data-x': l.x, 'data-y': l.y, 'data-ang': ang }, `<text>${l.L}</text>`));
    });
    D.AREA_LABELS.forEach((a) => pins.append(el('g', { class: `pin area${a.italic ? ' it' : ''}${a.water ? ' wl' : ''}${a.spaced ? ' sp' : ''}`,
      'data-x': a.x, 'data-y': a.y }, `<text style="font-size:${a.size}px">${a.text}</text>`)));
    D.POIS.forEach((p) => {
      const label = p.height ? `${p.name} <tspan class="ht">${p.height}</tspan>` : p.name;
      const left = p.x > 820;
      pins.append(el('g', { class: `pin poi t-${p.type}`, 'data-x': p.x, 'data-y': p.y, 'data-poi': p.id },
        `<circle r="20" class="hit" data-poi="${p.id}"/>${ICONS[p.type]}
         <text x="${left ? -11 : 11}" y="4" text-anchor="${left ? 'end' : 'start'}">${label}</text>`));
    });
    V.onChange(updatePins);
    setLayer('topo');
  }

  function updatePins(v) {
    const k = 1 / v.s;
    svg.querySelectorAll('.pin').forEach((p) => {
      const ang = p.dataset.ang !== undefined ? +p.dataset.ang : v.rot;
      p.setAttribute('transform', `translate(${p.dataset.x} ${p.dataset.y}) rotate(${ang}) scale(${k.toFixed(4)})`);
    });
    svg.style.setProperty('--zs', k);
  }

  function setLayer(id) {
    const key = id === '3d' ? 'relief' : id;
    if (!cache[key]) { T.paint(ctx, key); cache[key] = ctx.getImageData(0, 0, T.GW, T.GH); } else ctx.putImageData(cache[key], 0, 0);
    document.getElementById('app').dataset.layer = id;
  }
  function thumb(id) {
    if (thumbs[id]) return thumbs[id];
    const key = id === '3d' ? 'relief' : id, off = document.createElement('canvas');
    off.width = T.GW; off.height = T.GH;
    const octx = off.getContext('2d');
    if (cache[key]) octx.putImageData(cache[key], 0, 0); else { T.paint(octx, key); cache[key] = octx.getImageData(0, 0, T.GW, T.GH); }
    const t = document.createElement('canvas'); t.width = 120; t.height = 84;
    t.getContext('2d').drawImage(off, 235, 230, 120, 84, 0, 0, 120, 84);
    return (thumbs[id] = t.toDataURL());
  }

  // Primary route, optional highlighted section [a,b] and travelled index.
  function route(r, opts = {}) {
    const g = $('g-route');
    if (!r) { g.innerHTML = ''; return; }
    const [a, b] = opts.section || [0, r.pts.length - 1];
    const sec = r.pts.slice(a, b + 1);
    let html = `<path class="rt-casing" d="${pathD(r.pts)}"/><path class="rt-line" d="${pathD(r.pts)}"/>`;
    if (opts.section) html += `<path class="rt-sec-casing" d="${pathD(sec)}"/><path class="rt-sec" d="${pathD(sec)}"/>`;
    if (opts.travelled > a) html += `<path class="rt-done" d="${pathD(r.pts.slice(a, opts.travelled + 1))}"/>`;
    // DOC-style orange triangle markers roughly every kilometre.
    const tri = [];
    for (let km = 1000; km < r.len; km += 1000) {
      const i = r.pts.findIndex((p) => p.d >= km);
      if (i > 0) tri.push(`<g class="pin km" data-x="${r.pts[i].x}" data-y="${r.pts[i].y}"><path d="M0-5L4.5 3H-4.5Z"/></g>`);
    }
    g.innerHTML = html + tri.join('');
    V.apply();
  }
  function others(list) {
    $('g-others').innerHTML = list.map((r) => `<path class="rt-other-casing" d="${pathD(r.pts)}"/>`).join('')
      + list.map((r) => `<path class="rt-other" d="${pathD(r.pts)}"/>`).join('');
  }
  function plot(points, dense) {
    const g = $('g-plot');
    if (!points) { g.innerHTML = ''; return; }
    g.innerHTML = (dense && dense.length > 1 ? `<path class="plot-casing" d="${pathD(dense)}"/><path class="plot-line" d="${pathD(dense)}"/>` : '')
      + points.map((p, i) => `<g class="pin plot-pt${i === points.length - 1 ? ' last' : ''}" data-x="${p[0]}" data-y="${p[1]}"><circle r="7"/><text y="3.6">${i + 1}</text></g>`).join('');
    V.apply();
  }
  function cells(states, extra = '') {
    const g = $('g-cells');
    if (!states) { g.innerHTML = ''; return; }
    const S = G.CELL;
    let html = extra;
    for (let id = 0; id < G.COLS * G.ROWS; id++) {
      const st = states[id] || { s: 'off' }, x = (id % G.COLS) * S, y = Math.floor(id / G.COLS) * S;
      const fill = st.s === 'prog' || st.s === 'done' ? ` style="--p:${(st.p ?? 1).toFixed(3)}"` : '';
      html += `<rect x="${x + 1.5}" y="${y + 1.5}" width="${S - 3}" height="${S - 3}" rx="4" class="cell c-${st.s}${st.busy ? ' busy' : ''}" data-cell="${id}"${fill}/>`;
    }
    g.innerHTML = html;
  }
  function coverage(ids) {
    const g = $('g-coverage'), set = new Set(ids || []), S = G.CELL;
    let fill = '', edge = '';
    set.forEach((id) => {
      const c = id % G.COLS, r = Math.floor(id / G.COLS), x = c * S, y = r * S;
      fill += `M${x} ${y}h${S}v${S}h${-S}Z`;
      if (r === 0 || !set.has(id - G.COLS)) edge += `M${x} ${y}h${S}`;
      if (r === G.ROWS - 1 || !set.has(id + G.COLS)) edge += `M${x} ${y + S}h${S}`;
      if (c === 0 || !set.has(id - 1)) edge += `M${x} ${y}v${S}`;
      if (c === G.COLS - 1 || !set.has(id + 1)) edge += `M${x + S} ${y}v${S}`;
    });
    g.innerHTML = set.size ? `<path class="cov-fill" d="${fill}"/><path class="cov-edge" d="${edge}"/>` : '';
  }
  // Simulated position: accuracy circle in world units, fixed-size puck and heading cone.
  function puck(p) {
    const acc = $('g-acc'), dyn = $('g-puck');
    if (!p) { acc.innerHTML = ''; dyn.innerHTML = ''; return; }
    const rel = (p.heading - V.state.rot).toFixed(1), cur = dyn.firstElementChild;
    if (cur && cur.dataset.x == p.x && cur.dataset.y == p.y && acc.dataset.r == p.acc) {
      cur.querySelector('.cone-rot').setAttribute('transform', `rotate(${rel})`);
      return;
    }
    acc.dataset.r = p.acc;
    acc.innerHTML = `<circle class="acc" cx="${p.x}" cy="${p.y}" r="${(p.acc / G.MPU).toFixed(2)}"/>`;
    dyn.innerHTML = `<g class="pin puck" data-x="${p.x}" data-y="${p.y}">
      <g class="cone-rot" transform="rotate(${rel})"><path class="cone" d="M0 0L-15-38A40 40 0 0 1 15-38Z"/></g>
      <circle r="9.5" class="puck-ring"/><circle r="6.5" class="puck-dot"/></g>`;
    V.apply();
  }
  function scrub(p) {
    let m = svg.querySelector('.scrub');
    if (!p) { if (m) m.remove(); return; }
    if (!m) { m = el('g', { class: 'pin scrub' }, '<circle r="8"/><circle r="3"/>'); $('g-dyn').append(m); }
    m.dataset.x = p.x; m.dataset.y = p.y;
    V.apply();
  }

  return { build, setLayer, thumb, route, others, plot, cells, coverage, puck, scrub, pathD };
})();
