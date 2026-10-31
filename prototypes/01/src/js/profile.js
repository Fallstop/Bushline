'use strict';
// Elevation cross-section. Its fill uses the same hypsometric tints as the map so the
// profile reads as a slice through the sheet. Scrubbing drives a marker on the map.
(() => {
  const TINTS = [[900, '#c9deb6'], [1150, '#dfe5c4'], [1400, '#ece7cd'], [1650, '#eadfd8'], [2100, '#f3efeb']];
  let uid = 0;

  BL.profile = function (host, line, opts = {}) {
    const id = ++uid;
    const H = opts.height || 132, padL = 38, padR = 10, padT = 22, padB = 22;
    const W = Math.max(280, Math.round(host.clientWidth || 360));
    const a = opts.a ?? 0, b = opts.b ?? line.length - 1;
    const st = BL.data.stats(line);
    const lo = Math.floor((st.lo - 40) / 100) * 100, hi = Math.max(lo + 300, Math.ceil((st.hi + 40) / 100) * 100);
    const total = line[line.length - 1].d;
    const X = (d) => padL + (d / total) * (W - padL - padR);
    const Y = (e) => padT + (1 - (e - lo) / (hi - lo)) * (H - padT - padB);
    const step = Math.max(1, Math.floor(line.length / (W - padL)));
    const path = (i, j) => {
      let s = '';
      for (let k = i; k <= j; k += step) s += (s ? 'L' : 'M') + X(line[k].d).toFixed(1) + ' ' + Y(line[k].e).toFixed(1);
      return s + `L${X(line[j].d).toFixed(1)} ${Y(line[j].e).toFixed(1)}`;
    };
    const area = (i, j) => `${path(i, j)}L${X(line[j].d).toFixed(1)} ${H - padB}L${X(line[i].d).toFixed(1)} ${H - padB}Z`;
    const stops = TINTS.map(([e, c]) => `<stop offset="${BL.clamp((Y(e) - padT) / (H - padT - padB), 0, 1).toFixed(3)}" stop-color="${c}"/>`).reverse().join('');

    const yStep = hi - lo > 900 ? 500 : hi - lo > 450 ? 200 : 100;
    let grid = '';
    for (let e = Math.ceil(lo / yStep) * yStep; e <= hi; e += yStep) {
      grid += `<path class="pf-grid" d="M${padL} ${Y(e)}H${W - padR}"/><text class="pf-ax" x="${padL - 6}" y="${Y(e) + 4}" text-anchor="end">${e}</text>`;
    }
    const km = total / 1000, xStep = km > 40 ? 10 : km > 15 ? 5 : km > 6 ? 2 : 1;
    for (let k = 0; k <= km; k += xStep) grid += `<text class="pf-ax" x="${X(k * 1000)}" y="${H - 6}" text-anchor="middle">${k}${k === 0 ? ' km' : ''}</text>`;
    const section = opts.section
      ? `<rect class="pf-band" x="${X(line[a].d)}" y="${padT - 6}" width="${X(line[b].d) - X(line[a].d)}" height="${H - padT - padB + 6}"/>`
      : '';
    const stopMarks = (opts.stops || []).map((k, n) =>
      `<rect class="pf-stop" x="${X(line[k].d) - 4}" y="${Y(line[k].e) - 4}" width="8" height="8" rx="1.5"><title>${BL.esc(opts.stopLabels?.[n] || '')}</title></rect>`).join('');

    host.innerHTML = `
      <svg class="pf" viewBox="0 0 ${W} ${H}" width="${W}" height="${H}" tabindex="0" role="slider"
        aria-label="${BL.esc(opts.label || 'Elevation profile')}. Use arrow keys to inspect." aria-valuemin="0" aria-valuemax="${km.toFixed(1)}" aria-valuenow="0">
        <defs><linearGradient id="pfg${id}" x1="0" y1="0" x2="0" y2="1">${stops}</linearGradient></defs>
        ${section}${grid}
        <path class="pf-area" fill="url(#pfg${id})" d="${area(0, line.length - 1)}"/>
        <path class="pf-line" d="${path(0, line.length - 1)}"/>
        ${opts.section ? `<path class="pf-sec" d="${path(a, b)}"/>` : ''}
        <path class="pf-walk" d=""/>
        ${stopMarks}
        <g class="pf-you" hidden><path class="pf-you-l" d=""/><circle r="6.5"/></g>
        <g class="pf-cur" hidden><path d=""/><circle r="5"/></g>
        <g class="pf-read" hidden><rect rx="6" height="20"/><text y="14"></text></g>
      </svg>`;
    const svg = host.querySelector('svg');
    const cur = svg.querySelector('.pf-cur'), read = svg.querySelector('.pf-read');
    let curIdx = a;

    function scrub(k, notify = true) {
      k = BL.clamp(Math.round(k), 0, line.length - 1);
      curIdx = k;
      const p = line[k], x = X(p.d), y = Y(p.e);
      cur.hidden = false;
      cur.querySelector('path').setAttribute('d', `M${x} ${padT - 6}V${H - padB}`);
      cur.querySelector('circle').setAttribute('cx', x);
      cur.querySelector('circle').setAttribute('cy', y);
      const k0 = Math.max(0, k - 8), k1 = Math.min(line.length - 1, k + 8);
      const grade = line[k1].d > line[k0].d ? ((line[k1].e - line[k0].e) / (line[k1].d - line[k0].d)) * 100 : 0;
      const txt = `${(p.d / 1000).toFixed(1)} km · ${BL.fmtInt(p.e)} m · ${grade >= 0 ? '▲' : '▼'} ${Math.abs(grade).toFixed(0)}%`;
      const t = read.querySelector('text'), w = txt.length * 6.6 + 16;
      t.textContent = txt;
      read.hidden = false;
      const rx = BL.clamp(x - w / 2, padL, W - padR - w);
      read.querySelector('rect').setAttribute('x', rx);
      read.querySelector('rect').setAttribute('width', w);
      read.setAttribute('transform', 'translate(0 -1)');
      t.setAttribute('x', rx + 8);
      svg.setAttribute('aria-valuenow', (p.d / 1000).toFixed(1));
      svg.setAttribute('aria-valuetext', txt);
      if (notify && opts.onScrub) opts.onScrub(k);
    }
    const idxAt = (clientX) => {
      const r = svg.getBoundingClientRect();
      const d = ((clientX - r.left) / r.width * W - padL) / (W - padL - padR) * total;
      let k = 0;
      while (k < line.length - 1 && line[k].d < d) k++;
      return k;
    };
    let dragging = false;
    svg.addEventListener('pointerdown', (e) => { dragging = true; svg.setPointerCapture(e.pointerId); scrub(idxAt(e.clientX)); });
    svg.addEventListener('pointermove', (e) => dragging && scrub(idxAt(e.clientX)));
    svg.addEventListener('pointerup', () => (dragging = false));
    svg.addEventListener('keydown', (e) => {
      const n = Math.max(1, Math.round(line.length / 60));
      if (e.key === 'ArrowRight' || e.key === 'ArrowUp') scrub(curIdx + n);
      else if (e.key === 'ArrowLeft' || e.key === 'ArrowDown') scrub(curIdx - n);
      else return;
      e.preventDefault();
    });

    return {
      scrub,
      setYou(k) {
        const g = svg.querySelector('.pf-you'), p = line[k], x = X(p.d);
        g.hidden = false;
        g.querySelector('circle').setAttribute('cx', x);
        g.querySelector('circle').setAttribute('cy', Y(p.e));
        g.querySelector('path').setAttribute('d', `M${x} ${padT - 6}V${H - padB}`);
        svg.querySelector('.pf-walk').setAttribute('d', k > a ? path(a, k) : '');
      },
    };
  };
})();
