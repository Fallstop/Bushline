// Runs in the emulator's engine, which has less than any phone: see engine.py.
import { forget, serve } from './host.ts';
import { Alerts, placeId } from '../common/phone/alerts.ts';
import { fromBase64, fromUtf8, toBase64 } from '../common/phone/bytes.ts';
import { toNztm } from '../common/phone/geo.ts';
import { readGpx, writeGpx } from '../common/phone/gpx.ts';
import { Heights } from '../common/phone/heights.ts';
import { jsonSince, read } from '../common/phone/http.ts';
import { lineOf, Network } from '../common/phone/network.ts';
import * as route from '../common/phone/route.ts';
import { Store } from '../common/phone/store.ts';

const host = globalThis as any;

// Python moves the clock on when nothing else is left to run.
const timers: { id: number; at: number; run: () => void }[] = [];
let clock = 0, ids = 0;
host.setTimeout = (run: () => void, ms: number) => { timers.push({ id: ++ids, at: clock + ms, run }); return ids; };
host.clearTimeout = (id: number) => { const i = timers.findIndex((t) => t.id === id); if (i >= 0) timers.splice(i, 1); };
host.nextTimer = () => {
  const next = timers.sort((a, b) => a.at - b.at).shift();
  if (next) { clock = next.at; next.run(); }
  return !!next;
};

const check = (what: string, right: boolean) => { if (!right) throw new Error(what); };

/** Each argument is the text of a golden file, the pack's in base64. `result` is set to the times, or what went wrong. */
host.start = (networkText: string, routesText: string, heightsText: string, packText: string) => {
  const times: { [what: string]: number } = {};
  let since = Date.now();
  const lap = (what: string) => { times[what] = Date.now() - since; since = Date.now(); };

  async function all() {
    const network = JSON.parse(networkText), pack = fromBase64(packText);
    let refused = 0;
    serve((url, headers) => {
      if (url === '/topo/network.json') return refused++ ? { status: 200, body: '{"url":"/n"}' } : null;
      const range = headers.Range.slice(6), [first, last] = range.split('-').map(Number);
      return { status: 206, body: url === '/n' ? fromBase64(network.reads[range]) : pack.subarray(first, last + 1) };
    });
    since = Date.now();
    const net = await Network.open(read, (await jsonSince<{ url: string }>('/topo/network.json', null))!.body.url);
    lap('open the network');
    let walk;
    for (const { name, from, to, km } of network.walks) {
      const found = await net.routeBetween(from, to);
      lap('route: ' + name);
      check(name, (found.metres / 1000).toFixed(2) === km.toFixed(2));
      walk = walk || found;
    }
    const { points, marks } = lineOf(walk!.runs), blank = { climb: 0, descent: 0, minutes: 0, loop: false, heights: [], stops: [] };
    const blob = route.encodeSimplified({ ...blank, name: 'Ōtākī', metres: walk!.metres, points, marks });
    check('name', route.decode(blob).name === 'Ōtākī');
    lap(`encode ${points.length} points in ${blob.length} bytes`);
    for (const { input, hex } of JSON.parse(routesText))
      check(input.name, [].map.call(route.encode(input), (b: number) => (b < 16 ? '0' : '') + b.toString(16)).join('') === hex);
    lap('encode the golden routes');

    const [[e, n, metres]] = JSON.parse(heightsText);
    const heights = new Heights(read, { url: '/h', headBytes: pack[12] | pack[13] << 8 | pack[14] << 16 });
    check('height', Math.abs((await heights.heightAt(e, n))! - metres) < 0.001);
    lap('read a height');

    const fixes = Array.from({ length: 10000 }, (_, i) => ({ at: [175, -41 - i / 1e5] as [number, number], height: i, time: i * 1000 }));
    const text = writeGpx('Walk', fixes);
    lap('write 10,000 points of GPX');
    const line = readGpx(text).lines[0].points.map((p) => toNztm(p.at));
    lap('read them back');
    check('gpx', line.length === 10000);

    forget();
    const store = new Store(1000), id = placeId('doc:HUT');
    serve(() => ({ status: 200, body: JSON.stringify({ schemaVersion: 1, dataset: 'doc-guide', checkedAt: '2026-12-27T08:00:00Z',
      features: [{ id: 'doc:HUT', properties: { alerts: [{ heading: 'Closed', blocks: [['p', 'By Ōtākī']] }] } }] }) }));
    check('alerts', await new Alerts('/a', store).refresh() && new Alerts('/a', store).at(id)[0].text === 'By Ōtākī');
    check('store', store.put('x', blob.subarray(0, 300)) && toBase64(store.bytes('x')!) === toBase64(blob.subarray(0, 300)));
    check('utf8', fromUtf8(new Uint8Array([0xf0, 0x9f, 0x8f, 0x94])) === '🏔');
  }
  all().then(() => { host.result = JSON.stringify(times); }, (error) => { host.result = String(error) + '\n' + error.stack; });
};
