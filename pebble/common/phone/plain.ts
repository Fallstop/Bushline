import { utf8 } from './bytes.ts';

// All but LETTERS in tools/textfont.py.
const UNKNOWN = /[^ -~\s°·±½¼¾’āēīōūĀĒĪŌŪéèüöäëïñçÉôâ]/g;
const LIKE: { [letter: string]: string } = { ß: 'ss', æ: 'ae', Æ: 'Ae', ø: 'o', Ø: 'O', ł: 'l', Ł: 'L' };

/** The same words in characters the watch's fonts have, for it draws nothing for any other. */
export const plain = (text: string): string => text.normalize('NFC').replace(/[\u2010-\u2015\u2190-\u2194\u2212]/g, '-')
  .replace(/‘/g, '’').replace(/[“”]/g, '"').replace(/…/g, '...')
  .replace(UNKNOWN, (letter) => LIKE[letter] ?? letter.normalize('NFD').charAt(0)).replace(UNKNOWN, ' ').replace(/\s+/g, ' ').trim();

const LAST_WORDS = /(?:\s+(?:to|and|of|the|via|from|-))*\s+\S*$/i;

/** Within `limit` bytes: without what is in brackets, then without the last words. */
export function shorten(name: string, limit: number): string {
  const long = () => utf8(name).length > limit;
  if (long()) name = name.replace(/\s*\([^)]*\)/g, '');
  while (long() && LAST_WORDS.test(name)) name = name.replace(LAST_WORDS, '').replace(/[,:-]+$/, '');
  return name;
}
