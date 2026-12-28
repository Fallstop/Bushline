// A build-specific inventory only requested when saving an offline map. GeoJSON and map
// tile bytes have their own release records. Exclude source maps and unused font subsets.
import { readdir, readFile, writeFile } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../dist/', import.meta.url));
const records = [];
for (const path of (await readdir(root, { recursive: true })).sort()) {
  if (!/^(index\.html|manifest\.webmanifest|icon(?:\.svg|-(?:192|512)\.png)|glyphs\/.+\.pbf|licences\/.+\.txt|assets\/(?!site-)(?:.+\.(?:js|css|wasm|pbf)|.+-latin-.+\.woff2))$/.test(path)) continue;
  const bytes = await readFile(join(root,path));
  records.push({ url: path === 'index.html' ? '/' : '/' + encodeURI(path), bytes: bytes.length,
    sha256: createHash('sha256').update(bytes).digest('hex') });
}
await writeFile(join(root,'field-assets.json'), JSON.stringify(records));
