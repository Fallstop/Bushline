import { test } from 'node:test';
import assert from 'node:assert/strict';
import { distance, fold, type LngLat } from '../src/lib/geo.ts';
import { closestNames, entry, findPlaces, rank } from '../src/lib/gazetteer.ts';

const from: LngLat = [174.7,-41.3];
function place(name: string, type: string, at: LngLat, alias?: string) {
  return entry({ id: name + type, properties: { name, type, alt: alias ? [{ name: alias }] : undefined, official: true }, geometry: { coordinates: at } });
}

test('gazetteer favours exact towns and nearby exact names, searches aliases once per place', () => {
  const candidates = [
    place('Taupō Stream','Stream',from), place('Taupō','Bay',[173,-41]),
    place('Taupō','Town',[176.07,-38.68]), place('Lake Taupō','Lake',[176.03,-38.73],'Taupo'),
    place('Mount Taranaki','Mountain',[174.06,-39.3],'Mount Egmont'),
  ];
  assert.deepEqual(findPlaces(candidates,fold('TAUPO'),from,4).map((f) => f.id),
    ['TaupōTown','TaupōBay','Lake TaupōLake','Taupō StreamStream']);
  assert.equal(findPlaces(candidates,'egmont',from)[0].name,'Mount Taranaki');
  assert.equal(findPlaces(candidates,'tau',from).length,4);
  assert.equal(fold("O’Nēill's / Bay"),'oneills bay');
  assert.deepEqual(findPlaces(candidates,'',from),[]);
});

test('short and long forms of a word find the same names as they are typed', () => {
  const names = ['Mount Tasman', 'Mt Alford Scenic Reserve', 'Mountain House', 'Saint Bathans', 'St. Arnaud', 'Stewart Island', 'Ward St'];
  const entries = names.map((name, i) => place(name,'Hill',[174.7,-41.3-i/10]));
  const find = (q: string) => findPlaces(entries,fold(q),from).map(p => p.name);
  for (const [short, long] of [['Mt Tasman','Mount Tasman'],['Mt Alford','Mount Alford'],['St Bathans','Saint Bathans'],['St. Arnaud','Saint Arnaud']]) {
    assert.deepEqual(find(short),find(long));
    for (const q of [short,long]) for (let n=1; n<=q.length; n++) {
      assert.ok(find(q.slice(0,n)).some(name => fold(name).startsWith(fold(long))),q.slice(0,n));
    }
  }
  assert.deepEqual(find('mt'),names.slice(0,3));
  assert.deepEqual(find('St '),names.slice(3));
  assert.deepEqual(find('ward st'),['Ward St']);
  const huts = ['Mt Arthur Hut','Branch Bivvy'].map(name => ({ folded:fold(name), at:from }));
  assert.deepEqual(closestNames([huts],fold('Mount Arthur Hut'),from),[huts[0]]);
  assert.deepEqual(closestNames([huts],fold('Branch Bivouac'),from),[huts[1]]);
});

test('one key for every way a word is printed', () => {
  for (const names of [['Mt Tasman','Mt. Tasman','MOUNT TASMAN'],['Burnett Mts Easement','Burnett Mountains Easement'],
    ['Hollyford Tk - Hidden Falls','Hollyford Track/Hidden Falls'],['Loop/Nature Tks','Loop/Nature Tracks'],['Dunlop Stm','Dunlop Stream'],
    ['St James W/Way','Saint James W/Way'],['Mt St Mary','Mount Saint Mary'],['Back Ridge Biv','Back Ridge Bivvy','Back Ridge Bivy','Back Ridge Bivouac']]) {
    assert.equal(new Set(names.map(fold)).size,1,names[0]);
  }
  for (const plain of ['mtb track','mountain house','stewart island','scarborough st','tkb','stmt']) assert.equal(fold(plain),plain);
});

test('DOC ranking matches a full stable sort across sources and filters before limiting', () => {
  const from: LngLat = [174,-41];
  const rows = Array.from({ length: 2500 },(_,i) => ({
    id:i, folded:['taupo', 'taupo lookout','west taupo hut','motutaupo','lake'][i%5],
    at: [174+(i%16)/100,-41] as LngLat, point:i%111 === 0,
  }));
  const groups = [rows.slice(0,1600),rows.slice(1600)];
  for (const q of ['taupo','tau','hut','mo','west','missing']) for (const points of [false,true]) {
    const ok = (r: typeof rows[number]) => !points || r.point;
    const expected = rows.filter(r => ok(r) && r.folded.includes(q)).sort((a,b) =>
      rank(a.folded,q)-rank(b.folded,q) || distance(from,a.at)-distance(from,b.at)).slice(0,30);
    assert.deepEqual(closestNames(groups,q,from,ok),expected);
  }
});

test('fast folding preserves apostrophes, spacing and Unicode search rules', () => {
  const inputs = ['a', '13 First Street', 'TŪRANGI', "D'Urville", 'ʻA', 'pā  4', '1 2', '3\n', 'Aa', '', '𝕋', 'Ḁ'];
  for (let i=0; i<128; i++) inputs.push('A' + String.fromCharCode(i) + 'B');
  for (const name of inputs) {
    const reference = name.normalize('NFD').replace(/[\p{M}'’ʻ]/gu, '').toLowerCase().replace(/[^\p{L}\p{N}]+/gu, ' ').trim();
    assert.equal(fold(name), reference);
  }
});
