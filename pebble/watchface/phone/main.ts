import { Writer } from '../../common/phone/bytes.ts';
import { ASK } from '../../common/phone/messages.ts';
import { Radio } from '../../common/phone/radio.ts';
import { Store } from '../../common/phone/store.ts';
import { Where } from '../../common/phone/where.ts';
import { Files } from '../../common/phone/files.ts';
import { readKeys, sendTiles } from '../../common/phone/tiles.ts';
import { chosen, openPage } from './page.ts';
import { sendRelief } from './relief.ts';

const store = new Store(300000);
const files = new Files(store, () => radio.greet());

const radio: Radio = new Radio(() => new Writer().u32(files.mapId()).put(chosen(store)).done(), {
  [ASK.where]: (body) => where.ask(body.u8(), body.left ? body.u8() : 0),
  [ASK.tiles]: (body) => { sendTiles(radio, files.map(), readKeys(body)); },
  [ASK.relief]: (body) => { sendRelief(radio, files.heights(), body); },
});
const where = new Where(radio, (p) => files.height(p));
openPage(store, () => radio.greet());
