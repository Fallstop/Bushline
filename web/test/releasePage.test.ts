import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
// @ts-expect-error a plain script
import { fill, newest } from '../scripts/release-page.mjs';

const page = readFileSync(new URL('../download.html', import.meta.url), 'utf8');
const apk = { name: 'bushline-0.1.0-build12.apk', size: 37_430_449, digest: 'sha256:' + 'ab'.repeat(32),
  browser_download_url: 'https://github.com/Fallstop/Bushline/releases/download/v0.1.0-build.12/bushline-0.1.0-build12.apk' };
const release = { tag_name: 'v0.1.0-build.12', html_url: 'https://github.com/Fallstop/Bushline/releases/tag/v0.1.0-build.12', assets: [{ name: 'SHA256SUMS' }, apk] };

test('the download page names the newest release, and leaves nothing unfilled', () => {
  const out = fill(page, release);
  for (const part of [`class="get" href="${apk.browser_download_url}"`, '<dd>0.1.0 (12)</dd>', '<dd>37 MB</dd>', `<a href="${release.html_url}">`])
    assert.ok(out.includes(part), part);
  assert.doesNotMatch(out, /__[A-Z]/);
});

test('a release that is not one APK of Bushline stops the deploy', () => {
  for (const bad of [{ tag_name: 'data-2026' }, { assets: [] }, { assets: [apk, apk] }, { assets: [{ ...apk, digest: null }] },
    { assets: [{ ...apk, browser_download_url: 'https://elsewhere.test/a.apk' }] }]) assert.throws(() => fill(page, { ...release, ...bad }), /not a release/);
});

test('the newest release of the app counts, a pre-release too, but no draft', () => {
  const at = (tag_name: string, more = {}) => ({ tag_name, draft: false, prerelease: false, ...more });
  const all = [at('v0.1.0-build.9'), at('v0.1.0-build.12', { prerelease: true }), at('v0.1.0-build.13', { draft: true }), at('data-anchorage-2026.11.01.1', { prerelease: true }), at('v0.0.9-build.99')];
  assert.equal(newest(all).tag_name, 'v0.1.0-build.12');
  assert.equal(newest([at('v0.1.0-build.99'), at('v0.2.0-build.1')]).tag_name, 'v0.2.0-build.1');
  assert.throws(() => newest([at('data-2026')]), /no release/);
});
