// node tools/emulator/route.mjs NAME < LINE: a line of [[lat, lon], ...] as a route for the watch, in hex.
import { readFileSync } from 'node:fs';
import { distance, toNztm } from '../../common/phone/geo.ts';
import { encodeSimplified, FINISH } from '../../common/phone/route.ts';

const points = JSON.parse(readFileSync(0, 'utf8')).map(([lat, lon]) => toNztm([lon, lat]));
const metres = points.slice(1).reduce((sum, point, i) => sum + distance(points[i], point), 0);
const route = {
  name: process.argv[2], metres, climb: 0, descent: 0, minutes: metres / 60, loop: false, points, heights: [],
  stops: [{ along: metres, kind: FINISH, id: 0, name: 'Finish' }], marks: [],
};
process.stdout.write(Buffer.from(encodeSimplified(route)).toString('hex'));
