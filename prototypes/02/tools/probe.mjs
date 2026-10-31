globalThis.window = globalThis;
const fs = await import('node:fs');
for (const f of ['data','terrain','geo']) (0, eval)(fs.readFileSync(`src/${f}.js`,'utf8'));
const t0=performance.now();
const c = BL.terrain.contours(); const s = BL.terrain.streams();
console.log('contours ms', Math.round(performance.now()-t0), 'minor KB', c.minor.length/1024|0, 'index KB', c.index.length/1024|0, 'labels', c.labels.length, 'streams KB', s.length/1024|0);
console.log('MPU', BL.geo.MPU.toFixed(2));
for (const h of BL.data.HIKES) { const r = BL.geo.build(h.id,h.name,h.pts); console.log(h.id, (r.len/1000).toFixed(1),'km up',r.up|0,'down',r.down|0,'h',r.hours.toFixed(1), 'min',r.minE|0,'max',r.maxE|0);
  console.log(r.pois.map(p=>p.poi.id+':'+(r.pts[p.i].e|0)+'@'+(r.pts[p.i].d/1000).toFixed(1)).join(' ')); }
for (const p of BL.data.POIS) console.log(p.id, BL.terrain.elev(p.x,p.y)|0);
