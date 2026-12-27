import { distance, gridReference, type EN } from '../../common/phone/geo.ts';
import { KIND } from '../../common/phone/messages.ts';
import places from './places.json' with { type: 'json' };

const PASSED_M = 150, NEAR_M = 3000;
const DAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

const stays = places.stays as unknown as [number, number, number, number, number, string][];
const walks = places.walks as unknown as [number, number, number, string][];

/** The hut it went to, or else a campsite or shelter: of those it passed, the one furthest from the start. */
function wentTo(line: EN[]): string | null {
  const east = line.map(([e]) => e), north = line.map(([, n]) => n);
  const least = (all: number[]) => all.reduce((a, b) => Math.min(a, b)) - PASSED_M, most = (all: number[]) => all.reduce((a, b) => Math.max(a, b)) + PASSED_M;
  const [w, s, e, n] = [least(east), least(north), most(east), most(north)];
  let best: string | null = null, score = -1;
  for (const [, kind, x, y, , name] of stays) {
    if (x < w || x > e || y < s || y > n || !line.some((p) => distance(p, [x, y]) <= PASSED_M)) continue;
    const worth = distance(line[0], [x, y]) * (kind === KIND.hut ? 2 : 1);
    if (worth > score) { score = worth; best = name; }
  }
  return best;
}

/** The hut or walk nearest to where it began. */
function near(start: EN): string | null {
  let best: string | null = null, least = NEAR_M;
  const see = (e: number, n: number, name: string) => {
    const away = distance(start, [e, n]);
    if (away < least) { least = away; best = name; }
  };
  for (const [, , e, n, , name] of stays) see(e, n, name);
  for (const [, e, n, name] of walks) see(e, n, name);
  return best;
}

/** "Routeburn Flats Hut, Sat 27 Dec", with the time as well if that is one of `taken`. `started` is in seconds. */
export function walkName(line: EN[], started: number, taken: string[]): string {
  const place = line.length ? wentTo(line) ?? near(line[0]) ?? gridReference(...line[0]) : 'Walk';
  const at = new Date(started * 1000), two = (v: number) => ('0' + v).slice(-2);
  const name = `${place}, ${DAYS[at.getDay()]} ${at.getDate()} ${MONTHS[at.getMonth()]}`;
  return taken.indexOf(name) < 0 ? name : `${name}, ${two(at.getHours())}:${two(at.getMinutes())}`;
}
