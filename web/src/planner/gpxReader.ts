import { SaxesParser } from 'saxes';
import { gpxMarks, plain } from './gpxTypes.ts';
import { measure, valid, type Item, type Place, type Run, type Track, type Waypoint } from './model.ts';

const operators = new Set(['name', 'desc', 'cmt', 'ele', 'time', 'type']);
const number = (text: string) => /^[+-]?(?:\d+(?:\.\d*)?|\.\d+)$/.test(text) ? Number(text) : NaN;
type Sample = Waypoint & { note?: string; type?: string };
const fail = (reason: string): never => { throw new Error(reason); };
export type Preview = { items: Item[]; skipped: number; name: string };

function segment(samples: Sample[], breakBefore: boolean, type: string): Run {
  const line = samples.map(p => p.at);
  return {
    line, ...gpxMarks.get(type)!, metres: measure(line), breakBefore,
    ele: samples.some(p => p.ele !== undefined) ? samples.map(p => p.ele ?? null) : undefined,
    time: samples.some(p => p.time) ? samples.map(p => p.time ?? null) : undefined,
  };
}

// Each file has its own route points, track names and parser state. Bound the
// complete preview too, because the worker sends it to the map in one message.
export async function readGpxFiles(files: File[]): Promise<Preview> {
  if (!files.length || files.length > 20) fail('Choose up to 20 GPX files at a time.');
  if (files.reduce((sum,f) => sum + f.size,0) > 50 * 1024 * 1024) fail('Choose up to 50 MiB of GPX files at a time.');
  const items: Item[] = [];
  let skipped = 0, points = 0;
  for (const file of files) {
    try {
      if (/\.zip$/i.test(file.name)) fail('Unzip this archive first, then choose the GPX files inside.');
      const preview = await readGpx(file,file.name,n => { points += n; });
      if (points > 200_000 || items.length + preview.items.length > 10_000)
        fail('This selection is too large. Open the files in smaller groups.');
      skipped += preview.skipped;
      items.push(...preview.items);
    } catch (e) {
      const reason = e instanceof Error ? e.message : 'Couldn’t read this GPX file.';
      fail((files.length > 1 ? file.name + ' — ' : '') + reason);
    }
  }
  return { name: files.length === 1 ? files[0].name : files.length + ' GPX files', items, skipped };
}

/** Incremental parsing in a worker. A malformed point separates two runs rather than silently
 * bridging the missing ground. Only direct children of GPX elements carry data. */
