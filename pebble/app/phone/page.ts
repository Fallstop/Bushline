import { answerPage } from '../../common/phone/page.ts';
import places from './places.json' with { type: 'json' };
import type { Routes } from './routes.ts';
import type { Walks } from './walks.ts';
import { distanceWords, elapsedWords, walkWords } from './words.ts';

const DAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

const climbWords = (metres: number): string => String(metres).replace(/\B(?=(\d{3})+$)/g, ',') + ' m climb';

function day(seconds: number): string {
  const date = new Date(seconds * 1000), year = date.getFullYear();
  return `${DAYS[date.getDay()]} ${date.getDate()} ${MONTHS[date.getMonth()]}${year === new Date().getFullYear() ? '' : ` ${year}`}`;
}

/** Serves the settings page (config/index.html). */
export function openPage(routes: Routes, walks: Walks): void {
  const all = () => ({
    date: places.date,
    cost: walks.cost(),
    routes: routes.own().map(({ id, name, metres, climb, minutes }) => ({
      id, name, note: [distanceWords(metres), climb ? climbWords(climb) : '', `${walkWords(minutes)} walk`].filter(Boolean).join(' · '),
    })),
    walks: walks.all().map(({ started, name, metres, seconds }) => ({
      id: started, name, note: [day(started), distanceWords(metres), elapsedWords(seconds)].join(' · '),
    })),
  });
  const of = (what: 'routes' | 'walks') => what === 'routes' ? routes : walks;

  answerPage({
    load: all,
    add: async ({ gpx }: { gpx: string }) => {
      const added = (await routes.add(gpx)).map((route) => route.id);
      return { ...all(), added };
    },
    rename: ({ what, id, name }) => { of(what).rename(id, name); return all(); },
    remove: ({ what, id }) => { of(what).remove(id); return all(); },
    gpx: ({ id }: { id: number }) => walks.gpx(id),
  });
}
