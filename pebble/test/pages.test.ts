// The settings pages in a real browser, each opened as the phone app opens it, a data: URL, and
// talking with its own phone script. SHOTS=folder keeps screenshots.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { join } from 'node:path';
import { after, before, beforeEach, test } from 'node:test';
import { setTimeout as realTimeout } from 'node:timers';
import * as host from './host.ts';
import { onePage } from '../tools/onepage.mjs';
import { openPage as openApp } from '../app/phone/page.ts';
import type { OwnRoute } from '../app/phone/routes.ts';
import { chosen, openPage as openFace } from '../watchface/phone/page.ts';
import { Store } from '../common/phone/store.ts';

globalThis.setTimeout = realTimeout; // host.ts quickens it, and the browser is not quicker
const here = import.meta.dirname, root = join(here, '..');
const { chromium } = createRequire(join(root, '../web/package.json'))('playwright-core');
const condensed = readFileSync(join(root, 'fonts/RobotoCondensed-Regular.ttf'), 'base64');
const condensedBold = readFileSync(join(root, 'fonts/RobotoCondensed-Bold.ttf'), 'base64');

let browser: any, script: ((event: object) => void) | null, faults: string[] = [];
(globalThis as any).Pebble = { addEventListener: (name: string, take: any) => { if (name === 'configmessage') script = take; } };

before(async () => { browser = await chromium.launch({ executablePath: process.env.CHROME_BIN ?? '/usr/bin/google-chrome-stable' }); });
after(() => browser.close());
beforeEach(() => { host.forget(); script = null; faults = []; });

/** As ConfigPageBridge in the phone app: JSON both ways, and `{ error }` if the script is silent. */
const answer = (message: string) => new Promise<string>((resolve) => {
  if (!script) return resolve('{"error":"Bushline did not answer"}');
  script({ data: JSON.parse(message), respond: (reply: unknown) => resolve(JSON.stringify(reply ?? null)) });
});

async function open(project: string, { width = 360, height = 780, text = 100, share = false } = {}) {
  const context = await browser.newContext({ viewport: { width, height }, deviceScaleFactor: 2, isMobile: true, hasTouch: true });
  const page = await context.newPage();
  page.on('pageerror', (error: Error) => faults.push(String(error)));
  page.on('console', (line: any) => { if (line.type() === 'error') faults.push(line.text()); });
  await page.exposeFunction('answerFor', answer);
  await page.addInitScript((share: boolean) => {
    const w = window as any;
    w.Pebble = {
      sendMessage: async (_: string, message: unknown) => JSON.parse(await w.answerFor(JSON.stringify(message))),
      addEventListener: (name: string, take: any) => { if (name === 'ready') setTimeout(() => take({ target: 'pkjs' }), 20); },
    };
    if (!share) return;
    const nav = navigator as any;
    nav.canShare = () => true;
    nav.share = async ({ files: [file] }: { files: File[] }) => { w.shared = [file.name, await file.text()]; };
  }, share);
  await page.goto('data:text/html;charset=utf-8,' + encodeURIComponent(onePage(join(root, project))));
  // An Android phone's own name for the font it has.
  await page.addStyleTag({ content: `@font-face { font-family: sans-serif-condensed; src: url(data:font/ttf;base64,${condensed}); }
    @font-face { font-family: sans-serif-condensed; font-weight: 600; src: url(data:font/ttf;base64,${condensedBold}); }
    html { font-size: ${text}%; }` });
  await page.waitForFunction(() => document.getElementById('said')!.textContent === '');
  return page;
}

async function shot(page: any, name: string) {
  await page.evaluate(() => document.fonts.ready);
  if (process.env.SHOTS) await page.screenshot({ path: join(process.env.SHOTS, name + '.png'), fullPage: true });
}

/** Nothing wider than the phone, nothing cut, everything to touch tall enough, each field with a label. */
async function fits(page: any) {
  assert.deepEqual(await page.evaluate(() => {
    // Not innerWidth: a phone makes that as wide as what does not fit.
    const wrong: string[] = [], wide = document.documentElement.clientWidth;
    if (document.documentElement.scrollWidth > wide) wrong.push('the page is wider than the phone');
    for (const e of document.querySelectorAll<HTMLElement>('button, summary, label, textarea, input:not([type])')) {
      if (!e.checkVisibility()) continue;
      const box = e.getBoundingClientRect(), what = `${e.tagName} ${e.textContent}`;
      if (box.left < 0 || box.right > wide + 0.5 || (e.tagName !== 'INPUT' && e.scrollWidth > e.clientWidth + 1)) wrong.push('cut: ' + what);
      if (e.tagName !== 'LABEL' && box.height < 44) wrong.push('low: ' + what);
    }
    for (const e of document.querySelectorAll<HTMLInputElement>('input:not([hidden]), textarea')) {
      if (!e.labels?.length && !e.getAttribute('aria-label')) wrong.push('no label: ' + e.outerHTML);
    }
    return wrong;
  }), []);
}

