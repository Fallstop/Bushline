import assert from 'node:assert/strict';
import { test } from 'node:test';
import { mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { digest, prepare } from '../scripts/prepare';
import { localRuntime, publishLocal } from '../scripts/publish-local';

async function fixture() {
  const dir = await mkdtemp(join(tmpdir(), 'bushline-publish-'));
  await mkdir(join(dir, 'objects'));
  const data = Buffer.from('An explicitly supplied, deterministic map artifact.');
  const hash = digest(data);
  const path = `objects/${hash}.pmtiles`;
  await writeFile(join(dir, path), data);
  const manifest = {
    manifestVersion: 1, packId: 'test', revision: 'r1', integrationReady: false,
    dependencies: { status: 'missing', required: ['style', 'glyphs', 'sprite'], components: [] },
    sources: [{ sourceSha256: 'a'.repeat(64), attribution: 'Test only' }],
    components: [{ id: 'vector', localPath: path, bytes: data.length, sha256: hash, format: 'pmtiles' }],
    delivery: { mode: 'local-files' },
  };
  const input = { repositoryRoot: dir, fixtures: [{ manifest: 'manifest.json', artifacts: [path] }] };
  await writeFile(join(dir, 'manifest.json'), JSON.stringify(manifest));
  await writeFile(join(dir, 'input.json'), JSON.stringify(input));
  return { dir, data, path, hash, manifest, input, inputPath: join(dir, 'input.json') };
}
test('dry-run validates without staging, preserves exact fixture source hash', async () => {
  const f = await fixture();
  try {
    const plan = await prepare(f.inputPath);
    assert.equal(plan.catalogue.objects.length, 1);
    assert.equal(plan.pointer.path, '');
    assert.equal(plan.catalogue.objects[0].sha256, f.hash);
    assert.deepEqual(JSON.parse(await readFile(join(f.dir, 'manifest.json'), 'utf8')), f.manifest);
  } finally { await rm(f.dir, { recursive: true, force: true }); }
});
test('publishes verified files into real local R2, catalogue last, and reruns idempotently', async () => {
  const f = await fixture();
  const runtime = localRuntime(join(f.dir, 'state'));
  try {
    const plan = await prepare(f.inputPath, join(f.dir, 'stage'));
    const bucket = await runtime.getR2Bucket('MAPS');
    assert.equal(await bucket.head('catalogue/v1.json'), null);
    await publishLocal(plan, runtime);
    const cat = await (await bucket.get('catalogue/v1.json'))!.json() as typeof plan.catalogue;
    assert.deepEqual(cat, plan.catalogue);
    const actual = await (await bucket.get(cat.objects[0].url.slice(1)))!.arrayBuffer();
    assert.equal(digest(new Uint8Array(actual)), f.hash);
    const hosted = await (await bucket.get(`manifests/${cat.packs[0].sha256}.json`))!.json() as Record<string, any>;
    assert.equal(hosted.fixture.integrationReady, false);
    assert.deepEqual(hosted.fixture.sources, f.manifest.sources);
    assert.equal(hosted.fixtureManifestSha256, digest(await readFile(join(f.dir, 'manifest.json'))));
    assert.equal(hosted.components[0].url, `/objects/${f.hash}.pmtiles`);
    assert.equal(hosted.components[0].localPath, undefined);
    await publishLocal(plan, runtime);
  } finally { await runtime.dispose(); await rm(f.dir, { recursive: true, force: true }); }
});
test('corrupted source, missing explicit input, extra artifact and false readiness are rejected', async () => {
  const f = await fixture();
  try {
    await writeFile(join(f.dir, f.path), Buffer.alloc(f.data.length));
    await assert.rejects(prepare(f.inputPath), /SHA256 mismatch/);
    await writeFile(join(f.dir, f.path), 'short');
    await assert.rejects(prepare(f.inputPath), /Size mismatch/);
    await writeFile(join(f.dir, f.path), f.data);
    f.input.fixtures[0].artifacts = [];
    await writeFile(f.inputPath, JSON.stringify(f.input));
    await assert.rejects(prepare(f.inputPath), /not explicitly supplied/);
    await writeFile(join(f.dir, 'extra.txt'), 'private');
    f.input.fixtures[0].artifacts = [f.path, 'extra.txt'];
    await writeFile(f.inputPath, JSON.stringify(f.input));
    await assert.rejects(prepare(f.inputPath), /Unreferenced/);
    f.input.fixtures[0].artifacts = [f.path];
    await writeFile(f.inputPath, JSON.stringify(f.input));
    f.manifest.integrationReady = true;
    await writeFile(join(f.dir, 'manifest.json'), JSON.stringify(f.manifest));
    await assert.rejects(prepare(f.inputPath), /Missing dependencies/);
  } finally { await rm(f.dir, { recursive: true, force: true }); }
});
test('corrupt staged bytes cannot publish catalogue or any objects', async () => {
  const f = await fixture();
  const runtime = localRuntime(join(f.dir, 'state'));
  try {
    const plan = await prepare(f.inputPath, join(f.dir, 'stage'));
    await writeFile(plan.files[0].path, Buffer.alloc(plan.files[0].bytes));
    await assert.rejects(publishLocal(plan, runtime), /SHA256 mismatch/);
    const bucket = await runtime.getR2Bucket('MAPS');
    assert.equal((await bucket.list()).objects.length, 0);
  } finally { await runtime.dispose(); await rm(f.dir, { recursive: true, force: true }); }
});
test('conflicting immutable object aborts before pointer; existing revision cannot change', async () => {
  const f = await fixture();
  const runtime = localRuntime(join(f.dir, 'state'));
  try {
    const plan = await prepare(f.inputPath, join(f.dir, 'stage'));
    const bucket = await runtime.getR2Bucket('MAPS');
    await bucket.put(plan.files[0].key, 'wrong');
    await assert.rejects(publishLocal(plan, runtime), /Existing object conflict/);
    assert.equal(await bucket.head(plan.pointer.key), null);
    await bucket.delete(plan.files[0].key);
    await publishLocal(plan, runtime);
    const original = await (await bucket.get(plan.pointer.key))!.text();
    f.manifest.sources[0].attribution = 'Changed provenance needs new revision';
    await writeFile(join(f.dir, 'manifest.json'), JSON.stringify(f.manifest));
    const changed = await prepare(f.inputPath, join(f.dir, 'stage2'));
    await assert.rejects(publishLocal(changed, runtime), /immutable published revision/);
    assert.equal(await (await bucket.get(plan.pointer.key))!.text(), original);
  } finally { await runtime.dispose(); await rm(f.dir, { recursive: true, force: true }); }
});
test('local R2 persists across separate importer processes/runtimes', async () => {
  const f = await fixture();
  const state = join(f.dir, 'state');
  const first = localRuntime(state);
  try {
    const plan = await prepare(f.inputPath, join(f.dir, 'stage'));
    try { await publishLocal(plan, first); } finally { await first.dispose(); }
    const reopened = localRuntime(state);
    try {
      const bucket = await reopened.getR2Bucket('MAPS');
      assert.deepEqual(await (await bucket.get(plan.pointer.key))!.json(), plan.catalogue);
      assert.equal((await bucket.head(plan.files[0].key))!.size, f.data.length);
    } finally { await reopened.dispose(); }
  } finally { await rm(f.dir, { recursive: true, force: true }); }
});
test('failure on later immutable manifest leaves the catalogue unpublished', async () => {
  const f = await fixture();
  const runtime = localRuntime(join(f.dir, 'state'));
  try {
    const plan = await prepare(f.inputPath, join(f.dir, 'stage'));
    const bucket = await runtime.getR2Bucket('MAPS');
    const metadata = plan.files.find(o => o.key.startsWith('manifests/'))!;
    await bucket.put(metadata.key, 'conflict');
    await assert.rejects(publishLocal(plan, runtime), /Existing object conflict/);
    assert.ok(await bucket.head(plan.files[0].key));
    assert.equal(await bucket.head(plan.pointer.key), null);
  } finally { await runtime.dispose(); await rm(f.dir, { recursive: true, force: true }); }
});
