// The files of the current release's datasets as zstd, for the browser suites. A store from before the tile
// server sent them has none, so they are packed here from the gzip, quickly rather than small.
import { existsSync } from 'node:fs';
import { readFile } from 'node:fs/promises';
import { basename, join } from 'node:path';
import { promisify } from 'node:util';
import { gunzip, zstdCompress } from 'node:zlib';

/** `body` of an address, if it is one of theirs, and `of` the address of what a gzip holds. */
export async function zstdFiles(tiles) {
  const json = async (...path) => JSON.parse(await readFile(join(tiles, ...path)));
  const { datasets } = await json('current.json');
  const files = (await Promise.all(datasets.map(({ url }) => json('releases', url.slice(6))))).flatMap((d) => d.files);
  const gzips = new Map(files.map((f) => [`/v1/o/${f.content.sha256}.geojson.zst`, f.url]));
  const addresses = new Map([...gzips].map(([zst, gz]) => [gz, zst]));
  const bodies = new Map();
  const pack = async (path) => {
    const stored = join(tiles, 'dataset-objects', basename(path));
    if (existsSync(stored)) return readFile(stored);
    const plain = await promisify(gunzip)(await readFile(join(tiles, 'dataset-objects', basename(gzips.get(path)))));
    return promisify(zstdCompress)(plain);
  };
  return {
    of: (gzip) => addresses.get(gzip),
    async body(path) {
      if (!gzips.has(path)) return;
      if (!bodies.has(path)) bodies.set(path, pack(path));
      return bodies.get(path);
    },
  };
}
