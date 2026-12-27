import assert from 'node:assert/strict';
import { beforeEach, test } from 'node:test';
import * as host from './host.ts';
import { Store } from '../common/phone/store.ts';

const HOUR = 3600000;
const some = (fill: number) => new Uint8Array(30).fill(fill); // 40 characters of base64
beforeEach(host.forget);

test('documents stay, across starts', () => {
  new Store(0).set('settings', { night: true });
  assert.deepEqual(new Store(0).get('settings'), { night: true });
  new Store(0).remove('settings');
  assert.equal(new Store(0).get('settings'), null);
});

test('a torn document reads as none, and empty bytes as empty', () => {
  host.kept.set('doc/stored-bytes', '{"entr');
  const store = new Store(10);
  assert.ok(store.put('a', new Uint8Array(0)));
  assert.deepEqual(store.bytes('a'), new Uint8Array(0));
  store.put('b', some(1).subarray(0, 6));
  host.kept.set('bytes/b', host.kept.get('bytes/b')!.slice(0, 4));
  assert.equal(store.bytes('b'), null);
});

test('a phone with no room left still reads what it has', () => {
  let now = 0;
  const store = new Store(1000, () => now);
  store.set('x', 1);
  store.put('a', some(1));
  host.fill();
  now += HOUR;
  assert.equal(store.set('x', 2), false);
  assert.equal(store.put('b', some(2)), false);
  assert.equal(store.get('x'), 1);
  assert.deepEqual(['a', 'b'].map((key) => store.bytes(key)), [some(1), null]);
});

test('the least recently used bytes go first', () => {
  let now = 0;
  const store = new Store(120, () => now);
  for (const key of ['a', 'b', 'c']) { assert.ok(store.put(key, some(1))); now += HOUR; }
  assert.deepEqual(store.bytes('a'), some(1));
  now += HOUR;
  assert.ok(new Store(120, () => now).put('d', some(4)));
  const later = new Store(120, () => now);
  assert.deepEqual(['a', 'b', 'c', 'd'].map((key) => !!later.bytes(key)), [true, false, true, true]);
  assert.equal([...host.kept.keys()].filter((key) => key.startsWith('bytes/')).length, 3);
});

test('bytes that cannot fit are refused, and nothing is lost for them', () => {
  const store = new Store(120);
  for (const key of ['a', 'b', 'c']) store.put(key, some(1));
  assert.equal(store.put('d', new Uint8Array(100)), false);
  assert.deepEqual(['a', 'b', 'c', 'd'].map((key) => !!store.bytes(key)), [true, true, true, false]);
  assert.ok(store.put('a', some(9)));
  assert.deepEqual(store.bytes('a'), some(9));
});

test('nothing is written twice', () => {
  const store = new Store(1000, () => 0);
  store.set('x', [1]);
  store.put('a', some(1));
  const before = host.writes;
  store.set('x', [1]);
  store.put('a', some(1));
  store.bytes('a');
  assert.equal(host.writes, before);
});
