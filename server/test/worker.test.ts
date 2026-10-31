import { env, exports } from 'cloudflare:workers';
import { beforeEach, expect, it } from 'vitest';
import { sha256, type Env } from '../src/index';
import { etag } from '../src/http';
import { MAX_METADATA_BYTES, type Catalogue, type HostedManifest } from '../src/schema';

const bucket = (env as unknown as Env).MAPS;
const data = Uint8Array.from({ length: 100003 }, (_, i) => (i * 31 + (i >> 8)) % 256);
let hash: string;
let path: string;
let catalogue: Catalogue;
let manifest: HostedManifest;
const get = (url = path, headers: Record<string, string> = {}, method = 'GET') =>
  exports.default.fetch(`https://maps.test${url}`, { method, headers });
async function saveCatalogue() { await bucket.put('catalogue/v1.json', JSON.stringify(catalogue)); }
beforeEach(async () => {
  hash = await sha256(data);
  path = `/objects/${hash}.pmtiles`;
  await bucket.put(path.slice(1), data);
  const component = { id: 'vector', format: 'pmtiles', bytes: data.length, sha256: hash, url: path };
  manifest = {
    schemaVersion: 1, packId: 'test', revision: 'r1', fixtureManifestSha256: 'a'.repeat(64),
    fixture: { manifestVersion: 1, packId: 'test', revision: 'r1', integrationReady: false,
      dependencies: { status: 'missing' }, sources: [{ sourceSha256: 'b'.repeat(64) }],
      components: [{ ...component, url: undefined, localPath: `data${path}` }] },
    components: [component], delivery: { mode: 'same-origin-objects', hosted: true },
  };
  const body = new TextEncoder().encode(JSON.stringify(manifest));
  const manifestHash = await sha256(body);
  catalogue = { schemaVersion: 1,
    packs: [{ packId: 'test', revision: 'r1', sha256: manifestHash, bytes: body.length, url: '/v1/packs/test/r1/manifest.json' }],
    objects: [{ url: path, sha256: hash, bytes: data.length }],
  };
  await bucket.put(`manifests/${manifestHash}.json`, body);
  await saveCatalogue();
});
it('streams full bytes with hash identity independent of R2 ETag', async () => {
  const r = await get();
  expect(r.status).toBe(200);
  expect(r.headers.get('ETag')).toBe(etag(hash));
  expect(r.headers.get('ETag')).not.toBe((await bucket.head(path.slice(1)))!.httpEtag);
  expect(r.headers.get('Content-Length')).toBe(String(data.length));
  expect(r.headers.get('Accept-Ranges')).toBe('bytes');
  expect(r.headers.get('Content-Encoding')).toBeNull();
  expect(new Uint8Array(await r.arrayBuffer())).toEqual(data);
});
it.each([
  ['bytes=113-1024', 113, 1025], ['bytes=100000-', 100000, 100003],
  ['bytes=-3', 100000, 100003], ['bytes=100000-999999', 100000, 100003],
  ['bytes=-999999', 0, 100003], ['bytes=0-0', 0, 1],
])('serves exact offsets for %s', async (range, start, end) => {
  const r = await get(path, { Range: range });
  expect(r.status).toBe(206);
  expect(r.headers.get('Content-Range')).toBe(`bytes ${start}-${end - 1}/${data.length}`);
  expect(r.headers.get('Content-Length')).toBe(String(end - start));
  expect(new Uint8Array(await r.arrayBuffer())).toEqual(data.slice(start, end));
});
it.each(['bytes=100003-', 'bytes=99999999999999999999999-', 'bytes=-0'])('rejects unsatisfiable %s', async range => {
  const r = await get(path, { Range: range });
  expect(r.status).toBe(416);
  expect(r.headers.get('Content-Range')).toBe(`bytes */${data.length}`);
  expect((await r.arrayBuffer()).byteLength).toBe(0);
});
it.each(['bytes=0-1,3-5', 'bytes=nope', 'items=0-1', 'bytes=5-2', 'bytes=-'])('ignores malformed/unsupported %s safely', async range => {
  const r = await get(path, { Range: range });
  expect(r.status).toBe(200);
  expect(r.headers.get('Content-Range')).toBeNull();
  expect(new Uint8Array(await r.arrayBuffer())).toEqual(data);
});
it.each(['"different"', 'W/"sha256-placeholder"', 'Wed, 21 Oct 2037 07:28:00 GMT'])('If-Range mismatch %s returns full body', async validator => {
  const r = await get(path, { Range: 'bytes=7-', 'If-Range': validator });
  expect(r.status).toBe(200);
  expect(new Uint8Array(await r.arrayBuffer())).toEqual(data);
});
it('strong If-Range matches; weak identical does not', async () => {
  const r = await get(path, { Range: 'bytes=7-', 'If-Range': etag(hash) });
  expect(r.status).toBe(206);
  expect(new Uint8Array(await r.arrayBuffer())).toEqual(data.slice(7));
  const weak = await get(path, { Range: 'bytes=7-', 'If-Range': `W/${etag(hash)}` });
  expect(weak.status).toBe(200);
  await weak.arrayBuffer();
});
it('HEAD ignores ranges and has full headers but no body', async () => {
  const r = await get(path, { Range: 'bytes=1-3' }, 'HEAD');
  expect(r.status).toBe(200);
  expect(r.headers.get('Content-Length')).toBe(String(data.length));
  expect(r.headers.get('Content-Range')).toBeNull();
  expect((await r.arrayBuffer()).byteLength).toBe(0);
});
it('supports preconditions before ranges and strong If-Match', async () => {
  for (const method of ['GET', 'HEAD']) {
    const r = await get(path, { 'If-None-Match': `"other", W/${etag(hash)}`, Range: 'bytes=9999999-' }, method);
    expect(r.status).toBe(304);
    expect(r.headers.get('Content-Length')).toBeNull();
    expect(r.headers.get('Cache-Control')).not.toContain('no-store');
    expect((await r.arrayBuffer()).byteLength).toBe(0);
  }
  expect((await get(path, { 'If-Match': `W/${etag(hash)}`, 'If-None-Match': '*' })).status).toBe(412);
  expect((await get(path, { 'If-None-Match': '*' })).status).toBe(304);
  const good = await get(path, { 'If-Match': etag(hash), 'If-Modified-Since': 'Wed, 21 Oct 2037 07:28:00 GMT' });
  expect(good.status).toBe(200);
  await good.arrayBuffer();
});
it('reconstructs an interrupted download from resumed ranges with matching SHA256', async () => {
  const chunks: Uint8Array[] = [];
  for (let offset = 0; offset < data.length; offset += 16381) {
    const r = await get(path, { Range: `bytes=${offset}-${Math.min(offset + 16380, data.length - 1)}`, 'If-Range': etag(hash) });
    expect(r.status).toBe(206);
    expect(r.headers.get('Content-Range')).toMatch(new RegExp(`^bytes ${offset}-`));
    chunks.push(new Uint8Array(await r.arrayBuffer()));
  }
  const reconstructed = new Uint8Array(data.length);
  let offset = 0;
  for (const chunk of chunks) { reconstructed.set(chunk, offset); offset += chunk.length; }
  expect(offset).toBe(data.length);
  expect(await sha256(reconstructed)).toBe(hash);
});
it('returns 404 for missing/unpublished objects and private paths; no proxy or listing', async () => {
  await bucket.put(`objects/${'c'.repeat(64)}.json`, '{}');
  for (const url of [`/objects/${'c'.repeat(64)}.json`, '/catalogue/v1.json', '/objects/', `${path}?url=https://example.com`, '/objects/%2fsecret', '/v1/packs/unknown/r1/manifest.json']) {
    expect((await get(url)).status).toBe(404);
  }
  await bucket.delete(path.slice(1));
  expect((await get()).status).toBe(404);
  expect((await get(path, {}, 'HEAD')).status).toBe(404);
  expect((await get(path, {}, 'PUT')).status).toBe(405);
});
it('serves bounded manifests, retained provenance and same-origin references with conditional caching', async () => {
  const r = await get(catalogue.packs[0].url);
  expect(r.status).toBe(200);
  const m = await r.json() as HostedManifest;
  expect(m.fixture.integrationReady).toBe(false);
  expect(m.fixture.sources).toEqual(manifest.fixture.sources);
  expect(m.components[0].url).toBe(path);
  expect(m.components[0]).not.toHaveProperty('localPath');
  expect((await get(catalogue.packs[0].url, { 'If-None-Match': r.headers.get('ETag')! })).status).toBe(304);
  const cat = await get('/v1/catalogue');
  expect(cat.headers.get('Cache-Control')).toContain('must-revalidate');
  await cat.arrayBuffer();
  expect((await get('/v1/catalogue', { 'If-None-Match': cat.headers.get('ETag')! })).status).toBe(304);
  const head = await get(catalogue.packs[0].url, {}, 'HEAD');
  expect(head.headers.get('Content-Length')).toBe(String(catalogue.packs[0].bytes));
  expect(await head.text()).toBe('');
});
it('fails closed on corrupted/oversize metadata and size mismatch', async () => {
  await bucket.put(path.slice(1), 'short');
  expect((await get()).status).toBe(503);
  await bucket.put(`manifests/${catalogue.packs[0].sha256}.json`, '{}');
  expect((await get(catalogue.packs[0].url)).status).toBe(503);
  await bucket.put('catalogue/v1.json', ' '.repeat(MAX_METADATA_BYTES + 1));
  expect((await get('/v1/catalogue')).status).toBe(503);
});
it('rejects manifest references not present in published catalogue', async () => {
  catalogue.objects = [];
  await saveCatalogue();
  expect((await get(catalogue.packs[0].url)).status).toBe(503);
});
it('handles a zero-length object without a bogus range', async () => {
  const sha = await sha256(new Uint8Array());
  const url = `/objects/${sha}.txt`;
  await bucket.put(url.slice(1), '');
  catalogue.objects.push({ url, sha256: sha, bytes: 0 });
  await saveCatalogue();
  const full = await get(url);
  expect(full.status).toBe(200);
  expect(await full.text()).toBe('');
  expect((await get(url, { Range: 'bytes=0-' })).status).toBe(416);
});
