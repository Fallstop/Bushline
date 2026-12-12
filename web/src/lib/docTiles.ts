import type { Listed } from './docIndex';
import type { DocKind } from './types';
import { coordinateScale, type LineBuffer } from './lineBuffer.ts';

// Same projection, gutter and MVT schema as DocTileGrid and DocMvt on Android.
// A row spans a z9 tile. Each part has one coordinate buffer shared across rows.
const world = 1 << 29, rowShift = 20, extent = 8192, gutter = extent / 4;
const low = -gutter, high = extent + gutter;
const classes = ['walk', 'tramp', 'route'];
const easy = ['Easy access (wheelchair)', 'Short walk', 'Walking track', 'Great walk/easy tramping track'];

type Shape = {
  asset: string; name: string; grade: number; closed: boolean;
  west: number; north: number; east: number; south: number; xy: Int32Array;
};

export class DocTiles {
  private readonly rows: Shape[][] = [];
  private readonly name: string;
  private readonly points: boolean;

  constructor(kind: DocKind, features: Iterable<Listed>) {
    this.name = 'doc-' + kind;
    this.points = kind !== 'tracks';
    // The same stacking order as Android when two tracks overlap.
    const source = this.points ? features : Array.from(features).sort((a,b) => {
      const x = a.properties.name.toLowerCase(), y = b.properties.name.toLowerCase();
      return x === y ? 0 : x < y ? -1 : 1;
    });
    for (const {line, at, properties:p} of source) {
      const cat = p.characteristics?.WEB_CATEGORY_TRACK?.find(v => v != null);
      const grade = cat === 'Route' ? 2 : cat && easy.includes(cat) ? 0 : 1;
      const status = p.characteristics?.USER_STATUS?.find(v => v != null)?.trim().toUpperCase();
      const closed = status === 'CLSD' || status === 'CLOSED';
      const a = line ?? new Float64Array([1, at[0], at[1]]);
      for (let i=0; i<a.length;) {
        const n = a[i++], end = i + n*2;
        if (n >= (this.points ? 1 : 2)) {
          const s = {asset:p.assetId, name:p.name, grade, closed, ...project(a,i,end)};
          for (let r=s.north >> rowShift; r <= s.south >> rowShift; r++) (this.rows[r] ??= []).push(s);
        }
        i = end;
      }
    }
  }

  /** Returned storage belongs to the caller and can be transferred directly to MapLibre. */
  tile(z: number, x: number, y: number): ArrayBuffer {
    if (!(z >= 0 && z <= 14 && x >= 0 && x < 1 << z && y >= 0 && y < 1 << z)
      || (z|0) !== z || (x|0) !== x || (y|0) !== y) throw Error('Invalid DOC tile');
    const shift = 16 - z, half = 1 << (shift-1);
    const size = extent << shift, padding = gutter << shift;
    const left = x * size, top = y * size;
    const west = left-padding, east = left+size+padding;
    const north = Math.max(0,top-padding), south = Math.min(world-1,top+size+padding);
    const first = north >> rowShift;
    let out: Layer | undefined;
    for (let r=first; r <= south >> rowShift; r++) {
      const row = this.rows[r];
      if (!row) continue;
      for (const s of row) {
        if (r !== first && s.north >> rowShift < r) continue; // Already visited in an earlier row.
        if (s.south < north || s.north > south) continue;
        const wrap = s.east < west ? world : s.west > east ? -world : 0;
        if (s.east + wrap < west || s.west + wrap > east) continue;
        out ??= new Layer(this.name,this.points);
        out.add(s,wrap+half-left,half-top,shift);
      }
    }
    return out ? out.bytes() : new ArrayBuffer(0);
  }
}

function project(a: LineBuffer, start: number, end: number) {
  let west=Infinity, north=world, east=-Infinity, south=0;
  const xy = new Int32Array(end-start), scale = coordinateScale(a);
  for (let j=start; j<end; j+=2) {
    const i = j-start, lat = Math.min(85.051129,Math.max(-85.051129,a[j+1]/scale));
    let x = Math.round((a[j]/scale/360 + .5)*world);
    if (i) {
      const dx = x - xy[i-2];
      if (dx > world/2) x -= world;
      else if (dx < -world/2) x += world;
    }
    const y = Math.max(0,Math.min(world-1,Math.round((.5-Math.asinh(Math.tan(lat*Math.PI/180))/(2*Math.PI))*world)));
    xy[i] = x; xy[i+1] = y;
    west = Math.min(west,x); east = Math.max(east,x);
    north = Math.min(north,y); south = Math.max(south,y);
  }
  return { west, north, east, south, xy };
}

