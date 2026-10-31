export const MAX_METADATA_BYTES = 256 * 1024;
export const HASH = /^[a-f0-9]{64}$/;
export const SLUG = /^[a-z0-9][a-z0-9._-]{0,95}$/;
export const OBJECT = /^\/objects\/([a-f0-9]{64})\.(pmtiles|geojson|json|txt|png|webp|pbf)$/;
export const TYPES: Record<string, string> = {
  pmtiles: 'application/vnd.pmtiles', geojson: 'application/geo+json',
  json: 'application/json', txt: 'text/plain; charset=utf-8',
  png: 'image/png', webp: 'image/webp', pbf: 'application/octet-stream',
};
export interface ObjectRef { url: string; sha256: string; bytes: number }
export interface PackRef extends ObjectRef { packId: string; revision: string }
export interface Catalogue { schemaVersion: 1; packs: PackRef[]; objects: ObjectRef[] }
export interface Component extends ObjectRef { id: string; format: string; [key: string]: unknown }
export interface HostedManifest {
  schemaVersion: 1;
  packId: string;
  revision: string;
  fixtureManifestSha256: string;
  fixture: Record<string, unknown>;
  components: Component[];
  delivery: { mode: 'same-origin-objects'; hosted: true };
}
export function record(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw Error('Expected record');
  return value as Record<string, unknown>;
}
export function assert(condition: unknown, message: string): asserts condition {
  if (!condition) throw Error(message);
}
export function validRef(value: unknown): ObjectRef {
  const v = record(value);
  assert(typeof v.sha256 === 'string' && HASH.test(v.sha256), 'Invalid SHA256');
  assert(Number.isSafeInteger(v.bytes) && Number(v.bytes) >= 0, 'Invalid size');
  assert(typeof v.url === 'string', 'Invalid URL');
  return v as unknown as ObjectRef;
}
export function manifestUrl(packId: string, revision: string): string {
  assert(SLUG.test(packId) && SLUG.test(revision), 'Invalid pack identity');
  return `/v1/packs/${packId}/${revision}/manifest.json`;
}
export function validateCatalogue(value: unknown): Catalogue {
  const v = record(value);
  assert(v.schemaVersion === 1 && Array.isArray(v.packs) && Array.isArray(v.objects), 'Invalid catalogue');
  assert(v.packs.length <= 256 && v.objects.length <= 1024, 'Catalogue entry limit');
  const urls = new Set<string>();
  for (const raw of v.packs) {
    const p = validRef(raw) as PackRef;
    assert(typeof p.packId === 'string' && typeof p.revision === 'string', 'Invalid pack');
    assert(p.url === manifestUrl(p.packId, p.revision) && p.bytes <= MAX_METADATA_BYTES, 'Invalid manifest ref');
    assert(!urls.has(p.url), 'Duplicate manifest');
    urls.add(p.url);
  }
  for (const raw of v.objects) {
    const o = validRef(raw);
    assert(OBJECT.exec(o.url)?.[1] === o.sha256, 'Invalid object ref');
    assert(!urls.has(o.url), 'Duplicate object');
    urls.add(o.url);
  }
  return v as unknown as Catalogue;
}
export function validateManifest(value: unknown, catalogue: Catalogue, ref: PackRef): HostedManifest {
  const m = record(value);
  assert(m.schemaVersion === 1 && m.packId === ref.packId && m.revision === ref.revision, 'Manifest identity');
  assert(typeof m.fixtureManifestSha256 === 'string' && HASH.test(m.fixtureManifestSha256), 'Fixture hash');
  assert(Array.isArray(m.components) && m.components.length > 0 && m.components.length <= 128, 'Components');
  const fixture = record(m.fixture);
  assert(fixture.packId === m.packId && fixture.revision === m.revision && fixture.manifestVersion === 1, 'Fixture identity');
  assert(record(m.delivery).mode === 'same-origin-objects' && record(m.delivery).hosted === true, 'Delivery');
  const ids = new Set<string>();
  for (const raw of m.components) {
    const c = validRef(raw) as Component;
    assert(typeof c.id === 'string' && SLUG.test(c.id) && !ids.has(c.id), 'Component identity');
    ids.add(c.id);
    assert(!('localPath' in c), 'Hosted component has local path');
    assert(catalogue.objects.some(o => o.url === c.url && o.sha256 === c.sha256 && o.bytes === c.bytes), 'Unpublished reference');
  }
  // This envelope preserves the fixture verbatim, including honest dependency/readiness flags.
  assert(Array.isArray(fixture.components) && fixture.components.length === m.components.length, 'Fixture components');
  for (const raw of fixture.components) {
    const c = record(raw);
    const hosted = (m.components as Component[]).find(h => h.id === c.id);
    assert(hosted && hosted.sha256 === c.sha256 && hosted.bytes === c.bytes && hosted.format === c.format, 'Fixture reference mismatch');
  }
  return m as unknown as HostedManifest;
}
