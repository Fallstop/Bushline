import type { Run } from './model.ts';

// Same track-point vocabulary as ExchangeStroke.kt. Tag the arrival of the first
// edge of a changed stretch. A segment boundary resets to an unclassified line.
type Mark = Pick<Run,'kind' | 'closed'>;
const kinds = ['straight','ferry','vehicle','route','imported'] as const;
export function gpxType({kind, closed}: Mark) {
  const label = kinds.some(k => k === kind) && kind !== 'imported' ? kind : 'line';
  return (closed ? 'Bushline closed ' : 'Bushline ') + label;
}

export const plain = 'Bushline line';
export const gpxMarks = new Map<string, Mark>();
for (const kind of kinds) {
  gpxMarks.set(gpxType({kind}),{kind});
  gpxMarks.set(gpxType({kind,closed:true}),{kind,closed:true});
}
