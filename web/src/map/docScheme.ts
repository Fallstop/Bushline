import type { DocKind } from '../lib/types';

export const DOC_SCHEME = 'doc-tile';
export const DOC_KINDS: readonly DocKind[] = ['tracks','huts','campsites'];
export const docUrl = (kind: DocKind) => `${DOC_SCHEME}://${kind}/{z}/{x}/{y}`;

export function tileAddress(url: string): [DocKind, number, number, number] {
  const [name,z,x,y] = url.slice(DOC_SCHEME.length+3).split('/');
  const kind = DOC_KINDS.find(k => k === name);
  if (!kind || !z || !x || !y) throw Error('Invalid DOC address');
  return [kind, +z, +x, +y];
}