const GPX = '<gpx><trk><name>Routeburn Track</name></trk></gpx>';
function app(cost = '') {
  let own: OwnRoute[] = [
    { id: 1, name: 'Milford Track', metres: 53_500, climb: 1849, minutes: 1230 },
    { id: 2, name: 'Mt Te Aroha by the Wairongomai Valley and back', metres: 940, climb: 0, minutes: 14, given: true },
  ];
  let recorded = [
    { started: new Date(2026, 11, 26, 9).getTime() / 1000, name: 'Walk near Mueller Hut', metres: 10_430, seconds: 18_360, climb: 1040, descent: 1036 },
    { started: new Date(2019, 0, 2, 9).getTime() / 1000, name: 'A walk with no line', metres: 7362, seconds: 2520, climb: 10, descent: 12 },
  ];
  const rename = (list: { name: string }[], at: number, name: string) => { list[at] = { ...list[at], name }; };
  let told = 0;
  openApp({
    own: () => own,
    add: async (gpx: string) => {
      if (gpx.includes('crash')) throw new TypeError('x is undefined');
      if (!gpx.includes('<gpx')) throw new Error('This is not a GPX file');
      const route = { id: 3 + own.length, name: /<name>(.*)<\/name>/.exec(gpx)![1], metres: 32_100, climb: 1320, minutes: 700 };
      own = [route, ...own];
      return [route];
    },
    rename: (id: number, name: string) => rename(own, own.findIndex((r) => r.id === id), name),
    remove: (id: number) => { own = own.filter((r) => r.id !== id); },
  } as any, {
    all: () => recorded,
    cost: () => cost,
    gpx: (started: number) => started === recorded[0].started ? GPX : null,
    rename: (id: number, name: string) => rename(recorded, recorded.findIndex((r) => r.started === id), name),
    remove: (id: number) => { recorded = recorded.filter((r) => r.started !== id); },
  } as any, () => { told = own.length; });
  return { routes: () => own, walks: () => recorded, told: () => told };
}
const file = (name: string, text: string, as: BufferEncoding = 'utf8') => ({ name, mimeType: 'application/octet-stream', buffer: Buffer.from(text, as) });

test('routes are listed, added from files and text, renamed and removed', async () => {
  const kept = app(), page = await open('app');
  await fits(page);
  await shot(page, 'app-360');
  assert.match(await page.locator('#routes').innerText(), /Milford Track\s+53\.5 km · 1,849 m climb · 21 h walk\s.*back\s+940 m · 15 min walk/s);

  await page.setInputFiles('#file', [file('a.gpx', GPX), file('b.gpx', GPX.replace('Routeburn', 'Kepler'))]);
  await page.getByText('Added Routeburn Track, Kepler Track').waitFor();
  assert.equal(kept.told(), 4, 'Bushline can hear of them');
  await page.setInputFiles('#file', [file('a.gpx', GPX), file('photo.jpg', 'JFIF')]);
  await page.getByText('Added Routeburn Track. photo.jpg: This is not a GPX file').waitFor();
  await page.setInputFiles('#file', [file('a.gpx', 'crash')]);
  await page.getByText('That did not work. Try again.').waitFor();
  assert.equal(kept.routes().length, 5);
  const named = (encoding: string) => `<?xml version="1.0" encoding="${encoding}"?>${GPX.replace('Routeburn', 'Café')}`;
  await page.setInputFiles('#file', [file('a.gpx', '\ufeff' + named('utf-16'), 'utf16le'), file('b.gpx', named('ISO-8859-1'), 'latin1')]);
  await page.getByText('Added Café Track, Café Track').waitFor();

  await page.getByRole('button', { name: 'Paste GPX text' }).click();
  await fits(page);
  await page.getByLabel('The text of a GPX file').fill(GPX.replace('Routeburn', 'Heaphy'));
  await page.getByRole('button', { name: 'Add', exact: true }).click();
  await page.getByText('Added Heaphy Track').waitFor();
  await page.waitForFunction(() => document.getElementById('paste')!.hidden);
  await shot(page, 'app-added');

  const item = page.locator('.item', { hasText: 'Milford Track' });
  await item.locator('summary').click();
  await item.getByLabel('Name').fill(' Clinton Valley ');
  await item.getByRole('button', { name: 'Save' }).click();
  await page.locator('summary', { hasText: 'Clinton Valley' }).waitFor();
  const renamed = page.locator('.item', { hasText: 'Clinton Valley' });
  await renamed.locator('summary').click();
  await renamed.getByRole('button', { name: 'Remove' }).click();
  await renamed.getByText('Remove Clinton Valley for good?').waitFor();
  await fits(page);
  await shot(page, 'app-remove');
  await renamed.getByRole('button', { name: 'Keep it' }).click();
  await renamed.getByRole('button', { name: 'Remove' }).click();
  await renamed.getByRole('button', { name: 'Remove' }).click();
  await renamed.waitFor({ state: 'detached' });
  assert.ok(!kept.routes().some((r) => r.name === 'Clinton Valley'));
  // Of one that Bushline has it would not be for good.
  const given = page.locator('.item', { hasText: 'Wairongomai' });
  await given.locator('summary').click();
  await given.getByRole('button', { name: 'Remove' }).click();
  await given.getByText('Remove Mt Te Aroha by the Wairongomai Valley and back?').waitFor();
  await fits(page);
  await shot(page, 'app-remove-given');
  assert.deepEqual(faults, []);
});

