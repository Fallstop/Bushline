// Writes a Brotli copy (quality 11) beside each script, stylesheet and wasm module in dist/assets,
// which worker/index.ts serves to browsers that take Brotli. Cloudflare compresses on the fly at a
// low setting: an earlier renderer took 1,123 kB that way and 867 kB this way.

import { readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { brotliCompressSync, constants } from 'node:zlib';

const dir = new URL('../dist/assets/', import.meta.url);
let before = 0, after = 0;
for (const name of readdirSync(dir)) {
  if (!/\.(js|css|wasm)$/.test(name)) continue;
  const raw = readFileSync(new URL(name, dir));
  const br = brotliCompressSync(raw, { params: { [constants.BROTLI_PARAM_QUALITY]: 11, [constants.BROTLI_PARAM_SIZE_HINT]: raw.length } });
  writeFileSync(new URL(`${name}.br`, dir), br);
  before += raw.length;
  after += br.length;
}
console.log(`precompressed dist/assets: ${(before / 1e6).toFixed(2)} MB -> ${(after / 1e6).toFixed(2)} MB (Brotli 11)`);