// MVT needs only unsigned varints and length-delimited fields here.
const utf8 = new TextEncoder();
class Bytes {
  private data = new Uint8Array(256);
  n = 0;
  private reserve(n: number) {
    if (this.n + n <= this.data.length) return;
    const data = new Uint8Array(Math.max(this.data.length*2, this.n+n));
    data.set(this.data);
    this.data = data;
  }
  uint(n: number) {
    this.reserve(5);
    while (n >= 128) {
      this.data[this.n++] = n | 128;
      n >>>= 7;
    }
    this.data[this.n++] = n;
  }
  field(id: number, value: string | Bytes) {
    const bytes = typeof value === 'string' ? utf8.encode(value) : value.data.subarray(0,value.n);
    this.uint(id*8+2);
    this.uint(bytes.length);
    this.reserve(bytes.length);
    this.data.set(bytes,this.n);
    this.n += bytes.length;
  }
  finish() { return this.data.slice(0,this.n).buffer; }
}

const delta = (v: number) => (v << 1) ^ (v >> 31);
class Layer {
  private readonly layer = new Bytes();
  private readonly tags = new Bytes();
  private readonly feature = new Bytes();
  private readonly geometry = new Bytes();
  private readonly points: boolean;
  private values = 0;
  private commands: number[] = [];
  private x = 0;
  private y = 0;
  private lineTo = 0;

  constructor(name: string, points: boolean) {
    this.points = points;
    const l = this.layer;
    l.field(1,name);
    l.uint(15*8); l.uint(2);
    l.uint(5*8); l.uint(extent);
    l.field(3,'assetId'); l.field(3,'name');
    if (!points) {
      l.field(3,'class'); l.field(3,'closed');
      for (const c of classes) this.value(c);
      this.feature.n = 0;
      this.feature.uint(7*8); this.feature.uint(1); // Boolean true
      l.field(4,this.feature);
      this.values++;
    }
  }

  private value(s: string) {
    this.feature.n = 0;
    this.feature.field(1,s);
    this.layer.field(4,this.feature);
    return this.values++;
  }

  add(s: Shape, dx: number, dy: number, shift: number) {
    const a = s.xy, g = this.geometry, f = this.feature, t = this.tags;
    let x = (a[0]+dx) >> shift, y = (a[1]+dy) >> shift;
    g.n = 0;
    if (this.points) {
      g.uint(9); g.uint(delta(x)); g.uint(delta(y));
    } else {
      this.x = this.y = this.commands.length = 0;
      for (let i=2; i<a.length; i+=2) {
        const u = (a[i]+dx) >> shift, v = (a[i+1]+dy) >> shift;
        this.edge(x,y,u,v);
        x = u; y = v;
      }
      if (!this.commands.length) return;
      for (const c of this.commands) g.uint(c);
    }
    t.n = 0;
    t.uint(0); t.uint(this.value(s.asset));
    t.uint(1); t.uint(this.value(s.name));
    if (!this.points) {
      t.uint(2); t.uint(s.grade);
      if (s.closed) { t.uint(3); t.uint(3); }
    }
    f.n = 0;
    f.field(2,t);
    f.uint(3*8); f.uint(this.points ? 1 : 2);
    f.field(4,g);
    this.layer.field(2,f);
  }

  /** Clip before encoding. A re-entry away from the last endpoint starts a new line. */
  private edge(x: number, y: number, u: number, v: number) {
    if (x < low && u < low || x > high && u > high || y < low && v < low || y > high && v > high) return;
    if (x < low || x > high || y < low || y > high || u < low || u > high || v < low || v > high) {
      const dx = u-x, dy = v-y;
      let from = 0, to = 1;
      if (dx) {
        const a = (low-x)/dx, b = (high-x)/dx;
        from = Math.max(from, Math.min(a,b));
        to = Math.min(to, Math.max(a,b));
      }
      if (dy) {
        const a = (low-y)/dy, b = (high-y)/dy;
        from = Math.max(from, Math.min(a,b));
        to = Math.min(to, Math.max(a,b));
      }
      if (from >= to) return;
      u = Math.round(x+to*dx); v = Math.round(y+to*dy);
      x = Math.round(x+from*dx); y = Math.round(y+from*dy);
    }
    if (u === x && v === y) return;
    const c = this.commands;
    if (!c.length || x !== this.x || y !== this.y) {
      c.push(9,delta(x-this.x),delta(y-this.y)); // MoveTo 1
      this.lineTo = c.length;
      c.push(2); // LineTo, with count filled as the path grows
    }
    c[this.lineTo] += 8;
    c.push(delta(u-x),delta(v-y));
    this.x = u; this.y = v;
  }

  bytes() {
    const tile = new Bytes();
    tile.field(3,this.layer);
    return tile.finish();
  }
}
