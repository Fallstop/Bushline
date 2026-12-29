import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { beforeEach, test } from 'node:test';
import { fromBase64 } from '../common/phone/bytes.ts';
import type { EN } from '../common/phone/geo.ts';
import { KIND, lineOf, Network, type Run } from '../common/phone/network.ts';
import { lengthOf } from '../common/phone/route.ts';

// Real tiles, and what toporender's `topo route` says of the same walks.
const golden = JSON.parse(readFileSync(new URL('golden/network.json', import.meta.url), 'utf8')) as {
  walks: { name: string; from: EN; to: EN; followed: boolean; km: number; runs: [number, string][]; points: number[] }[];
  reads: Record<string, string>;
};
const reads: string[] = [];
const reader = async (_url: string, first: number, last: number) => {
  reads.push(`${first}-${last}`);
  return fromBase64(golden.reads[`${first}-${last}`]);
};
beforeEach(() => { reads.length = 0; });

test('walks match the router of toporender', async () => {
  const network = await Network.open(reader, '/n');
  for (const { name, from, to, followed, km, runs, points } of golden.walks) {
    const walk = await network.routeBetween(from, to);
    assert.equal(walk.followed, followed, name);
    assert.equal((walk.metres / 1000).toFixed(2), km.toFixed(2), name);
    assert.deepEqual(walk.runs.map((run) => Math.round(run.metres)), runs.map((run) => run[0]), name);
    walk.runs.forEach((run, i) => {
      assert.ok(run.name ? runs[i][1].includes(run.name) : !runs[i][1].includes(','), runs[i][1]);
      assert.equal(run.kind === KIND.offNetwork, runs[i][1] === 'off the network');
    });
    assert.deepEqual(walk.runs.map((run) => run.points.length), points, name);
  }
});

test('the tiles at both ends are asked for together, and only once', async () => {
  const network = await Network.open(reader, '/n'), walk = golden.walks[3];
  reads.length = 0;
  const first = network.routeBetween(walk.from, walk.to), second = network.routeBetween(walk.to, walk.from);
  assert.equal(reads.length, 2);
  assert.ok(Math.abs((await first).metres - (await second).metres) < 0.01);
  assert.equal(reads.length, 2);
});

test('a goal that no way leads to is known without looking far', async () => {
  const read = async (name: string) => {
    const network = await Network.open(reader, '/n'), { from, to } = golden.walks.find((walk) => walk.name === name)!;
    reads.length = 0;
    await network.routeBetween(from, to);
    return reads.length;
  };
  assert.equal(await read('to a track that joins nothing'), 1);
  assert.equal(await read('over Cook Strait'), 0);
});

test('a tile that cannot be read fails the walk, and is asked for again next time', async () => {
  let signal = true;
  const network = await Network.open((...range) => signal ? reader(...range) : Promise.reject(new Error('No connection')), '/n');
  const { from, to, km } = golden.walks[0];
  signal = false;
  await assert.rejects(network.routeBetween(from, to), /No connection/);
  signal = true;
  assert.equal(((await network.routeBetween(from, to)).metres / 1000).toFixed(2), km.toFixed(2));
});

test('a walk becomes a line, with what is closed or has no track marked', async () => {
  const network = await Network.open(reader, '/n'), closed = golden.walks.find((walk) => walk.runs.some((run) => run[1].includes('(closed)')))!;
  const walk = await network.routeBetween(closed.from, closed.to), { points, marks } = lineOf(walk.runs);
  assert.ok(Math.abs(lengthOf(points) - walk.metres) < 0.01);
  assert.deepEqual(marks.map((mark) => [Math.round(mark.from), Math.round(mark.to), mark.kind]),
    [[0, 46, 2], [46, 2102, 1], [11568, 11583, 2]]);
  assert.deepEqual(lineOf([] as Run[]), { points: [], marks: [] });
});

test('another file is refused', async () => {
  await assert.rejects(Network.open(async () => new Uint8Array(8192), '/n'), /Not a walking network/);
});
