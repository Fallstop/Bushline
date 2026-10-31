// The Bushline Section: an elevation profile filled by vegetation zone.
const ZONE_FILL = { forest: '#3C6A47', tussock: '#CFA94E', scree: '#A3A79E' };

function sectionSVG(samples, opt = {}) {
  const w = opt.w || 360, h = opt.h || 110;
  const padL = 4, padR = 4, padT = opt.tags ? 26 : 8, padB = opt.axis === false ? 4 : 18;
  if (samples.length < 2) {
    return `<svg viewBox="0 0 ${w} ${h}" width="${w}" height="${h}" aria-hidden="true">
      <text x="${w / 2}" y="${h / 2}" text-anchor="middle" class="sec-empty">${opt.empty || 'Add two points to see the section'}</text></svg>`;
  }
  const k0 = samples[0].km, k1 = samples[samples.length - 1].km || 0.001;
  const eMin = 0, eMax = Math.max(1700, ...samples.map(s => s.e + 80));
  const X = km => padL + ((km - k0) / (k1 - k0 || 1)) * (w - padL - padR);
  const Y = e => padT + (1 - (e - eMin) / (eMax - eMin)) * (h - padT - padB);
  const line = samples.map((s, i) => `${i ? 'L' : 'M'}${X(s.km).toFixed(1)} ${Y(s.e).toFixed(1)}`).join('');
  const area = `${line}L${X(k1).toFixed(1)} ${h - padB}L${X(k0).toFixed(1)} ${h - padB}Z`;
  const cid = 'sc' + Math.random().toString(36).slice(2, 7);
  // Contiguous runs of the same zone become clipped colour strips.
  let strips = '', start = 0;
  for (let i = 1; i <= samples.length; i++) {
    if (i === samples.length || samples[i].zone !== samples[start].zone) {
      const x0 = X(samples[start].km), x1 = X(samples[Math.min(i, samples.length - 1)].km);
      strips += `<rect x="${x0.toFixed(1)}" y="0" width="${Math.max(0.5, x1 - x0 + 0.6).toFixed(1)}" height="${h}" fill="${ZONE_FILL[samples[start].zone]}"/>`;
      start = i;
    }
  }
  const bl = Y(BUSHLINE_M);
  let s = `<svg class="sec" viewBox="0 0 ${w} ${h}" width="${w}" height="${h}" role="img" aria-label="${opt.label || 'Elevation section'}">
    <defs><clipPath id="${cid}"><path d="${area}"/></clipPath></defs>
    <line x1="0" x2="${w}" y1="${Y(500)}" y2="${Y(500)}" class="sec-grid"/>
    <line x1="0" x2="${w}" y1="${Y(1500)}" y2="${Y(1500)}" class="sec-grid"/>
    <g clip-path="url(#${cid})">${strips}</g>
    <line x1="0" x2="${w}" y1="${bl}" y2="${bl}" class="sec-bushline"/>`;
  if (opt.axis !== false) {
    s += `<text x="${w - 6}" y="${bl - 4}" text-anchor="end" class="sec-bl-label">bushline ≈ 1000 m</text>
    <text x="6" y="${Y(1500) - 3}" class="sec-axis">1500</text><text x="6" y="${Y(500) - 3}" class="sec-axis">500</text>`;
  }
  if (opt.done != null && opt.done > k0) {
    const dd = samples.filter(p => p.km <= opt.done);
    if (dd.length > 1) s += `<path d="${dd.map((p, i) => `${i ? 'L' : 'M'}${X(p.km).toFixed(1)} ${Y(p.e).toFixed(1)}`).join('')}" class="sec-done"/>`;
  }
  s += `<path d="${line}" class="sec-line"/>`;
  if (opt.axis !== false) {
    const span = k1 - k0, stepKm = span > 30 ? 10 : span > 12 ? 5 : span > 4 ? 2 : 0.5;
    for (let k = Math.ceil(k0 / stepKm) * stepKm; k <= k1 + 1e-6; k += stepKm) {
      s += `<text x="${X(k).toFixed(1)}" y="${h - 4}" text-anchor="middle" class="sec-axis">${+k.toFixed(1)}</text>`;
    }
  }
  (opt.tags || []).forEach(t => {
    if (t.km < k0 - 0.01 || t.km > k1 + 0.01) return;
    const x = X(t.km), y = Y(t.e);
    const anchor = x < 30 ? 'start' : x > w - 30 ? 'end' : 'middle';
    s += `<line x1="${x}" x2="${x}" y1="${padT - 6}" y2="${y}" class="sec-tag-line"/>
      <rect x="${x - 3}" y="${y - 3}" width="6" height="6" class="sec-tag-dot ${t.kind}"/>`;
    if (t.label) s += `<text x="${x}" y="${padT - 10}" text-anchor="${anchor}" class="sec-tag">${t.label}</text>`;
  });
  if (opt.pos != null) {
    const p = samples.reduce((a, b) => (Math.abs(b.km - opt.pos) < Math.abs(a.km - opt.pos) ? b : a));
    s += `<line x1="${X(opt.pos)}" x2="${X(opt.pos)}" y1="${padT - 4}" y2="${h - padB}" class="sec-pos-line"/>
      <circle cx="${X(opt.pos)}" cy="${Y(p.e)}" r="6" class="sec-pos"/>`;
  }
  if (opt.cursor != null) s += `<line x1="${X(opt.cursor)}" x2="${X(opt.cursor)}" y1="0" y2="${h - padB}" class="sec-cursor"/>`;
  return s + '</svg>';
}

// Maps a pointer x within the section element to km.
function sectionKmFromEvent(el, ev, k0, k1) {
  const r = el.getBoundingClientRect();
  const t = Math.min(1, Math.max(0, (ev.clientX - r.left - 4) / (r.width - 8)));
  return k0 + t * (k1 - k0);
}

function stopTags(a, b, compact) {
  return STOPS.filter(s => s.km >= a - 0.01 && s.km <= b + 0.01 && (s.kind === 'hut' || !compact)).map(s => ({
    km: s.km, e: s.e, kind: s.kind,
    label: s.kind === 'hut' ? s.name.replace(' Hut', '') : '',
  }));
}

function zoneKey() {
  return `<div class="zone-key" aria-label="Section colours">
    <span><i style="background:${ZONE_FILL.forest}"></i>Forest</span>
    <span><i style="background:${ZONE_FILL.tussock}"></i>Tussock</span>
    <span><i style="background:${ZONE_FILL.scree}"></i>Scree &amp; rock</span>
    <span><i class="bl"></i>Bushline</span></div>`;
}