export async function readGpx(file: Blob, name: string, counted?: (points: number) => void): Promise<Preview> {
  if (file.size > 25 * 1024 * 1024) fail('Choose a GPX file smaller than 25 MiB.');
  const parser = new SaxesParser({ xmlns: true });
  const stack: string[] = [];
  const items: Item[] = [];
  const places: Place[] = [];
  const now = Date.now();
  const token = [...crypto.getRandomValues(new Uint32Array(4))].join('-');
  const short = name.replace(/\.gpx$/i, '') || 'Imported route';
  let total = 0, pins = 0, paths = 0, segments = 0, changes = 0, skipped = 0;
  let sample: Sample | undefined, runs: Run[] = [], samples: Sample[] = [];
  let title = '', metadata = '', text = '', creator = '';
  let isolated = 0;
  function flush(track: boolean) {
    if (samples.length >= 2) {
      if (++segments > 200) fail('This file has more than 200 segments.');
      let from = 0, type = plain;
      if (creator === 'Bushline') for (let i = 1; i < samples.length; i++) {
        const next = samples[i].type;
        if (!next || next === type || !gpxMarks.has(next)) continue;
        if (++changes > 8192) fail('Too many path changes. Split this track into shorter files.');
        if (i-1 > from) runs.push(segment(samples.slice(from,i), !from && !!runs.length, type));
        from = i-1;
        type = next;
      }
      runs.push(segment(from ? samples.slice(from) : samples, !from && !!runs.length, type));
    } else if (track && creator === 'Bushline' && samples.length === 1 && samples[0].time) {
      if (++pins > 5000) fail('More than 5,000 waypoints in this GPX.');
      const { at, ele, time } = samples[0];
      items.push({ type:'place', id:token + '-p' + pins, updated:now, name:(title || metadata || 'Walk') + ' · Fix ' + ++isolated,
        point:{ at, ele, time }, note:'' });
    } else skipped += samples.length;
    samples = [];
  }
  parser.on('error', () => fail('Couldn’t read the XML. Try exporting the GPX file again.'));
  parser.on('doctype', () => fail('A GPX file with a document type declaration can’t be imported.'));
  parser.on('opentag', (tag) => {
    if (stack.length >= 64) fail('This file is nested too deeply.');
    const path = (stack.at(-1) ?? '') + '/' + tag.local;
    stack.push(path);
    text = '';
    if (stack.length === 1) {
      if (tag.local !== 'gpx') fail('Choose a GPX track, route or waypoint file.');
      creator = tag.attributes.creator?.value || '';
    } else if (path === '/gpx/trk' || path === '/gpx/rte') {
      if (++paths > 200) fail('This file has more than 200 tracks and routes.');
      title = '';
      isolated = 0;
      runs = [];
    } else if (path === '/gpx/wpt' || path === '/gpx/trk/trkseg/trkpt' || path === '/gpx/rte/rtept') {
      if (path === '/gpx/wpt' && ++pins > 5000) fail('More than 5,000 waypoints in this GPX.');
      // Track/route vertices and top-level waypoints have separate budgets.
      // A 100,000-point line still has its own labelled route points.
      if (path !== '/gpx/wpt' && ++total > 100000) fail('More than 100,000 points in this GPX.');
      const lon = number(tag.attributes.lon?.value?.trim() || '');
      const lat = number(tag.attributes.lat?.value?.trim() || '');
      sample = valid([lon,lat]) ? { at: [lon, lat] } : undefined;
    }
  });
  function content(value: string) {
    const path = stack.at(-1);
    if (!path || !operators.has(path.substring(path.lastIndexOf('/') + 1))) return;
    if (text.length + value.length > 4000) fail('A name or description is longer than 4,000 characters.');
    text += value;
  }
  parser.on('text', content);
  parser.on('cdata', content);
  parser.on('closetag', (tag) => {
    const path = stack.pop();
    const parent = stack.at(-1);
    const value = text.trim();
    text = '';
    if (path === '/gpx/metadata/name' || path === '/gpx/name') metadata = value;
    if (path === '/gpx/trk/name' || path === '/gpx/rte/name') title = value;
    if (sample && (parent === '/gpx/wpt' || parent === '/gpx/trk/trkseg/trkpt' || parent === '/gpx/rte/rtept')) {
      if (tag.local === 'ele' && Number.isFinite(number(value))) sample.ele = number(value);
      if (tag.local === 'time' && /^\d{4}-\d\d-\d\dT.*(?:Z|[+-]\d\d:\d\d)$/i.test(value) && Number.isFinite(Date.parse(value))) sample.time = value;
      if (tag.local === 'name') sample.name = value;
      if (tag.local === 'desc' || (tag.local === 'cmt' && !sample.note)) sample.note = value;
      if (tag.local === 'type') sample.type = value;
    }
    if (path === '/gpx/trk/trkseg/trkpt' || path === '/gpx/rte/rtept') {
      if (sample) samples.push(sample); else { skipped++; flush(path === '/gpx/trk/trkseg/trkpt'); }
      sample = undefined;
    }
    if (path === '/gpx/wpt') {
      if (!sample) skipped++;
      else {
        const { name: label, note, type, ...point } = sample;
        const place: Place = { id: token + '-p' + pins, type: 'place', name: label || `Waypoint ${pins}`, updated: now, point, note: note || '' };
        if (type === 'Route point' && creator === 'Bushline') places.push(place);
        else items.push(place);
      }
      sample = undefined;
    }
    if (path === '/gpx/trk/trkseg' || path === '/gpx/rte') flush(path === '/gpx/trk/trkseg');
    if ((path === '/gpx/trk' || path === '/gpx/rte') && runs.length) {
      const points: Waypoint[] = [];
      for (const [i,r] of runs.entries()) {
        if (!i || r.breakBefore) points.push({ at:r.line[0] });
        if (!runs[i+1] || runs[i+1].breakBefore) points.push({ at:r.line.at(-1)! });
      }
      const track: Track = {
        id: token + '-t' + paths, name: title || metadata || (paths > 1 ? short + ' ' + paths : short),
        type: 'route', updated: now, source: name, points, legs: [{ runs }], follow: false,
      };
      items.push(track);
    }
  });
  const reader = file.stream().pipeThrough(new TextDecoderStream('utf-8', { fatal: true })).getReader();
  try {
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      parser.write(value);
    }
    parser.close();
  } finally { await reader.cancel().catch(() => {}); }
  // Bushline exports the numbered route points as well as the line. Keep their names and
  // coordinates with that line, never duplicate them as standalone Library pins.
  const tracks = items.filter((t): t is Track => t.type === 'route');
  if (tracks.length === 1 && places.length >= 2) {
    tracks[0].points = places.map((p, i) => p.name === String(i+1) ? p.point : { ...p.point, name: p.name });
  } else items.push(...places);
  if (!items.length) fail('No usable tracks, routes or places in this GPX.');
  counted?.(total + pins);
  return { name, items, skipped };
}
