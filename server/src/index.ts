import { MAX_METADATA_BYTES, OBJECT, TYPES, validateCatalogue, validateManifest, type ObjectRef } from './schema';
import { empty, etag, headersFor, precondition, rangeFor } from './http';

export interface Env { MAPS: R2Bucket }
export async function sha256(bytes: Uint8Array): Promise<string> {
  const hash = await crypto.subtle.digest('SHA-256', bytes);
  return Array.from(new Uint8Array(hash), b => b.toString(16).padStart(2, '0')).join('');
}
async function metadata(bucket: R2Bucket, key: string): Promise<Uint8Array | null> {
  const object = await bucket.get(key);
  if (!object) return null;
  if (object.size > MAX_METADATA_BYTES) {
    await object.body.cancel();
    throw Error('Metadata exceeds limit');
  }
  const bytes = new Uint8Array(await object.arrayBuffer());
  if (bytes.byteLength > MAX_METADATA_BYTES) throw Error('Metadata exceeds limit');
  return bytes;
}
function jsonResponse(request: Request, bytes: Uint8Array, hash: string, immutable: boolean): Response {
  const headers = headersFor(hash, 'application/json', immutable);
  const status = precondition(request, etag(hash));
  if (status) return empty(status, headers);
  headers.set('Content-Length', String(bytes.length));
  return new Response(request.method === 'HEAD' ? null : bytes, { headers });
}
async function objectResponse(request: Request, bucket: R2Bucket, ref: ObjectRef): Promise<Response> {
  const key = ref.url.slice(1);
  const meta = await bucket.head(key);
  if (!meta) return empty(404);
  if (meta.size !== ref.bytes) return empty(503);
  const headers = headersFor(ref.sha256, TYPES[key.split('.').at(-1)!], true);
  headers.set('Accept-Ranges', 'bytes');
  const condition = precondition(request, etag(ref.sha256));
  if (condition) return empty(condition, headers);
  const range = rangeFor(request, meta.size, etag(ref.sha256));
  if (range === 'unsatisfiable') {
    headers.set('Content-Range', `bytes */${meta.size}`);
    headers.set('Content-Length', '0');
    headers.set('Cache-Control', 'no-store');
    return empty(416, headers);
  }
  headers.set('Content-Length', String(range?.length ?? meta.size));
  if (range) headers.set('Content-Range', `bytes ${range.offset}-${range.offset + range.length - 1}/${meta.size}`);
  if (request.method === 'HEAD') return new Response(null, { headers });
  // R2's ETag only guards the head/get race. The public validator is the verified SHA-256.
  const object = await bucket.get(key, { range, onlyIf: { etagMatches: meta.etag } });
  if (!object) return empty(404);
  if (!('body' in object)) return empty(503);
  if (object.size !== ref.bytes || object.version !== meta.version) {
    await object.body.cancel();
    return empty(503);
  }
  return new Response(object.body, { status: range ? 206 : 200, headers });
}
export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    if (request.method !== 'GET' && request.method !== 'HEAD') return empty(405, { Allow: 'GET, HEAD' });
    const url = new URL(request.url);
    const path = url.pathname;
    if (url.search || path.includes('%') || (!OBJECT.test(path) && path !== '/v1/catalogue' && !/^\/v1\/packs\/[a-z0-9._-]+\/[a-z0-9._-]+\/manifest\.json$/.test(path))) return empty(404);
    try {
      const catalogueBytes = await metadata(env.MAPS, 'catalogue/v1.json');
      if (!catalogueBytes) return empty(503);
      const catalogue = validateCatalogue(JSON.parse(new TextDecoder().decode(catalogueBytes)));
      if (path === '/v1/catalogue') return jsonResponse(request, catalogueBytes, await sha256(catalogueBytes), false);
      if (OBJECT.test(path)) {
        const ref = catalogue.objects.find(o => o.url === path);
        return ref ? await objectResponse(request, env.MAPS, ref) : empty(404);
      }
      const ref = catalogue.packs.find(p => p.url === path);
      if (!ref) return empty(404);
      const bytes = await metadata(env.MAPS, `manifests/${ref.sha256}.json`);
      if (!bytes || bytes.length !== ref.bytes || await sha256(bytes) !== ref.sha256) return empty(503);
      validateManifest(JSON.parse(new TextDecoder().decode(bytes)), catalogue, ref);
      return jsonResponse(request, bytes, ref.sha256, true);
    } catch {
      return empty(503);
    }
  },
} satisfies ExportedHandler<Env>;
