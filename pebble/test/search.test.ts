import assert from 'node:assert/strict';
import { test } from 'node:test';
import data from '../app/phone/places.json' with { type: 'json' };
import { readName, search } from '../app/phone/search.ts';

const guide = data as unknown as { stays: (string | number)[][]; walks: (string | number)[][] };
const places = [...guide.stays.map((s) => ({ name: String(s[5]), e: +s[2], n: +s[3] })), ...guide.walks.map((w) => ({ name: String(w[3]), e: +w[1], n: +w[2] }))]
  .map((p) => ({ ...p, read: readName(p.name) }));
const AORAKI = [1368000, 5160000], TARARUA = [1800000, 5480000];
const find = (words: string, [e, n] = AORAKI) => search(words, places, (p) => p.read, (p) => Math.hypot(p.e - e, p.n - n)).map((p) => p.name);

test('what a dictation engine writes finds the place first', () => {
  const said: [words: string, name: string][] = [
    ['Mueller hut', 'Mueller Hut'], ['miller hut', 'Mueller Hut'], ['muller hut.', 'Mueller Hut'], ['Mueller Hut, Mount Cook', 'Mueller Hut'],
    ['mount fyffe hut', 'Mt Fyffe Hut'], ['Mt. Fife', 'Mt Fyffe Hut'], ['mount sommers track', 'Mount Somers Track'],
    ['saint james walkway', 'St James Walkway'], ['st james', 'St James Walkway'], ['Saint Winifreds hut', 'St Winifreds Hut'],
    ['why carry moana', 'Lake Waikaremoana Track'], ['wakaremoana track', 'Lake Waikaremoana Track'], ['otaki forks', 'Ōtaki Forks Campsite'],
    ['manga te popo hut', 'Mangatepopo Hut'], ['Lux more hut', 'Luxmore Hut'], ['spear grass hut', 'Speargrass Hut'], ['pack horse', 'Packhorse Hut'],
    ['Hurunui number three hut', 'Hurunui No. 3 Hut'], ['three mile hut', 'Three Mile Stream Hut'], ['Arthurs pass', "Arthur's Pass Walking Track"],
    ['lake angelus', 'Angelus Hut'], ['angeles hut', 'Angelus Hut'], ['rootburn track', 'Routeburn Track'], ['Copeland track to welcome flat', 'Copland Track to Welcome Flat Hut'],
    ['the hooker valley track please', 'Hooker Valley Track'], ['valley hooker', 'Hooker Valley Track'], ['camp stream hut', 'Camp Stream Hut'],
    ['campsite french pass', 'French Pass Campsite'], ['Cape rain ga', 'Cape Reinga/Te Rerenga Wairua Lighthouse Walk'], ['te kauwae a maui', 'Cape Kidnappers/Te Kauwae-a-Māui Route'],
  ];
  for (const [words, name] of said) assert.equal(find(words)[0], name, `${words}: ${find(words).slice(0, 4).join(' | ')}`);
});

test('the first words of a long name are its name', () => {
  const said: [string, string][] = [['southern circuit', 'Southern Circuit Stewart Island/Rakiura'], ['copland track', 'Copland Track to Welcome Flat Hut'], ['kepler', 'Kepler Track']];
  for (const [words, name] of said) assert.equal(find(words)[0], name, `${words}: ${find(words).slice(0, 4).join(' | ')}`);
});

test('the kind may be left out, and tells two apart when it is said', () => {
  assert.ok(find('welcome flat').slice(0, 2).includes('Welcome Flat Hut'));
  assert.equal(find('welcome flat hut')[0], 'Welcome Flat Hut');
  assert.equal(find('welcome flat campsite')[0], 'Welcome Flat Campsite');
  assert.ok(find('route burn').every((name) => /Routeburn/.test(name)));
});

test('the nearest comes first among places of one name', () => {
  const crows = places.filter((p) => p.name === 'Crow Hut');
  assert.ok(crows.length > 1);
  for (const at of [AORAKI, TARARUA]) {
    const found = search('crow hut', places, (p) => p.read, (p) => Math.hypot(p.e - at[0], p.n - at[1])).filter((p) => p.name === 'Crow Hut');
    const far = found.map((p) => Math.hypot(p.e - at[0], p.n - at[1]));
    assert.equal(found.length, crows.length);
    assert.deepEqual(far, [...far].sort((a, b) => a - b));
  }
});

test('a kind alone is the nearest of them, and three letters are the start of a word', () => {
  assert.ok(find('hut').slice(0, 20).every((name) => /hut/i.test(name)));
  assert.ok(find('Mue').includes('Mueller Hut'));
  assert.ok(find('Kap').every((name) => name.normalize('NFD').replace(/[\u0300-\u036f]/g, '').split(/[^A-Za-z]+/).some((word) => /^kap/i.test(word))));
});

test('nonsense finds nothing', () => {
  for (const words of ['', '   ', '?!', 'xylophone', 'zzz', 'the']) assert.deepEqual(find(words), [], words);
});

test('places are found by their own names', () => {
  const some = places.filter((_, i) => i % 25 === 0);
  const lost = some.filter((p) => p.read.said.length && !find(p.name, [p.e, p.n]).slice(0, 5).includes(p.name)).map((p) => p.name);
  assert.deepEqual(lost, []);
});
