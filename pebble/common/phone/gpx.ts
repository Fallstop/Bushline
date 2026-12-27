import type { LngLat } from './geo.ts';
import { plain } from './plain.ts';

export interface GpxPoint { at: LngLat; height: number | null }
export interface GpxPlace extends GpxPoint { name: string }
export interface GpxLine {
  name: string;
  points: GpxPoint[];
  /** Points that start afresh: the line from the one before each is a gap in the file. */
  breaks: number[];
}
export interface Gpx { name: string; lines: GpxLine[]; places: GpxPlace[] }

const MOST_POINTS = 100000;
const VERTEX = new Set(['trkpt', 'rtept']), LINE = new Set(['trk', 'rte']);
/** Elements whose text is wanted. */
const TEXT = new Set(['name', 'ele', 'type']);

/**
 * The tracks, routes and waypoints of a GPX file. It takes what exporters really write: any prefix,
 * attributes in any order, CDATA, extensions, a file cut short, and the way Garmin's programs work
 * out between route points. It throws, in words for the wearer, when there is nothing to follow.
 */
export function readGpx(source: string): Gpx {
  const gpx: Gpx = { name: '', lines: [], places: [] };
  const open: string[] = [];
  let line: GpxLine | null = null, point: GpxPlace | null = null, routePoint = false;
  let text = '', total = 0, ignored = 0, isGpx = false;
  let onward: LngLat[] = [];  // from the route point that is open to the next

  const add = (to: GpxLine, at: LngLat, height: number | null) => {
    if (++total > MOST_POINTS) throw new Error('This GPX file has over 100,000 points');
    to.points.push({ at, height });
  };

  const start = (name: string, tag: string) => {
    if (ignored || name === 'extensions') {
      ignored++;
      if (name === 'rpt') onward.push(position(tag));
      return;
    }
    open.push(name);
    text = '';
    if (name === 'gpx') isGpx = true;
    else if (LINE.has(name)) line = { name: '', points: [], breaks: [] };
    else if (name === 'trkseg') split(line);
    else if (name === 'wpt' || VERTEX.has(name)) {
      point = { at: position(tag), height: null, name: '' };
      onward = [];
      routePoint = false;
    }
  };

  const end = (name: string) => {
    if (ignored) { ignored--; return; }
    if (open.lastIndexOf(name) < 0) return;
    while (open.pop() !== name);
    if (TEXT.has(name)) return value(name, plain(unescape(text)));
    if (LINE.has(name) && line) {
      const { points } = line;
      line.breaks = line.breaks.filter((at) => at < points.length);
      if (points.length > 1) gpx.lines.push(line);
      line = null;
    } else if (point && VERTEX.has(name)) {
      if (line) {
        if (!valid(point.at)) split(line);
        else {
          add(line, point.at, point.height);
          for (const at of onward) if (valid(at)) add(line, at, null);
        }
      }
      point = null;
    } else if (point && name === 'wpt') {
      // Bushline numbers the route points nobody named.
      if (valid(point.at) && !(routePoint && /^\d+$/.test(point.name))) gpx.places.push(point);
      point = null;
    }
  };

  const value = (name: string, words: string) => {
    const parent = open[open.length - 1];
    if (point && (parent === 'wpt' || VERTEX.has(parent))) {
      if (name === 'name') point.name = words;
      else if (name === 'type') routePoint = words === 'Route point';
      else if (words && isFinite(+words)) point.height = +words;
    } else if (name !== 'name') return;
    else if (line && LINE.has(parent)) line.name = words;
    else if (parent === 'gpx' || parent === 'metadata') gpx.name = words;
  };

  for (let at = source.indexOf('<'), after = 0; at >= 0; at = source.indexOf('<', after)) {
    const wanted = !ignored && TEXT.has(open[open.length - 1]);
    if (wanted) text += source.slice(after, at);
    const markup = source[at + 1] === '!';
    if (markup && source.startsWith('<![CDATA[', at)) {
      const close = find(source, ']]>', at);
      if (wanted) text += source.slice(at + 9, close).replace(/&/g, '&amp;');
      after = close + 3;
    } else if (markup && source.startsWith('<!--', at)) after = find(source, '-->', at) + 3;
    else {
      const close = tagEnd(source, at), tag = source.slice(at + 1, close);
      if (close === source.length) break;
      after = close + 1;
      if (markup || tag[0] === '?') continue;
      const name = /^\/?(?:[^\s:/]*:)?([^\s/]*)/.exec(tag)![1];
      if (tag[0] !== '/') start(name, tag);
      if (tag[0] === '/' || tag[tag.length - 1] === '/') end(name);
    }
  }
  if (!isGpx) throw new Error('This is not a GPX file');
  // The line a file was cut off in is still a line.
  end('trk');
  end('rte');
  if (!gpx.lines.length && !gpx.places.length) throw new Error('This GPX file has no track, route or place');
  return gpx;
}

