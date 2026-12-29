import assert from 'node:assert/strict';
import { test } from 'node:test';
import { runsApp } from '../src/lib/android.ts';

const chrome = 'Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Mobile Safari/537.36';
const firefox = (version: number) => `Mozilla/5.0 (Android ${version}; Mobile; rv:146.0) Gecko/146.0 Firefox/146.0`;
const hints = (platformVersion: string) => ({ getHighEntropyValues: async () => ({ platformVersion }) });

test('the app is suggested only where it installs', async () => {
  assert.equal(await runsApp({ userAgent: chrome, userAgentData: hints('16.0.0') }), true);
  assert.equal(await runsApp({ userAgent: chrome, userAgentData: hints('12.0.0') }), false);
  assert.equal(await runsApp({ userAgent: firefox(13) }), true);
  assert.equal(await runsApp({ userAgent: firefox(12) }), false);
  assert.equal(await runsApp({ userAgent: 'Mozilla/5.0 (X11; Linux x86_64) Chrome/143.0.0.0', userAgentData: hints('7.3.9') }), false);
  assert.equal(await runsApp({ userAgent: 'Mozilla/5.0 (iPhone; CPU iPhone OS 19_0 like Mac OS X)' }), false);
});

test('a refused version question suggests nothing', async () => {
  assert.equal(await runsApp({ userAgent: chrome, userAgentData: { getHighEntropyValues: () => Promise.reject(new Error('denied')) } }), false);
});
