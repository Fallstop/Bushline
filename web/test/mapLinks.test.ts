import assert from 'node:assert/strict';
import test from 'node:test';
import { docLink, mapLink, pastedLocation, pinLink } from '../src/lib/mapLinks.ts';

const resolve = (part: string) => new URL(part, 'https://bushline.test/');

test('Location links only send the site root over the network, preserving a name and coordinate locally', () => {
  const name = 'Te Pūkeko & pā + 2 / #1? ā = 3';
  const url = resolve(pinLink([-176.4875612, -43.8119534], name));
  assert.equal(url.search, '');
  assert.deepEqual(mapLink(url), {kind:'pin', at:[-176.487561,-43.811953], name});
  assert.deepEqual(mapLink(resolve(pinLink([170, -40]))), {kind:'pin', at:[170,-40], name:undefined});
});

test('An ordinary camera, a spoofed ID, outside coordinates and malformed shares do not open a page', () => {
  for (const link of ['#map=15/-41/174', '#pin=1', '#pin=1&map=12/91/170', '#pin=1&map=4//174',
    '#pin=1&map=12/-43/181','#pin=1&map=x/-39/174','#doc=../doc', '?doc=https://example.invalid/']) {
    assert.equal(mapLink(resolve(link)), undefined);
  }
  assert.equal(mapLink(resolve('#map=12/-41/173&pin=1&label=Ridge%0A%E2%80%AE'))?.kind,'pin');
});

test('DOC links still open from old queries as well as fragments with feature-local camera hints', () => {
  for (const id of ['doc:ABTASCOT-HS01-HT01','doc-walk:01e52']) {
    assert.deepEqual(mapLink(resolve('?doc=' + encodeURIComponent(id))), {kind:'doc', id});
    const hash = docLink(id, [167.9,-44.9], true);
    assert.match(hash, /^#map=10\/-44.900000\/167.900000&doc=/);
    assert.deepEqual(mapLink(resolve(hash)), {kind:'doc', id});
  }
});

test('pasted links keep the pin name and accept a matching Android share card as data', () => {
  const at: [number,number] = [174.75321,-41.23456], name = 'Te Kāinga & Ōtari';
  assert.deepEqual(pastedLocation(resolve(pinLink(at, name)).href), { kind:'pin', at, name });
  const card = [name,'-41.23456, 174.75321','NZTM E 1741999 N 5423777',
    'https://www.openstreetmap.org/?mlat=-41.23456&mlon=174.75321#map=16/-41.23456/174.75321'];
  assert.deepEqual(pastedLocation(card.join('\n')), {kind:'pin', at, name});
  card[1] = '-45, 171';
  assert.equal((pastedLocation(card.join('\r\n')) as { name?:string }).name, undefined);
  assert.deepEqual(pastedLocation('geo:0,0?q=-41.23456%2C174.75321(Te+K%C4%81inga+%26+%C5%8Ctari)'), {kind:'pin',at,name});
  assert.deepEqual(pastedLocation('https://any.example/#map=14/-44/170&doc=doc%3AM'), {kind:'doc',id:'doc:M'});
  for (const bad of ['file:///secret?q=-41,174', 'https://t@any.example/#map=14/-44/170&pin=1',
    'https://any.example/#map=14/-44/170&doc=doc%3A..%2FM', 'https://any.example/#map=29/-44/170&pin=1',
    'https://any.example/#map=14/-44/170&pin=1&label=%', 'not a link', 'geo:0,0?q=%']) assert.equal(pastedLocation(bad), undefined);
});
