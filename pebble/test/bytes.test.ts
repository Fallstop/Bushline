import assert from 'node:assert/strict';
import { test } from 'node:test';
import { crc32, fromBase64, fromUtf8, Reader, toBase64, utf8, Writer } from '../common/phone/bytes.ts';

test('numbers come back as they went in', () => {
  const bytes = new Writer().u8(255).u16(65535).i16(-2).u32(4294967295).i32(-7).varint(0).varint(127).varint(128)
    .varint(2 ** 40 + 5).zigzag(-1).zigzag(-65).zigzag(64).str8('Ō').done();
  const read = new Reader(bytes);
  assert.deepEqual([read.u8(), read.u16(), read.i16(), read.u32(), read.i32(), read.varint(), read.varint(), read.varint(),
    read.varint(), read.zigzag(), read.zigzag(), read.zigzag(), read.str8()],
  [255, 65535, -2, 4294967295, -7, 0, 127, 128, 2 ** 40 + 5, -1, -65, 64, 'Ō']);
  assert.equal(read.left, 0);
  assert.throws(() => read.u8(), RangeError);
  assert.throws(() => new Reader(new Uint8Array([200])).varint(), RangeError);
});

test('a reader starts where its slice does', () => {
  const read = new Reader(new Uint8Array([9, 9, 1, 0, 0, 0]).subarray(2));
  assert.equal(read.u32(), 1);
});

test('text matches the platform encoder', () => {
  for (const text of ['Hut', 'Ōtākī – “x”', '🏔 tent 𝒜', 'a\ud800b', ''])
    assert.deepEqual([...utf8(text)], [...new TextEncoder().encode(text)], text);
  for (const text of ['Hut', 'Ōtākī – “x”', '🏔 tent 𝒜']) assert.equal(fromUtf8(utf8(text)), text);
  assert.equal(fromUtf8(new Uint8Array([65, 0xff, 66, 0xc5])), 'A\ufffdB\ufffd');
});

test('names are cut at a character', () => {
  assert.equal(new Reader(new Writer().str8('Ōtākī', 5).done()).str8(), 'Ōtā');
  assert.equal(new Reader(new Writer().str8('Ōtākī', 4).done()).str8(), 'Ōt');
  assert.equal(new Reader(new Writer().str8('🏔🏔', 7).done()).str8(), '🏔');
  assert.equal(new Reader(new Writer().str8('Hut', 3).done()).str8(), 'Hut');
});

test('base64 and CRC-32', () => {
  const bytes = new Uint8Array(10001).map((_, i) => i * 7);
  assert.equal(toBase64(bytes), Buffer.from(bytes).toString('base64'));
  assert.deepEqual(fromBase64(toBase64(bytes)), bytes);
  assert.equal(crc32(utf8('123456789')), 0xcbf43926);
  assert.equal(crc32(new Uint8Array(0)), 0);
});
