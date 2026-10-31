import { openAsBlob } from 'node:fs';
import { readFile } from 'node:fs/promises';
import { Miniflare, convertV4MiniflareOptions } from 'miniflare';
import { resolve } from 'node:path';
import { assert, MAX_METADATA_BYTES, validateCatalogue } from '../src/schema';
import { verifyFile, type Prepared, type StagedObject } from './prepare';

export const LOCAL_BUCKET = 'replace-with-approved-private-map-bucket';
export function localRuntime(persist: string): Miniflare {
  return new Miniflare(convertV4MiniflareOptions({
    host: '127.0.0.1', modules: true,
    // A request with Content-Length gives R2 a known-length streaming body.
    // This importer exists only inside the local CLI process, never the serving Worker.
    script: `export default { async fetch(request, env) {
      if (request.method !== 'PUT') return new Response(null, {status: 405});
      const key = new URL(request.url).pathname.slice(1);
      const match = request.headers.get('If-Match');
      const result = await env.MAPS.put(key, request.body, {
        sha256: request.headers.get('X-SHA256'),
        onlyIf: match ? {etagMatches: match} : {etagDoesNotMatch: '*'}
      });
      return new Response(null, {status: result ? 204 : 412});
    } }`,
    compatibilityDate: '2026-10-23',
    r2Buckets: { MAPS: LOCAL_BUCKET }, resourcePersistencePath: resolve(persist, 'v3'),
  }));
}
export async function publishLocal(plan: Prepared, runtime: Miniflare): Promise<void> {
  const bucket = await runtime.getR2Bucket('MAPS');
  // Verify the entire snapshot before any write, including files changed since preparation.
  for (const file of [...plan.files, plan.pointer]) await verifyFile(file.path, file.bytes, file.sha256);
  const next = validateCatalogue(JSON.parse(await readFile(plan.pointer.path, 'utf8')));
  const previous = await bucket.get(plan.pointer.key);
  if (previous) {
    assert(previous.size <= MAX_METADATA_BYTES, 'Existing catalogue exceeds limit');
    const old = validateCatalogue(await previous.json());
    for (const ref of old.packs) {
      assert(next.packs.some(p => p.url === ref.url && p.sha256 === ref.sha256 && p.bytes === ref.bytes), 'Cannot remove or replace an immutable published revision');
    }
    for (const ref of old.objects) {
      assert(next.objects.some(o => o.url === ref.url && o.sha256 === ref.sha256 && o.bytes === ref.bytes), 'Cannot remove published object');
    }
  }
  async function put(file: StagedObject, match?: string): Promise<void> {
    const response = await runtime.dispatchFetch(`http://localhost/${file.key}`, {
      method: 'PUT', body: (await openAsBlob(file.path)).stream(), duplex: 'half',
      headers: { 'Content-Length': String(file.bytes), 'X-SHA256': file.sha256, ...(match ? { 'If-Match': match } : {}) },
    });
    assert(response.status === 204, `Local write failed (${response.status}): ${file.key}`);
  }
  for (const file of plan.files) {
    const existing = await bucket.head(file.key);
    if (existing) {
      assert(existing.size === file.bytes && existing.checksums.toJSON().sha256 === file.sha256, `Existing object conflict: ${file.key}`);
    } else await put(file);
  }
  await put(plan.pointer, previous?.etag);
}
