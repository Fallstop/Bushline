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
