import assert from 'node:assert/strict';
import { after, beforeEach, test } from 'node:test';
import { createHash } from 'node:crypto';
import { existsSync, readFileSync } from 'node:fs';
import { gzipSync, zstdCompressSync } from 'node:zlib';
import type { DatasetFile } from '../src/lib/api.ts';

const wasm = new URL('../src/topo/pkg/topo_unpack_bg.wasm', import.meta.url);
const skip = existsSync(wasm) ? false : 'build pnpm topo first';
if (!skip) await (await import('../src/topo/pkg/topo_unpack.js')).load(readFileSync(wasm));
const { datasetBody, zstdUrl } = skip ? {} as typeof import('../src/lib/api.ts') : await import('../src/lib/api.ts');

const hash = (b: Uint8Array) => createHash('sha256').update(b).digest('hex');
const plain = Buffer.from(JSON.stringify(Array.from({ length: 40000 }, (_, i) => ({ id: i * 7919 % 104729, name: 'Whare ' + i }))));
const gz = gzipSync(plain), zst = zstdCompressSync(plain);
const file: DatasetFile = {
  id: 'huts', url: `/v1/o/${hash(gz)}.geojson.gz`, sha256: hash(gz), bytes: gz.length,
  content: { sha256: hash(plain), bytes: plain.length }, features: 40000,
};

/** What the server has at an address: bytes, or a status, or nothing when it cannot be reached. */
let server: Map<string, Uint8Array | number>;
/** Addresses in the browser's cache, which the server is not asked for. */
let cached: Set<string>;
let asked: string[];
const real = globalThis.fetch;
after(() => { globalThis.fetch = real; });
beforeEach(() => {
  asked = [];
  cached = new Set();
  globalThis.fetch = async (input, init) => {
    const url = String(input), has = server.get(url);
    if (cached.has(url)) return new Response(gz);
    if (init?.cache === 'only-if-cached') throw TypeError('Failed to fetch');
    asked.push(url.slice(-3));
    if (has === undefined) throw TypeError('Failed to fetch');
    return typeof has === 'number' ? new Response(null, { status: has }) : new Response(Uint8Array.from(has));
  };
});
const body = async () => Buffer.from(await datasetBody(file));

test('a dataset file is read as zstd, without its gzip', { skip }, async () => {
  server = new Map([[zstdUrl(file), zst], [file.url, gz]]);
  assert.ok(plain.equals(await body()));
  assert.deepEqual(asked, ['zst']);
});

test('a server without the zstd file is asked for the gzip', { skip }, async () => {
  server = new Map<string, Uint8Array | number>([[zstdUrl(file), 404], [file.url, gz]]);
  assert.ok(plain.equals(await body()));
  assert.deepEqual(asked, ['zst', '.gz']);
});

test('a browser that cannot run the decoder asks for the gzip alone', { skip }, async (t) => {
  server = new Map([[zstdUrl(file), zst], [file.url, gz]]);
  t.mock.method(WebAssembly, 'validate', () => false);
  assert.ok(plain.equals(await body()));
  assert.deepEqual(asked, ['.gz']);
});

test('a gzip that the browser has is not fetched again as zstd', { skip }, async () => {
  server = new Map([[zstdUrl(file), zst], [file.url, gz]]);
  cached.add(file.url);
  assert.ok(plain.equals(await body()));
  assert.deepEqual(asked, []);
});

test('a failure is one failed request, not a second download', { skip }, async () => {
  for (const answer of [undefined, 503]) {
    asked = [];
    server = new Map<string, Uint8Array | number>([[file.url, gz]]);
    if (answer) server.set(zstdUrl(file), answer);
    await assert.rejects(body());
    assert.deepEqual(asked, ['zst']);
  }
});

test('zstd that holds something else, more or less is refused', { skip }, async () => {
  const other = Buffer.from(plain);
  other[100] ^= 1;
  for (const wrong of [other, plain.subarray(1), Buffer.concat([plain, Buffer.from(' ')]), Buffer.alloc(100_000_000)]) {
    server = new Map([[zstdUrl(file), zstdCompressSync(wrong)], [file.url, gz]]);
    await assert.rejects(body(), Error);
  }
  for (const cut of [zst.subarray(0, 1000), zst.subarray(0, -1), Buffer.from('<html>'), Buffer.alloc(0)]) {
    server = new Map([[zstdUrl(file), cut], [file.url, gz]]);
    await assert.rejects(body(), Error);
  }
});

test('files that come together are each read, whatever one of them holds', { skip }, async () => {
  const damaged = Uint8Array.from(zst).fill(0, 5000, 6000), answers = [zst, damaged, zst, zst.subarray(0, 1000), zst];
  server = new Map();
  server.get = (url) => url === zstdUrl(file) ? answers.shift() : undefined;
  const got = await Promise.allSettled(Array.from(answers, body));
  assert.deepEqual(got.map((r) => r.status === 'fulfilled' && plain.equals(r.value)), [true, false, true, false, true]);
});
