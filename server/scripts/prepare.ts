import { createHash } from 'node:crypto';
import { createReadStream } from 'node:fs';
import { copyFile, mkdir, readFile, realpath, stat, writeFile } from 'node:fs/promises';
import { basename, join, resolve } from 'node:path';
import { assert, MAX_METADATA_BYTES, OBJECT, record, validateCatalogue, validateManifest, manifestUrl, type Catalogue, type Component, type HostedManifest } from '../src/schema';

export interface StagedObject { key: string; path: string; bytes: number; sha256: string }
export interface Prepared { catalogue: Catalogue; files: StagedObject[]; pointer: StagedObject }
export function digest(data: string | Uint8Array): string { return createHash('sha256').update(data).digest('hex'); }
export async function verifyFile(path: string, bytes: number, hash: string): Promise<void> {
  const info = await stat(path);
  assert(info.isFile() && info.size === bytes, `Size mismatch: ${path}`);
  const result = createHash('sha256');
  for await (const chunk of createReadStream(path)) result.update(chunk);
  assert(result.digest('hex') === hash, `SHA256 mismatch: ${path}`);
}
async function readMetadata(path: string): Promise<Buffer> {
  assert((await stat(path)).size <= MAX_METADATA_BYTES, 'Metadata exceeds limit');
  const bytes = await readFile(path);
  assert(bytes.length <= MAX_METADATA_BYTES, 'Metadata exceeds limit');
  return bytes;
}
export async function prepare(inputPath: string, stage?: string): Promise<Prepared> {
  const input = record(JSON.parse((await readMetadata(inputPath)).toString('utf8')));
  assert(typeof input.repositoryRoot === 'string' && Array.isArray(input.fixtures) && input.fixtures.length > 0, 'Invalid publication input');
  assert(input.fixtures.length <= 256, 'Too many fixtures');
  const root = resolve(input.repositoryRoot);
  const catalogue: Catalogue = { schemaVersion: 1, packs: [], objects: [] };
  const files = new Map<string, StagedObject>();
  const generated = new Map<string, string>();
  for (const raw of input.fixtures) {
    const entry = record(raw);
    assert(typeof entry.manifest === 'string' && Array.isArray(entry.artifacts), 'Explicit manifest and artifacts required');
    const fixtureBytes = await readMetadata(resolve(root, entry.manifest));
    const fixture = record(JSON.parse(fixtureBytes.toString('utf8')));
    assert(fixture.manifestVersion === 1 && typeof fixture.packId === 'string' && typeof fixture.revision === 'string', 'Invalid fixture identity');
    assert(record(fixture.delivery).mode === 'local-files', 'Expected local fixture');
    assert(Array.isArray(fixture.sources) && fixture.sources.length > 0, 'Source notices required');
    assert(typeof fixture.integrationReady === 'boolean', 'Readiness required');
    const dependencies = record(fixture.dependencies);
    assert(!fixture.integrationReady || dependencies.status === 'complete', 'Missing dependencies cannot be integration ready');
    assert(Array.isArray(fixture.components) && fixture.components.length > 0 && fixture.components.length <= 128, 'Invalid components');
    const supplied = new Set<string>();
    for (const path of entry.artifacts) {
      assert(typeof path === 'string', 'Invalid artifact path');
      supplied.add(await realpath(resolve(root, path)));
    }
    assert(supplied.size === entry.artifacts.length, 'Duplicate supplied artifact');
    const used = new Set<string>();
    const components: Component[] = [];
    for (const rawComponent of fixture.components) {
      const c = record(rawComponent);
      assert(typeof c.localPath === 'string' && typeof c.id === 'string', 'Local component path required');
      const path = await realpath(resolve(root, c.localPath));
      assert(supplied.has(path), `Artifact not explicitly supplied: ${c.localPath}`);
      used.add(path);
      const url = `/objects/${basename(c.localPath)}`;
      const match = OBJECT.exec(url);
      assert(match && match[1] === c.sha256, 'Invalid hash filename');
      assert(c.format === (match[2] === 'txt' ? 'text' : match[2]), 'Format does not match filename');
      assert(Number.isSafeInteger(c.bytes) && Number(c.bytes) >= 0, 'Invalid size');
      await verifyFile(path, Number(c.bytes), match[1]);
      const { localPath: _, ...fields } = c;
      const component = { ...fields, url } as Component;
      components.push(component);
      const key = url.slice(1);
      if (!files.has(key)) {
        files.set(key, { key, path, bytes: component.bytes, sha256: component.sha256 });
        catalogue.objects.push({ url, bytes: component.bytes, sha256: component.sha256 });
      }
    }
    assert(used.size === supplied.size, 'Unreferenced supplied artifacts are forbidden');
    const manifest: HostedManifest = {
      schemaVersion: 1, packId: fixture.packId, revision: fixture.revision,
      fixtureManifestSha256: digest(fixtureBytes), fixture, components,
      delivery: { mode: 'same-origin-objects', hosted: true },
    };
    const body = JSON.stringify(manifest);
    const hash = digest(body);
    const bytes = Buffer.byteLength(body);
    assert(bytes <= MAX_METADATA_BYTES, 'Hosted manifest exceeds limit');
    const ref = { packId: fixture.packId, revision: fixture.revision, url: manifestUrl(fixture.packId, fixture.revision), sha256: hash, bytes };
    catalogue.packs.push(ref);
    validateManifest(manifest, catalogue, ref);
    const key = `manifests/${hash}.json`;
    files.set(key, { key, path: '', bytes, sha256: hash });
    generated.set(key, body);
  }
  validateCatalogue(catalogue);
  const pointerBody = JSON.stringify(catalogue);
  assert(Buffer.byteLength(pointerBody) <= MAX_METADATA_BYTES, 'Catalogue exceeds limit');
  const pointer = { key: 'catalogue/v1.json', path: '', bytes: Buffer.byteLength(pointerBody), sha256: digest(pointerBody) };
  generated.set(pointer.key, pointerBody);
  // All input is validated before staging; copied bytes are verified again to detect source changes.
  if (stage) {
    await mkdir(resolve(stage, '..'), { recursive: true });
    await mkdir(stage, { recursive: false });
    for (const file of [...files.values(), pointer]) {
      const target = join(stage, file.key);
      await mkdir(resolve(target, '..'), { recursive: true });
      if (generated.has(file.key)) await writeFile(target, generated.get(file.key)! , { flag: 'wx' });
      else await copyFile(file.path, target);
      file.path = target;
      await verifyFile(file.path, file.bytes, file.sha256);
    }
    await writeFile(join(stage, 'plan.json'), JSON.stringify({ catalogue, files: [...files.values()], pointer }, null, 2), { flag: 'wx' });
  }
  return { catalogue, files: [...files.values()], pointer };
}
