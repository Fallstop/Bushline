/** DOC's words for a walk's time and distance, parted so that a watch has room for them. */

const PLAIN = /^(?:[\d.,\s-]|k?m\b|h(?:rs?)?\b|mins?\b|days?\b|or\b)+$/;
const SHAPE = /^(.*?)[\s(]+(return|loop|one way|circuit)\)?$/i;

const LONG = 25;         // characters: any more would be cut on a card

/** DOC's hours as this app writes them: "4-6 h". */
export const hours = (text: string): string => text.replace(/(\d) ?h(?:ou)?rs?\b/gi, '$1 h');

interface Parted { figure: string; shape: string }

function part(text: string): Parted | null {
  const [, figure, how] = SHAPE.exec(text) ?? [, text, ''];
  return PLAIN.test(figure!) ? { figure: figure!, shape: how!.toLowerCase() } : text ? null : { figure: '', shape: '' };
}

/** Both parted, unless that would hide that only one of them is there and back. */
function both(time: string, far: string): [Parted, Parted] | null {
  const a = part(time), b = part(far);
  if (!a || !b) return null;
  const loop = /^(loop|circuit)?$/;
  return a.shape === b.shape || !a.figure || !b.figure || (loop.test(a.shape) && loop.test(b.shape)) ? [a, b] : null;
}

/** "Return walk", "Loop walk", or "Walk" if DOC does not say or its words say more. */
export function shape(time: string, far: string): string {
  const parted = both(time, far), how = parted && (parted[0].shape || parted[1].shape);
  return how ? how[0].toUpperCase() + how.slice(1) + ' walk' : 'Walk';
}

/** What stands before the bracket of a text that a card would cut: "8-11 hr (Routeburn carpark - Lake Sylvan)". */
export const brief = (text: string): string => (text.length > LONG ? text.replace(/\s*\((?!(?:return|one way|loop)\)).*$/i, '') : text);

/** What the figures do not say, or are too long to show. */
export function inFull(time: string, far: string): string[] {
  const shown = figures(brief(time), brief(far));
  return [['Time', time], ['Distance', far]]
    .filter(([label, text]) => text !== brief(text) || shown.some(([what, figure]) => what === label.toLowerCase() && figure.length > LONG))
    .map(([label, text]) => `${label}: ${text}`);
}

export function figures(time: string, far: string): [string, string][] {
  const parted = both(time, far);
  const shown: [string, string][] = [['time', parted ? parted[0].figure : time], ['distance', parted ? parted[1].figure : far]];
  return shown.filter(([, figure]) => figure);
}

/** "4-6 hr, 13.4 km return" */
export function times(time: string, far: string): string {
  const parted = both(time, far);
  if (!parted) return [time, far].filter((t) => t).join(', ');
  const [a, b] = parted, how = a.shape || b.shape;
  return [a.figure, b.figure].filter((t) => t).join(', ') + (how ? ' ' + how : '');
}

/** DOC has renamed its grades since our guide was made, so only a warning is taken from them. */
export function hard(difficulty: string): string {
  const parts = /^Eas|^Inter/.test(difficulty), expert = /Expert/.test(difficulty);
  if (!expert && !/Advanced/.test(difficulty)) return '';
  return `, ${parts ? 'hard in parts' : expert && !/Advanced/.test(difficulty) ? 'very hard' : 'hard'}`;
}

const SIGN_TIME = /^(\d+(?:\.\d+)?)(?:-\d+(?:\.\d+)?)? ?(h|min)[a-z]*(?: (\d+) ?min[a-z]*)?(?: (one way|return|loop|circuit))?$/i;
const SLOWEST = 500;     // metres an hour
const SIGN_FAR = /^(\d+(?:\.\d+)?) ?(k?m)\b/i;

const APART = 200;       // metres between the ends of a line that does not go round

/** Whether a line of `metres`, with its ends so far `apart`, is only a piece of a walk: under half of what DOC gives from end to end, or three quarters of a loop, or, where it gives no distance, too short for its hours. */
export function isPiece(time: string, far: string, metres: number, apart: number): boolean {
  const [, long, km] = SIGN_FAR.exec(far.trim()) ?? [], how = /return/i.test(far) ? far : time + far;
  const back = /return/i.test(how), whole = /one way|loop|circuit/i.test(how);
  if (!long) return metres < SLOWEST * (+(/^\d+(?=[\d.-]* h)/.exec(time) ?? [0])[0]) / (back ? 2 : 1);
  // With no word on it, it is one or the other.
  return metres < +long * (/k/i.test(km) ? 1000 : 1) / (whole ? apart > APART && /loop|circuit/i.test(how) ? 4 / 3 : 2 : back ? 4 : 2.5);
}

/** DOC's own minutes, the least it gives, from end to end of a line of `metres`, or 0 where it gives none, or a distance that is not of this line. */
export function signMinutes(time: string, far: string, metres: number, loop: boolean): number {
  const [, much, unit, minutes, own] = SIGN_TIME.exec(time.trim()) ?? [], [, long, km] = SIGN_FAR.exec(far.trim()) ?? [];
  if (!much || !long) return 0;
  // A time with no word of its own is for the distance beside it.
  const how = own || (/one way|return|loop|circuit/i.exec(far) ?? [''])[0];
  const back = /return/i.test(how) && !loop;
  if (!back && !/one way/i.test(how) && !(loop && how)) return 0;
  const told = +long * (/k/i.test(km) ? 1000 : 1) / (/return/i.test(far) && !loop ? 2 : 1);
  if (Math.abs(told / metres - 1) > 1 / 7) return 0;
  return (+much * (/h/i.test(unit) ? 60 : 1) + (+minutes || 0)) / (back ? 2 : 1);
}
