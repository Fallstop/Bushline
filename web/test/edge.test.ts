import test from 'node:test';
import assert from 'node:assert/strict';
import edge from '../worker/index.ts';

const origin = 'https://origin.example';
const url = 'https://bushline.test';
const env = { ORIGIN: origin, ASSETS: { fetch() { throw Error('unexpected static request'); } } };
const idle = { waitUntil() { throw Error('unexpected cache write'); } };
const request = (path: string, headers?: HeadersInit) => new Request(url + path, { headers });

test('the edge requests long caching only for successful immutable responses', async (t) => {
  const calls = [];
  t.mock.method(globalThis, 'fetch', async (input, init) => {
    calls.push({ path: String(input), cf: init.cf });
    return new Response(null, { status: 503 });
  });
  for (const path of ['/v1/i/' + 'a'.repeat(64) + '/138', '/v1/r/r/layers/osm.json', '/v1/o/o.pmtiles']) {
    const res = await edge.fetch(request(path), env, idle);
    assert.equal(res.status, 503);
    assert.deepEqual(calls.at(-1), { path: origin + path,
      cf: { cacheEverything: true, cacheTtlByStatus: { '200-299': 31536000, '400-599': 0 } } });
  }
  for (const path of ['/v1/release', '/v1/live/doc-alerts.json', '/topo/network.json', '/v1/o/o.pmtiles?x']) {
    await edge.fetch(request(path), env, idle);
    assert.equal(calls.at(-1).cf, undefined);
  }
});

test('PMTiles windows preserve exact conditional ranges and never request the entire archive for caching', async (t) => {
  t.mock.method(globalThis, 'fetch', async (input, init) => {
    assert.equal(String(input), origin + '/v1/o/o.pmtiles');
    assert.equal(init.cf, undefined);
    assert.equal(init.headers.get('range'), 'bytes=1-3');
    assert.equal(init.headers.get('if-match'), '"sha256-valid"');
    return new Response('abc', {status:206, headers:{'content-range':'bytes 1-3/21',etag:'"sha256-valid"'}});
  });
  const res = await edge.fetch(request('/v1/o/o.pmtiles', {Range:'bytes=1-3','If-Match':'"sha256-valid"'}),env,idle);
  assert.equal(res.status,206);
  assert.equal(res.headers.get('etag'),'"sha256-valid"');
  assert.equal(res.headers.get('content-range'),'bytes 1-3/21');
  assert.equal(await res.text(), 'abc');
});

test('Topo and network cache hits restore 206, bypass preconditions and ignore incorrect slices', async (t) => {
  const records = new Map<string, Response>();
  const pending = [];
  const ctx = { waitUntil: p => pending.push(p) };
  const original = Object.getOwnPropertyDescriptor(globalThis,'caches');
  Object.defineProperty(globalThis,'caches',{ configurable:true, value:{ default: {
    async match(key) { return records.get(key.url)?.clone(); },
    async put(key, value) { records.set(key.url,value); },
  } } });
  t.after(() => {
    if (original) Object.defineProperty(globalThis,'caches',original);
    else Reflect.deleteProperty(globalThis,'caches');
  });
  let calls = 0;
  t.mock.method(globalThis,'fetch',async (input, init) => {
    calls++;
    if (init.headers.has('if-match')) return new Response(null, {status:412});
    const range = init.headers.get('range');
    const wrong = range === 'bytes=7-9';
    return new Response('abc', {status:206, headers:{
      'content-range': wrong ? 'bytes 2-4/100' : 'bytes ' + range.substring(6) + '/100',
      'content-length': range === 'bytes=4-6' ? '2' : '3',
    }});
  });
  for (const ext of ['tpk','tnk']) {
    const key = '/topo/one.' + ext;
    const read = (range: string, conditions = {}) => edge.fetch(request(key, {range,...conditions}),env,ctx);
    const before = calls;
    for (let n=0; n<2; n++) {
      const res = await read('bytes=1-3');
      assert.equal(res.status,206);
      assert.equal(res.headers.get('content-range'),'bytes 1-3/100');
      assert.equal(res.headers.has('x-content-range'),false);
      assert.equal(await res.text(),'abc');
      await Promise.all(pending);
    }
    assert.equal(calls-before,1);
    assert.equal((await read('bytes=1-3',{'if-match':'"stale"'})).status,412);
    for (const range of ['bytes=4-6','bytes=7-9']) await (await read(range)).text();
    assert.equal([...records.keys()].filter(k => k.startsWith(url + key)).length,1);
    assert.equal(records.get(url + key + '?bytes=1-3')?.status,200);
  }
});

test('a hashed asset that is not there is a 404 nobody keeps, not the app\'s page', async () => {
  const kept = 'public, max-age=31536000, immutable';
  const files = new Map([['/assets/app-1.js', 'app'], ['/assets/app-1.js.br', 'small'], ['/assets/old-1.wasm', 'module']]);
  const assets = { ORIGIN: origin, ASSETS: { async fetch(req) {
    const body = files.get(new URL(req.url).pathname);
    const type = body == null ? 'text/html; charset=utf-8' : 'application/octet-stream';
    return new Response(body ?? '<!doctype html>', { headers: { 'Content-Type': type, 'Cache-Control': kept } });
  } } };
  const get = (path: string, encoding: string) => edge.fetch(request(path, { 'Accept-Encoding': encoding }), assets, idle);
  for (const encoding of ['gzip', 'gzip, br']) {
    for (const path of ['/assets/app-2.js', '/assets/topo-2.wasm', '/assets/app-2.css']) {
      const res = await get(path, encoding);
      assert.equal(res.status, 404);
      assert.equal(res.headers.get('cache-control'), 'no-store');
    }
    const res = await get('/assets/old-1.wasm', encoding);
    assert.equal(await res.text(), 'module');
    assert.equal(res.headers.get('cache-control'), kept);
  }
});