const valid = ([lon, lat]: LngLat) => Math.abs(lat) <= 90 && Math.abs(lon) <= 180 && (lat !== 0 || lon !== 0);

function split(line: GpxLine | null): void {
  if (!line || !line.points.length) return;
  const { points, breaks } = line;
  if (breaks[breaks.length - 1] !== points.length) breaks.push(points.length);
}

/** Where `mark` is, or the end of the file. */
function find(source: string, mark: string, from: number): number {
  const at = source.indexOf(mark, from);
  return at < 0 ? source.length : at;
}

/** The tag's closing bracket, past any in an attribute's quotes. */
function tagEnd(source: string, from: number): number {
  let end = find(source, '>', from);
  for (let at = from; ;) {
    const quote = /["']/.exec(source.slice(at, end));
    if (!quote) return end;
    const close = find(source, quote[0], at + quote.index + 1);
    if (close > end) end = find(source, '>', close);
    at = close + 1;
  }
}

const ATTRIBUTE = {
  lat: /\slat\s*=\s*["']\s*([^"'\s]+)/,
  lon: /\slon\s*=\s*["']\s*([^"'\s]+)/,
};
const position = (tag: string): LngLat => [attribute(tag, 'lon'), attribute(tag, 'lat')];
function attribute(tag: string, name: 'lat' | 'lon'): number {
  const found = ATTRIBUTE[name].exec(tag);
  return found ? +found[1] : NaN;
}

const ENTITIES: { [name: string]: string } = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'" };
function unescape(text: string): string {
  return text.indexOf('&') < 0 ? text : text.replace(/&(?:#x([\da-f]+)|#(\d+)|(\w+));/gi, (whole, hex, decimal, name) => {
    if (name) return ENTITIES[name] ?? whole;
    const code = hex ? parseInt(hex, 16) : +decimal;
    return code <= 0x10ffff ? String.fromCodePoint(code) : '';
  });
}

/** A fix of a recorded walk. `time` is in milliseconds since 1970, or null. */
export interface Fix extends GpxPoint { time: number | null }

/** A GPX 1.1 track. It starts a new segment at each of `breaks`. */
export function writeGpx(name: string, fixes: Fix[], breaks: number[] = []): string {
  const out = ['<?xml version="1.0" encoding="UTF-8"?>\n'
    + '<gpx version="1.1" creator="Bushline" xmlns="http://www.topografix.com/GPX/1/1">'
    + `<trk><name>${escape(name)}</name><trkseg>`];
  const splits = new Set(breaks);
  fixes.forEach(({ at: [lon, lat], height, time }, i) => {
    if (i && splits.has(i)) out.push('</trkseg><trkseg>');
    out.push(`\n<trkpt lat="${lat.toFixed(6)}" lon="${lon.toFixed(6)}">`,
      height === null ? '' : `<ele>${Math.round(height * 10) / 10}</ele>`,
      time === null ? '' : `<time>${new Date(time).toISOString()}</time>`, '</trkpt>');
  });
  out.push('</trkseg></trk></gpx>\n');
  return out.join('');
}

const escape = (text: string) => text.replace(/[\u0000-\u001f]/g, ' ').replace(/&/g, '&amp;')
  .replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
