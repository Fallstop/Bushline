import type { Alert } from '../../common/phone/alerts.ts';
import { readName, type Name } from './search.ts';

// DOC's alerts have no kind, so what one means for a walker is read from its heading. Only a heading
// that says the place itself is shut, with no dates to it, makes the place "Closed": the rest say
// so in DOC's own words.

const FEES = /\bfees?\b/i;
const STOPS = /\bclos(ed|ure|ures|ing)\b|\bunavailable\b|\bdestroyed\b|\bno (through-)?access\b|\binaccessible\b|\bdo not enter\b|\bwash(ed )?out\b|\bunsafe\b|\bpermanently\b|can't be completed|\bavoid\b|\bdangerous\b|\bhazardous\b/i;
const SMALL = /\b(fires|fire ?pits?|fireplace|toilets?|heating|heater|range|bbq|shower|platform|car park|foreshore)\b/i;
const OVER = /\b(re-?opened|reroute completed)\b/i;
const DATED = /\b(\d{1,2} )?(January|February|March|April|May|June|July|August|September|October|November|December)\b/;
const LATER = /\bwill (be )?close/i;
const SHUT = /^( tracks?)? ?(is |are )?(now |temporarily |permanently |currently )*(closed|temporary closure|unavailable|destroyed)\b/i;

const WAYS = ['track', 'walk', 'route', 'loop'];

/** What is in the way of a visit comes first. `grave` is how many of them that is. */
export interface Notices { alerts: Alert[]; grave: number; closed: boolean }

const stops = (heading: string) => STOPS.test(heading) && !SMALL.test(heading) && !OVER.test(heading);

function shut(name: string, { heading, text }: Alert): boolean {
  if (DATED.test(heading) || LATER.test(text) || !stops(heading)) return false;
  const words = heading.split(' ');
  const end = words.findIndex((_, i) => SHUT.test(words.slice(i).join(' ')));
  if (end < 1) return false;
  return samePlace(readName(words.slice(0, end).join(' ')), readName(name));
}

/** "Tatare Tunnel Walk" is Tatare Tunnels Walk, and "Cameron Lookout" is Cameron Lookout Walk. A hut and its track are two. */
function samePlace(a: Name, b: Name): boolean {
  const [one, other] = [a, b].map(({ said }) => said.join().replace(/s\b/g, ''));
  return one === other && (a.kinds.concat(b.kinds).every((kind) => WAYS.indexOf(kind) >= 0) || a.kinds.join() === b.kinds.join());
}

export function sift(name: string, all: Alert[]): Notices {
  const alerts = all.filter((a) => !FEES.test(a.heading));
  const closed = alerts.filter((a) => shut(name, a));
  const grave = [...closed, ...alerts.filter((a) => closed.indexOf(a) < 0 && stops(a.heading))];
  return { alerts: [...grave, ...alerts.filter((a) => grave.indexOf(a) < 0)], grave: grave.length, closed: closed.length > 0 };
}
