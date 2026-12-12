import { same, type Item, type Place, type Waypoint } from './model.ts';
import { gpxType, plain } from './gpxTypes.ts';

const xml = (s: string) => s.replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f]/g, '')
  .replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;').replaceAll('"', '&quot;');

function point(tag: 'wpt' | 'trkpt', [x,y]: [number,number], ele?: number | null, time?: string | null, extra = '') {
  const attrs = `lat="${y.toFixed(7)}" lon="${x.toFixed(7)}"`;
  const z = ele == null ? '' : `<ele>${ele}</ele>`;
  const t = time ? `<time>${xml(time)}</time>` : '';
  return z || t || extra ? `<${tag} ${attrs}>${z}${t}${extra}</${tag}>` : `<${tag} ${attrs}/>`;
}

function wpt(w: Waypoint, name: string, note?: string, route = false) {
  const text = `<name>${xml(name)}</name>` + (note ? `<desc>${xml(note)}</desc>` : '') + (route ? '<type>Route point</type>' : '');
  return point('wpt', w.at, w.ele, w.time, text);
}

/** Emit small chunks so saving a 100,000-point track never needs one massive XML string. */
export function writeGpx(item: Item | Place[]): Blob {
  const chunks: string[] = [];
  let text = '<?xml version="1.0" encoding="UTF-8"?>\n<gpx version="1.1" creator="Bushline" xmlns="http://www.topografix.com/GPX/1/1">';
  function add(next: string) {
    text += next;
    if (text.length >= 65536) { chunks.push(text); text = ''; }
  }
  add(`<metadata><name>${Array.isArray(item) ? 'Bushline places' : xml(item.name)}</name></metadata>`);
  if (Array.isArray(item)) for (const place of item) add(wpt(place.point, place.name, place.note));
  else if (item.type === 'place') add(wpt(item.point, item.name, item.note));
  else {
    if (!item.walk) item.points.forEach((p,i) => add(wpt(p, p.name || String(i+1), '', true)));
    add(`<trk><name>${xml(item.name)}</name>`);
    let last: [number,number] | undefined;
    let previous = plain;
    for (const leg of item.legs) for (const run of leg.runs) {
      if (!run.line.length) continue;
      const start = !last || run.breakBefore || !same(last, run.line[0]);
      if (start) {
        previous = plain;
        add(last ? '</trkseg><trkseg>' : '<trkseg>');
        add(point('trkpt', run.line[0], run.ele?.[0], run.time?.[0]));
      }
      const type = gpxType(run);
      for (let i = 1; i < run.line.length; i++) {
        const extra = type === previous ? '' : '<type>' + type + '</type>';
        add(point('trkpt', run.line[i], run.ele?.[i], run.time?.[i], extra));
        previous = type;
      }
      last = run.line.at(-1);
    }
    if (last) add('</trkseg>');
    add('</trk>');
  }
  chunks.push(text + '</gpx>\n');
  return new Blob(chunks, { type: 'application/gpx+xml' });
}

export function downloadGpx(item: Item) {
  const name = (item.name.replace(/[^\p{L}\p{M}\p{N} _-]/gu, '').trim().slice(0,100) || 'Bushline') + '.gpx';
  downloadBlob(writeGpx(item), name);
}

export function downloadBlob(blob: Blob, name: string) {
  const link = document.createElement('a');
  link.href = URL.createObjectURL(blob);
  link.download = name;
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 30000);
}
