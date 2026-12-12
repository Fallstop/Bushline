import { useState } from 'react';
import type { LngLat } from '../lib/geo';
import { useApp } from '../state/store';
import { newId, saveItems, useLibrary } from '../planner/library';
import { docTrip } from '../planner/docTrip';
import { followRoute } from '../planner/follow';
import { indexOf } from '../planner/model';
import { mainTrip } from './TripTools';
import { Action } from './common';
import { KeepTrip } from './pages/Offline';
import { Elevation } from './Elevation';

export function DocTrip({ name, lines, guideId, start, closed, unformed }: {
  name: string; lines: LngLat[][]; guideId?: string; start?: LngLat; closed?: boolean; unformed?: boolean;
}) {
  const [state, setState] = useState<'idle'|'busy'|'error'|'empty'>('idle');
  const saved = useLibrary(s => guideId ? s.rows.find(r => r.type === 'route' && r.guideId === guideId) : undefined);
  const point = start ?? lines[0]?.[0];
  if (!point) return null;
  function follow() {
    const track = docTrip(newId(), name, lines, closed, unformed);
    if (track) followRoute({ ...track, guideId }, 'guide');
    else setState('empty');
  }
  async function save() {
    if (saved) return mainTrip(saved);
    const track = docTrip(newId(), name, lines, closed, unformed);
    if (!track) return setState('empty');
    if (guideId) track.guideId = guideId;
    const previous = useApp.getState().stack;
    setState('busy');
    try {
      await saveItems([track]);
      if (useApp.getState().stack === previous) mainTrip(indexOf(track), true);
    } catch { setState('error'); }
  }
  return <>
    <div className="actions trip-actions">
      <Action icon="route" primary onClick={() => useApp.getState().open({ page: 'choose', to: { at: point, name, site: true } }, 'half')}>
        {start ? 'Plan to pin' : 'Plan to first point'}
      </Action>
      <Action icon="play" onClick={follow}>Follow</Action>
      <Action icon="library" disabled={state === 'busy'} onClick={() => void save()}>{state === 'busy' ? 'Saving…' : saved ? 'Saved' : 'Save route'}</Action>
    </div>
    {state === 'empty' && <p className="note warn" role="alert">There’s no line to follow or save here.</p>}
    {state === 'error' && <p className="note warn" role="alert">Couldn’t save this route. Check your browser’s storage and try again.</p>}
    <KeepTrip name={name} lines={lines} />
    <Elevation lines={lines} walk={!guideId && !closed && lines.length === 1} />
  </>;
}
