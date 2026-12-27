import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { GridPack } from '../common/phone/pack.ts';

const bytes = new Uint8Array(readFileSync(new URL('golden/heights.tpk', import.meta.url)));
const headBytes = new DataView(bytes.buffer, bytes.byteOffset).getUint32(12, true);
const UNIT = 62.5;

/** The golden pack, and every range asked of it. Set `fail` to lose the next answer. */
function open(keep: number) {
  const link = { ranges: [] as string[], fail: false };
  const read = async (url: string, first: number, last: number) => {
    link.ranges.push(`${first}-${last}`);
    if (link.fail) {
      link.fail = false;
      throw Error('No connection');
    }
    return bytes.slice(first, last + 1);
  };
  return { link, pack: new GridPack(read, { url: '/topo/x.tpk', headBytes }, (block) => block.length, keep) };
}

test('a block takes three reads at first, one more in the same page, and none when kept', async () => {
  const { link, pack } = open(4);
  assert.ok(await pack.block(UNIT, 184, 351));
  assert.equal(link.ranges.length, 3);
  assert.equal(link.ranges[0], `0-${headBytes - 1}`);
  await pack.block(UNIT, 185, 351);
  assert.equal(link.ranges.length, 4);
  await pack.block(UNIT, 185, 352);
  assert.equal(link.ranges.length, 6, 'the next page south');
  await pack.block(UNIT, 184, 351);
  assert.equal(link.ranges.length, 6);
});

test('requests in flight are joined', async () => {
  const { link, pack } = open(1);
  const lengths = await Promise.all([184, 184, 185, 184, 185].map((x) => pack.block(UNIT, x, 351)));
  assert.equal(link.ranges.length, 4);
  assert.equal(new Set(link.ranges).size, 4);
  assert.equal(lengths[0], lengths[3]);
});

test('the block used longest ago goes first', async () => {
  const { link, pack } = open(2);
  for (const x of [184, 185, 184, 186]) await pack.block(UNIT, x, 351);
  const before = link.ranges.length;
  await pack.block(UNIT, 184, 351);
  assert.equal(link.ranges.length, before);
  await pack.block(UNIT, 185, 351);
  assert.equal(link.ranges.length, before + 1);
});

test('nothing is there outside the pack, in an empty block or on another layer', async () => {
  const { link, pack } = open(2);
  for (const [unit, x, y] of [[UNIT, 183, 351], [UNIT, 999, 351], [UNIT, 184, -1], [UNIT, NaN, NaN], [4, 184, 351]]) {
    assert.equal(await pack.block(unit, x, y), undefined);
  }
  assert.equal(link.ranges.length, 2, 'the head and one page');
});

test('a failed read is tried again', async () => {
  const { link, pack } = open(2);
  for (let part = 0; part < 3; part++) {
    link.fail = true;
    await assert.rejects(pack.block(UNIT, 184, 351), /No connection/);
  }
  assert.ok(await pack.block(UNIT, 184, 351));
  assert.equal(link.ranges.length, 6);
});

test('another kind of file is refused', async () => {
  const pack = new GridPack(async (_, first, last) => new Uint8Array(last - first + 1), { url: 'x', headBytes: 64 }, (b) => b, 1);
  await assert.rejects(pack.block(UNIT, 184, 351), /not a grid pack/);
});