test('a recorded walk gives its GPX by copying, and by sharing where the phone can', async () => {
  const kept = app(), page = await open('app');
  await page.evaluate(() => document.addEventListener('copy', () => { (window as any).clip = String((document.activeElement as HTMLTextAreaElement).value); }));
  const walk = page.locator('.item', { hasText: 'Mueller Hut' });
  assert.match(await walk.innerText(), /26 Dec.* · 10\.4 km · 5 h 6 min/);
  await walk.locator('summary').click();
  await walk.getByRole('button', { name: 'Copy GPX' }).click();
  await walk.getByText('Copied.').waitFor();
  assert.equal(await page.evaluate(() => (window as any).clip), GPX);
  assert.equal(await walk.getByRole('button', { name: 'Share GPX' }).count(), 0);
  await fits(page);
  await shot(page, 'app-walk');

  await page.evaluate(() => { document.execCommand = () => false; });
  await walk.getByRole('button', { name: 'Copy GPX' }).click();
  assert.equal(await walk.getByLabel('The GPX of this walk').inputValue(), GPX);

  const points = (n: number) => `<trkseg>${'\n<trkpt lat="-44.730812" lon="168.170012"><ele>1260</ele></trkpt>'.repeat(n)}</trkseg>`;
  assert.deepEqual(await page.evaluate(([few, many]: string[]) => {
    const { short } = window as any, less: string = short(many, 400000);
    const bare = many.replace(/><ele>.*?<\/trkpt>/g, '/>'), start = performance.now(), fewer: string = short(bare, 400000);
    return [short(few, 400000) === few, less.length < 400000, less.split('<trkpt').length > 4000, less.endsWith('</trkpt></trkseg>'),
      fewer.length < 400000, fewer.split('/>').length > 4000, performance.now() - start < 500];
  }, [points(100), points(20000)]), Array(7).fill(true));

  assert.ok(await page.locator('#cost').isHidden());
  const lost = page.locator('.item', { hasText: 'no line' });
  await lost.locator('summary').click();
  await lost.getByText('The phone has no line of this walk to give as GPX.').waitFor();
  await lost.getByRole('button', { name: 'Remove' }).click();
  await lost.getByRole('button', { name: 'Remove' }).click();
  await lost.waitFor({ state: 'detached' });
  assert.equal(kept.walks().length, 1);

  const other = await open('app', { share: true });
  await other.locator('.item', { hasText: 'Mueller Hut' }).locator('summary').click();
  await other.getByRole('button', { name: 'Share GPX' }).click();
  await other.waitForFunction(() => (window as any).shared);
  assert.deepEqual(await other.evaluate(() => (window as any).shared), ['Walk near Mueller Hut.gpx', GPX]);
  assert.deepEqual(faults, []);
});

test('a script that stops answering is said to have', async () => {
  app();
  const page = await open('app');
  script = null;
  await page.setInputFiles('#file', file('a.gpx', GPX));
  await page.getByText('The watch app did not answer.').waitFor();
});

test('the face shows what is chosen, and each choice goes to the watch', async () => {
  const store = new Store(1000);
  let told = 0;
  openFace(store, () => { told++; });
  assert.deepEqual(chosen(store), new Uint8Array(0));
  const page = await open('watchface');
  await fits(page);
  await shot(page, 'face-360');
  assert.ok(await page.getByLabel('Topo, stacked').isChecked());
  assert.ok(await page.getByLabel('Every 10 minutes').isChecked());
  // Only the smaller figures have room for a line of words.
  assert.ok(await page.getByText('Also show').isHidden());
  await page.getByText('Hands').click();
  await page.locator('label', { hasText: '8 km' }).click();
  await page.getByText('Grid reference').click();
  await page.getByText('Every 20 minutes').click();
  await page.waitForFunction(() => document.getElementById('said')!.textContent === '');
  while (told < 4) await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(chosen(store), Uint8Array.from([2, 3, 2, 20]));
  await shot(page, 'face-chosen');
  const again = await open('watchface', { width: 412 });
  assert.ok(await again.getByLabel('Grid reference').isChecked());
  await shot(again, 'face-412');
  assert.deepEqual(faults, []);
});

test('both fit narrow and wide phones, with large text', async () => {
  app('detail');
  for (const [width, text] of [[320, 100], [320, 200], [412, 100]]) {
    const page = await open('app', { width, text });
    for (const summary of await page.locator('.item > summary').all()) await summary.click();
    await fits(page);
    await shot(page, `app-${width}-${text}`);
  }
  openFace(new Store(1000), () => {});
  for (const [width, text] of [[320, 100], [320, 200]]) {
    const page = await open('watchface', { width, text });
    await fits(page);
    await shot(page, `face-${width}-${text}`);
  }
});
