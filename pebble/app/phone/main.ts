import { Writer } from '../../common/phone/bytes.ts';
import { ASK, BY_APP, TELL } from '../../common/phone/messages.ts';
import { Files } from '../../common/phone/files.ts';
import { Radio } from '../../common/phone/radio.ts';
import { Store } from '../../common/phone/store.ts';
import { readKeys, sendTiles } from '../../common/phone/tiles.ts';
import { Where } from '../../common/phone/where.ts';
import { Handover } from './handover.ts';
import { openPage } from './page.ts';
import { Places } from './places.ts';
import { Routes } from './routes.ts';
import { Walks } from './walks.ts';

const store = new Store(300000);
const files = new Files(store, () => radio.greet());

const radio: Radio = new Radio(() => new Writer().u32(files.mapId()).done(), {
  [ASK.where]: (body) => where.ask(body.u8(), body.left ? body.u8() : 0),
  [ASK.tiles]: (body) => { sendTiles(radio, files.map(), readKeys(body), TELL.tiles); },
  [ASK.keep]: (body) => { sendTiles(radio, files.map(), readKeys(body), TELL.keep); },
  [ASK.list]: (body) => { places.list(body); },
  [ASK.card]: (body) => { places.card(body); },
  [ASK.route]: (body) => { routes.ask(body); },
  [ASK.walk]: (body) => {
    walks.told(body);
    // The watch keeps a walk that has ended until it sees this.
    body.at = 0;
    radio.send(TELL.walk, body.take(5));
    handover.more();
  },
  [ASK.line]: (body) => { handover.told(body); },
  [ASK.line | BY_APP]: (body) => { handover.passed(body); },
});
const walks = new Walks(store);
const routes = new Routes(radio, files, store, walks, (id) => places.flags(id));
const places = new Places(radio, store, routes);
const handover = new Handover(radio, store, walks, routes);
const where = new Where(radio, (p) => files.height(p), (p, height) => walks.saw(p, height));
openPage(routes, walks, () => handover.more());
