#!/usr/bin/env node
// Copies only the sanitized public benchmark bundle into dist/bench and checks
// Workers Free static-asset limits. Usage:
//   node scripts/bundle-data.mjs [--verify-only] [--allow-missing]
// BENCH_SRC overrides the source directory (default: data/imagery-lab/public).
import { createHash } from 'node:crypto';
import { copyFileSync, existsSync, lstatSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const root = resolve(here, '..');
const dist = join(root, 'dist');
const out = join(dist, 'bench');
const src = resolve(process.env.BENCH_SRC ?? join(root, '../../data/imagery-lab/public'));
const args = new Set(process.argv.slice(2));

const MAX_FILES = 20000;
const MAX_BYTES = 25 * 1024 * 1024;
const ALLOWED = /\.(json|png|avif|webp)$/;
// Anything that looks like a local path or credential must never be published.
const LEAKS = [/\/home\//, /\/Users\//, /[A-Za-z]:\\\\/, /file:\/\//, /\/tmp\//, /\bprovenance\/raw\b/, /\bwork\//];

const fail = (msg) => { console.error(`bundle-data: ${msg}`); process.exit(1); };

function walk(dir) {
  const files = [];
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    const st = lstatSync(p);
    if (st.isSymbolicLink()) fail(`refusing symlink ${relative(src, p)}`);
    if (st.isDirectory()) files.push(...walk(p));
    else if (st.isFile()) files.push(p);
  }
  return files;
}

function copyBundle() {
  if (!existsSync(join(src, 'benchmark.json'))) {
    if (args.has('--allow-missing')) {
      console.warn('bundle-data: no benchmark bundle found; the build will show the "no benchmark data" state.');
      return;
    }
    fail('benchmark.json not found in the source bundle. Set BENCH_SRC or pass --allow-missing.');
  }
  const bench = JSON.parse(readFileSync(join(src, 'benchmark.json'), 'utf8'));
  if (bench.schemaVersion !== 1) fail(`schemaVersion ${bench.schemaVersion} is not 1`);

  const files = [join(src, 'benchmark.json'), ...walk(join(src, 'assets'))];
  for (const f of files) {
    const rel = relative(src, f).split(sep).join('/');
    if (rel.split('/').some((part) => part.startsWith('.'))) fail(`refusing hidden file ${rel}`);
    if (!ALLOWED.test(rel)) fail(`refusing unexpected file type ${rel}`);
  }

  const invPath = join(src, 'assets', 'inventory.json');
  if (existsSync(invPath)) {
    const inv = JSON.parse(readFileSync(invPath, 'utf8'));
    const listed = new Map(inv.files.map((e) => [e.path, e]));
    const present = new Set(files.map((f) => relative(src, f).split(sep).join('/')));
    for (const path of listed.keys()) if (!present.has(path)) fail(`inventory lists missing file ${path}`);
    let checked = 0;
    for (const f of files) {
      const rel = relative(src, f).split(sep).join('/');
      const e = listed.get(rel);
      if (!e) continue;
      const buf = readFileSync(f);
      if (buf.length !== e.bytes || createHash('sha256').update(buf).digest('hex') !== e.sha256) fail(`checksum mismatch for ${rel}`);
      checked++;
    }
    console.log(`bundle-data: ${checked} images match assets/inventory.json`);
  }

  rmSync(out, { recursive: true, force: true });
  for (const f of files) {
    const dest = join(out, relative(src, f));
    mkdirSync(dirname(dest), { recursive: true });
    copyFileSync(f, dest);
  }
  console.log(`bundle-data: copied ${files.length} files from the public bundle`);
}

function verify() {
  if (!existsSync(dist)) fail('dist does not exist; run the UI build first');
  const files = walk(dist);
  let total = 0, largest = 0, largestName = '';
  for (const f of files) {
    const size = statSync(f).size;
    total += size;
    if (size > largest) { largest = size; largestName = relative(dist, f); }
    if (size >= MAX_BYTES) fail(`${relative(dist, f)} is ${size} bytes, over the 25 MiB per-file limit`);
    if (/\.(json|html|js|css|txt)$/.test(f) || f.endsWith('_headers')) {
      const text = readFileSync(f, 'utf8');
      for (const re of LEAKS) if (re.test(text)) fail(`${relative(dist, f)} contains a local or private path (${re})`);
    }
  }
  if (files.length >= MAX_FILES) fail(`${files.length} files, over the ${MAX_FILES} file limit`);
  console.log(`bundle-data: dist OK: ${files.length} files, ${total} bytes, largest ${largestName} ${largest} bytes`);
}

if (!args.has('--verify-only')) copyBundle();
verify();
