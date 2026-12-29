import * as api from '../lib/api';
import { parallel } from './elevation';
import { SHELL, type Area } from './catalog';

export const RECEIPT = '/_bushline/field-files';

export async function readKit(cache: Cache) {
  const receipt = await cache.match(RECEIPT);
  if (!receipt) return;
  const expected: unknown = await receipt.json().catch(() => undefined);
  if (Array.isArray(expected) && expected.includes('/') && expected.includes('/v1/release') &&
      expected.includes('/field-assets.json') && expected.every(path => typeof path === 'string' &&
        path.startsWith('/') && !path.startsWith('//'))) return expected as string[];
}

async function jsonResponse(data: unknown) {
  const bytes = new TextEncoder().encode(JSON.stringify(data));
  return new Response(bytes,{headers:{
    'content-type':'application/json','content-length':String(bytes.byteLength),
    'x-bushline-sha256':await api.sha256(bytes),
  }});
}

export async function hasKit() {
  if (!await caches.has(SHELL)) return false;
  const cache = await caches.open(SHELL);
  const expected = await readKit(cache);
  if (!expected) return false;
  const kept = new Set((await cache.keys()).map((key) => new URL(key.url).pathname));
  return kept.has('/') && expected.every((path) => kept.has(path));
}

/** A dataset's file has `packed` when it is kept as zstd. Its own hash is then known only once it is here. */
export interface Resource { url: string; bytes: number; sha256: string; packed?: api.DatasetFile }
export interface Kit {
  manifest: Resource[];
  files: Resource[];
  release: api.Release;
  need: Set<string>;
  bytes: number;
}

export async function registration() {
  if (!('serviceWorker' in navigator) || !('caches' in window) || !window.isSecureContext)
    throw Error('Saving maps requires a secure browser with offline storage enabled.');
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    await Promise.race([
      navigator.serviceWorker.register('/sw.js').then(() => navigator.serviceWorker.ready),
      new Promise<never>((_, reject) => {
        timer = setTimeout(() => reject(Error('Offline storage did not start. Check your browser settings and retry.')), 15000);
      }),
    ]);
  } finally { clearTimeout(timer); }
}

/** What to keep of a dataset's file: the gzip while a copy of it is here, else zstd where the server has that. */
async function form(cache: Cache, f: api.DatasetFile): Promise<Resource> {
  if (!api.readsZstd() || (await cache.match(f.url))?.headers.get('x-bushline-sha256') === f.sha256) return f;
  const url = api.zstdUrl(f), kept = await cache.match(url);
  if (kept) return { url, bytes: f.bytes, sha256: kept.headers.get('x-bushline-sha256') ?? '', packed: f };
  const head = await fetch(url, { method: 'HEAD', signal: AbortSignal.timeout(12000) }).catch(() => undefined);
  if (head?.status === 404) return f;
  // Without an answer the size is an upper estimate, and the download says what is wrong.
  const bytes = head?.ok && Number(head.headers.get('content-length')) || f.bytes;
  return { url, bytes, sha256: f.content.sha256, packed: f };
}

/** The build inventory and release describe immutable content. The HTML entry and pointers
 * are committed last so a failed refresh leaves the previous offline build launchable. */
export async function kit(release: api.Release): Promise<Kit> {
  await registration();
  const cache = await caches.open(SHELL);
  const response = await fetch('/field-assets.json', { cache: 'no-cache' });
  if (!response.ok || !response.headers.get('content-type')?.includes('json')) throw Error('Offline maps require a published build of Bushline.');
  const manifest: Resource[] = await response.json();
  const entry = document.querySelector<HTMLScriptElement>('script[type="module"][src]');
  if (!entry || !manifest.some((m) => m.url === new URL(entry.src).pathname)) throw Error('A new version of Bushline is available. Reload before saving a map.');
  const records = (release.datasets ?? []).filter((r) => ['doc','places','doc-guide'].includes(r.id));
  const datasets = await Promise.all(records.map(api.dataset));
  const data = await Promise.all(datasets.flatMap((d) => d.files).map((f) => form(cache, f)));
  const files = [...manifest, ...release.layers, ...records, ...data];
  const need = new Set<string>();
  let bytes = 0;
  await Promise.all(files.map(async ({ url, sha256, bytes: size }) => {
    if (!url.startsWith('/') || url.startsWith('//') || !/^[a-f0-9]{64}$/.test(sha256) || !Number.isSafeInteger(size) || size <= 0)
      throw Error('Invalid map inventory.');
    const existing = await cache.match(url);
    if (existing?.headers.get('x-bushline-sha256') !== sha256) { need.add(url); bytes += size; }
  }));
  return { manifest, files, release, need, bytes };
}

export async function keepKit(set: Kit, area: Area, signal: AbortSignal, advanced: (bytes: number) => void) {
  const cache = await caches.open(SHELL);
  const todo = set.files.filter((file) => set.need.has(file.url) && file.url !== '/');
  async function keep({ url, sha256, bytes, packed }: Resource, stop: AbortSignal) {
    stop.throwIfAborted();
    const res = await fetch(url, { cache:'reload', signal: AbortSignal.any([stop,AbortSignal.timeout(45000)]) });
    if (!res.ok) throw Error('Couldn’t download files for offline use.');
    const data = await res.arrayBuffer();
    const digest = await api.sha256(data);
    if (packed) await api.fromZstd(packed, data);
    else if (data.byteLength !== bytes || digest !== sha256)
      throw Error('A file changed during download. Reload before trying again.');
    stop.throwIfAborted();
    await cache.put(url, new Response(data, { headers: {
      'content-type': res.headers.get('content-type') ?? 'application/octet-stream',
      'content-length': String(data.byteLength), 'x-bushline-sha256': digest,
    } }));
    advanced(bytes);
  }
  await parallel(todo,keep,signal);
  signal.throwIfAborted();
  if (set.need.has('/')) await keep(set.manifest.find((m) => m.url === '/')!,signal);
  await cache.put('/field-assets.json', await jsonResponse(set.manifest));
  await cache.put('/v1/release', await jsonResponse(set.release));
  const keepers = new Set(['/','/field-assets.json','/v1/release', ...set.files.map(f => f.url)]);
  for (const pack of area.packs) {
    const key = '/topo/' + pack.slot + '.json';
    await cache.put(key,await jsonResponse(pack.pointer));
    keepers.add(key);
  }
  // One compact receipt lets the Library check for eviction without reading
  // every search dataset, font and worker response back into memory.
  await cache.put(RECEIPT, await jsonResponse([...keepers]));
  keepers.add(RECEIPT);
  // Only content from the previous build is discarded. Area tiles live in their pack caches.
  for (const request of await cache.keys()) if (!keepers.has(new URL(request.url).pathname)) await cache.delete(request);
}
