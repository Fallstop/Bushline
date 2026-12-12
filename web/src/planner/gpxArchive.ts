import { writeGpx } from './gpx.ts';
import type { IndexRow, Place, Track } from './model.ts';

// Match Android's GpxArchive. A separate GPX per line keeps names, gaps and
// numbered route points together. Even long, escaped notes fit in each group.
export const placesPerFile = 500;
export const archiveCount = (lines: number, places: number) => lines + Math.ceil(places / placesPerFile);

function filename(kind: string, n: number, label = '') {
  const name = Array.from(label.replace(/[^\p{L}\p{M}\p{N} _-]/gu, '').trim()).slice(0, 60).join('');
  return kind + '-' + String(n).padStart(3, '0') + (name ? '-' + name : '') + '.gpx';
}

// A standard ZIP with UTF-8 filenames and raw DEFLATE streams. CompressionStream
// provides both the compressed bytes and the CRC32 in its gzip trailer. Slicing
// the Blob avoids keeping a second copy of a long track in the worker heap.
class Zip {
  private entries: BlobPart[] = [];
  private directory: BlobPart[] = [];
  private offset = 0;
  private count = 0;
  private date = new Date();

  async add(title: string, file: Blob) {
    const compressed = await new Response(file.stream().pipeThrough(new CompressionStream('gzip'))).blob();
    const header = new DataView(await compressed.slice(0,10).arrayBuffer());
    const trailer = new DataView(await compressed.slice(-8).arrayBuffer());
    if (header.getUint32(0) !== 0x1f8b0800 || trailer.getUint32(4,true) !== file.size) throw new Error('Unexpected gzip format');
    const data = compressed.slice(10,-8);
    const name = new TextEncoder().encode(title);
    if (this.count >= 65534 || this.offset + data.size + 30 + name.length >= 0xffffffff)
      throw new RangeError('This export is too large. Choose fewer groups.');
    const added = this.date;
    // Fields shared by the local file header and its central directory record.
    const fields = new DataView(new ArrayBuffer(26));
    fields.setUint16(0,20,true);
    fields.setUint16(2,0x800,true);
    fields.setUint16(4,8,true);
    fields.setUint16(6,(added.getHours()<<11) | (added.getMinutes()<<5) | (added.getSeconds()>>1),true);
    fields.setUint16(8,((added.getFullYear()-1980)<<9) | ((added.getMonth()+1)<<5) | added.getDate(),true);
    fields.setUint32(10,trailer.getUint32(0,true),true);
    fields.setUint32(14,data.size,true);
    fields.setUint32(18,file.size,true);
    fields.setUint16(22,name.length,true);
    const local = new Uint8Array(30), central = new Uint8Array(46);
    new DataView(local.buffer).setUint32(0,0x04034b50,true);
    local.set(new Uint8Array(fields.buffer),4);
    const record = new DataView(central.buffer);
    record.setUint32(0,0x02014b50,true);
    record.setUint16(4,20,true);
    central.set(new Uint8Array(fields.buffer),6);
    record.setUint32(42,this.offset,true);
    this.entries.push(local,name,data);
    this.directory.push(central,name);
    this.offset += local.length + name.length + data.size;
    this.count++;
  }

  finish() {
    if (!this.count) throw new Error('Nothing to export');
    const directory = new Blob(this.directory);
    const end = new DataView(new ArrayBuffer(22));
    end.setUint32(0,0x06054b50,true);
    end.setUint16(8,this.count,true);
    end.setUint16(10,this.count,true);
    end.setUint32(12,directory.size,true);
    end.setUint32(16,this.offset,true);
    return new Blob([...this.entries,directory,end.buffer], { type: 'application/zip' });
  }
}

export async function exportArchive(rows: IndexRow[], open: (id: string) => Promise<Track>, progress: (n: number) => void) {
  const zip = new Zip();
  const places: Place[] = [];
  let routes = 0, walks = 0, done = 0;
  for (const row of rows) {
    if (row.type === 'place') { places.push(row); continue; }
    const line = await open(row.id);
    if (line.updated !== row.updated || line.id !== row.id) throw new Error('Library changed');
    const key = line.walk ? filename('Walk', ++walks, row.name) : filename('Route', ++routes, row.name);
    await zip.add(key,writeGpx(line));
    progress(++done);
  }
  for (let i = 0; i < places.length; i += placesPerFile) {
    await zip.add(filename('Places', i / placesPerFile + 1),writeGpx(places.slice(i,i+placesPerFile)));
    progress(++done);
  }
  return zip.finish();
}
