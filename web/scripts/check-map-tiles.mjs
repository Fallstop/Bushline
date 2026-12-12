// Compare the actual browser window planner and PMTiles reader with the
// independent release reader. Optionally pass an Android receipt and area record.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { open, readFile } from 'node:fs/promises';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { boundsOf } from '../src/lib/walkGeometry.ts';
import { addresses, groupTiles, planLayer, payloads, layerBytes } from '../src/offline/layers.ts';
import { locate, tileId, inflate } from '../src/offline/pmtiles.ts';

const root = process.env.BUSHLINE_TILES ?? join(homedir(),'.local/share/bushline/tiles');
const json = async path => JSON.parse(await readFile(path, 'utf8'));
const { release } = await json(join(root,'current.json'));
const source = join(root,'releases',release,'layers');
const receipt = process.argv[2] && await json(process.argv[2]);
// The receipt describes installed objects. Its coverage polygon lives in the
// separate record. The default is a fixed Wellington view for a standalone run.
const area = process.argv[3] && await json(process.argv[3]);
if (area) {
  assert.ok(area.id && receipt?.packId === area.id, 'Receipt and record have different area IDs');
  assert.ok(Array.isArray(area.ring) && area.ring.length >= 3 &&
    area.ring.every(p => Array.isArray(p) && p.length === 2 && p.every(Number.isFinite)), 'Invalid Android area ring');
  assert.ok(receipt?.tileSets?.some(set => ['osm','satellite','aerial'].includes(set.layer)),
    'No street or imagery tile set in the Android receipt');
}
const bounds = area ? boundsOf([area.ring]) : [174.76869025572137,-41.28911323350477,174.80057022427638,-41.262057721388814];
const signal = new AbortController().signal;
const sha = bytes => createHash('sha256').update(new Uint8Array(bytes)).digest('hex');

const oracle = `
import json, sys, hashlib
from pathlib import Path
sys.path.insert(0,'../tooling/maps')
from release_tile import read_tile
store, release, name = sys.argv[1:]
def digest(p):
    b = read_tile(Path(store),release,name,*p,raw=True)
    return hashlib.sha256(b).hexdigest() if b else None
json.dump([digest(p) for p in json.load(sys.stdin)],sys.stdout)
`;
for (const name of ['osm','satellite','aerial']) {
  const saved = receipt?.tileSets.find(s => s.layer === name);
  if (area && !saved) continue;
  const layer = await json(join(source,name+'.json'));
  const set = await json(join(source,name,'cells.json'));
  const tiles = addresses(name,layer,bounds,area?.ring);
  assert.ok(tiles?.length, name);
  const files = new Map();
  let indexBytes = 0;
  async function read({sha256,bytes},offset,n) {
    if (!files.has(sha256)) files.set(sha256,open(join(root,'objects',sha256+'.pmtiles')));
    const f = await files.get(sha256);
    assert.ok(offset >= 0 && offset + n <= bytes);
    const buffer = new Uint8Array(n);
    assert.equal((await f.read(buffer,0,n,offset)).bytesRead,n);
    indexBytes += n;
    return buffer.buffer;
  }
  try {
    const result = await planLayer(name,release,layer,set,tiles,signal,(...args) => locate(...args,read));
    const lookup = new Map();
    const blocks = new Map();
    const groups = groupTiles(layer,set,tiles);
    const indexSize = indexBytes;
    for (const sheet of result.sheets) for (const [id,off,n] of sheet.tiles) {
      const raw = await read(sheet,off,n);
      if (name === 'osm') assert.ok((await inflate(raw)).byteLength);
      assert.ok(!lookup.has(id));
      lookup.set(id,sha(raw));
      blocks.set(id,{ archive: sheet.sha256, size: sheet.bytes, off, n });
    }
    const expected = JSON.parse(execFileSync(process.env.BUSHLINE_TEST_PYTHON ?? 'python3',
      ['-c',oracle,root,release,name],{input:JSON.stringify(tiles)}));
    assert.equal(tiles.length,expected.length);
    tiles.forEach((t,i) => assert.equal(lookup.get(tileId(...t)) ?? null,expected[i],name+' '+t));
    if (process.env.BUSHLINE_TEST_ORIGIN) {
      const pages = new Map();
      let wire = 0, verified = 0;
      for (const group of groups) for (const id of group.ids) {
        const page = Math.floor(id/64);
        const url = process.env.BUSHLINE_TEST_ORIGIN+'/v1/i/'+group.sha256+'/'+page;
        if (!pages.has(url)) {
          const response = await fetch(url);
          assert.equal(response.status,200);
          const data = Buffer.from(await response.arrayBuffer());
          assert.equal(response.headers.get('etag'),'"sha256-'+sha(data)+'"');
          assert.equal(data.subarray(0,68).toString(),'BTI1'+group.sha256);
          assert.equal(Number(data.readBigUInt64LE(68)),page);
          const mask = data.readBigUInt64LE(76);
          let at = 84;
          const records = new Map();
          for (let k = 0; k < 64; k++) if (mask & (1n<<BigInt(k))) {
            records.set(page*64+k,[Number(data.readBigUInt64LE(at)),data.readUInt32LE(at+8),data.subarray(at+12,at+44).toString('hex')]);
            at += 44;
          }
          assert.equal(data.length,at);
          wire += data.length;
          pages.set(url,records);
        }
        const returned = pages.get(url).get(id);
        const block = blocks.get(id);
        if (block) assert.equal(group.sha256,block.archive);
        assert.deepEqual(returned,block && [block.off,block.n,lookup.get(id)]);
        if (block) verified++;
      }
      assert.equal(verified,lookup.size);
      console.log('Rust server',name,pages.size,'pages,',wire,'bytes,',verified,'verified addresses and hashes');
    }
    if (saved) {
      assert.equal(saved.release,release);
      // Android records every address with a parent, even a 204 response.
      const remaining = new Set(groups.flatMap(group => group.ids));
      for (const [z,x,y,...meta] of saved.tiles) {
        const id = tileId(z,x,y);
        const label = name+' Android '+[z,x,y];
        assert.ok(remaining.delete(id),label+' duplicate or outside the area');
        const block = blocks.get(id);
        const bytes = block ? [lookup.get(id),block.n] : [];
        if (meta.length === 5) {
          assert.equal(saved.archives[meta[2]],block?.archive,label+' parent');
          bytes.push(meta[2],block?.size,block?.off);
        }
        assert.deepEqual(meta,bytes,label);
      }
      assert.equal(remaining.size,0,name+' missing Android addresses. Supply the matching area record after the receipt.');
    }
    console.log(name, lookup.size, 'matched tiles,', indexSize, 'index bytes,', layerBytes(payloads([result])), 'unique payload bytes of',
      result.sheets.reduce((total,c) => total + c.bytes,0),'archive bytes including tile borders',saved ? '(Android matched)' : '');
  } finally {
    await Promise.all([...files.values()].map(async file => (await file).close()));
  }
}
