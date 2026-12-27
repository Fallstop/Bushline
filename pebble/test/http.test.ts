import assert from 'node:assert/strict';
import { beforeEach, test } from 'node:test';
import { asked, serve } from './host.ts';
import { HttpError, jsonSince, read } from '../common/phone/http.ts';

const file = new Uint8Array(100).map((_, i) => i);
beforeEach(() => serve((_, headers) => {
  const range = /^bytes=(\d+)-(\d+)$/.exec(headers.Range ?? '');
  return range ? { status: 206, body: file.subarray(+range[1], +range[2] + 1) } : { status: 200, body: file };
}));

test('reads a file, and a range of it', async () => {
  assert.deepEqual(await read('/f'), file);
  assert.deepEqual([...await read('/f', 0, 0)], [0]);
  assert.deepEqual([...await read('/f', 10, 12)], [10, 11, 12]);
  assert.equal(asked[2].headers.Range, 'bytes=10-12');
});

test('a whole file is never taken for a range', async () => {
  serve(() => ({ status: 200, body: file }));
  await assert.rejects(read('/f', 10, 12), { status: 200 });
  await assert.rejects(read('/f', 10, 9), { status: 200 });
  assert.equal(asked.length, 2);
});

test('a short range is asked for again, once', async () => {
  let left = 1;
  serve(() => ({ status: 206, body: file.subarray(0, left-- ? 2 : 3) }));
  assert.equal((await read('/f', 0, 2)).length, 3);
  serve(() => ({ status: 206, body: file.subarray(0, 2) }));
  await assert.rejects(read('/f', 0, 2), HttpError);
  assert.equal(asked.length, 2);
});

test('no signal, silence and a failing server get one more try; a refusal does not', async () => {
  for (const [server, status] of [[() => null, 0], [() => 'silence', 0], [() => ({ status: 503 }), 503]] as const) {
    serve(server);
    await assert.rejects(read('/f'), { status });
    assert.equal(asked.length, 2);
  }
  serve(() => ({ status: 404 }));
  await assert.rejects(jsonSince('/f', null), { status: 404 });
  assert.equal(asked.length, 1);
});

test('JSON, and JSON only when it has changed', async () => {
  serve((_, headers) => headers['If-None-Match'] === '"a"' ? { status: 304 } : { status: 200, body: '{"x":1}', headers: { etag: '"a"' } });
  assert.deepEqual(await jsonSince('/j', null), { body: { x: 1 }, etag: '"a"' });
  assert.equal(await jsonSince('/j', '"a"'), null);
  // The page of a network that wants a login.
  serve(() => ({ status: 200, body: '<html>' }));
  await assert.rejects(jsonSince('/j', null), { status: 200 });
  assert.equal(asked.length, 1);
});
