export function etag(sha256: string): string { return `"sha256-${sha256}"`; }
export function precondition(request: Request, tag: string): 304 | 412 | undefined {
  const match = request.headers.get('If-Match');
  if (match !== null && match.trim() !== '*' && !match.split(',').some(t => t.trim() === tag)) return 412;
  const none = request.headers.get('If-None-Match');
  if (none !== null && (none.trim() === '*' || none.split(',').some(t => t.trim().replace(/^W\//, '') === tag))) return 304;
  // No Last-Modified validator is advertised; date preconditions are intentionally ignored.
}
export interface ByteRange { offset: number; length: number }
export function rangeFor(request: Request, size: number, tag: string): ByteRange | 'unsatisfiable' | undefined {
  if (request.method !== 'GET') return;
  const ifRange = request.headers.get('If-Range');
  if (ifRange !== null && ifRange !== tag) return;
  const raw = request.headers.get('Range');
  if (!raw || raw.length > 128) return;
  const parts = /^bytes=(\d*)-(\d*)$/i.exec(raw.trim());
  if (!parts || (!parts[1] && !parts[2])) return;
  const total = BigInt(size);
  if (!parts[1]) {
    const suffix = BigInt(parts[2]);
    if (suffix === 0n || total === 0n) return 'unsatisfiable';
    const length = suffix < total ? suffix : total;
    return { offset: Number(total - length), length: Number(length) };
  }
  const start = BigInt(parts[1]);
  const end = parts[2] ? BigInt(parts[2]) : total - 1n;
  if (parts[2] && end < start) return;
  if (start >= total) return 'unsatisfiable';
  return { offset: Number(start), length: Number((end < total ? end : total - 1n) - start + 1n) };
}
export function headersFor(hash: string, type: string, immutable: boolean): Headers {
  return new Headers({
    'Content-Type': type,
    ETag: etag(hash),
    'Cache-Control': immutable ? 'public, max-age=31536000, immutable, no-transform' : 'public, max-age=0, must-revalidate, no-transform',
    'X-Content-Type-Options': 'nosniff',
  });
}
export function empty(status: number, headers?: HeadersInit): Response {
  const result = new Headers(headers);
  if (status >= 400 || !result.has('Cache-Control')) result.set('Cache-Control', 'no-store');
  return new Response(null, { status, headers: result });
}
