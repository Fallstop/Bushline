import { useWalk } from '../recording/store';
import { useMemo, useState } from 'react';
import { fold, formatLatLon } from '../lib/geo';
import { fitPlan, flyTo, frame, locate, useMap } from '../map/controller';
import { useApp } from '../state/store';
import { useLibrary } from '../planner/library';
import { lengthText, type IndexRow, type Waypoint } from '../planner/model';
import { showSaved, startPlan, submitPoint } from '../planner/navigation';
import { usePlan } from '../planner/plan';
import { Action, Row } from './common';
import { Icon } from './icons';

export const inputFocus = () => useApp.getState().setDetent('full');
export const collapse = () => useApp.getState().setDetent('peek');

export function choosePoint(point: Waypoint) {
  submitPoint(point);
  fitPlan();
}

export function mainTrip(row: IndexRow, replace = false) {
  showSaved(row.id, replace);
  if (row.type === 'route') frame(row.bounds);
  else flyTo(row.point.at);
}

export function StartTools() {
  const walking = useWalk((s) => !!s.head);
  const hasDraft = usePlan((s) => !!s.resume);
  return (
    <div className="start-tools">
      <button onClick={() => { if (startPlan() && hasDraft) fitPlan(); }}>
        <Icon name="route" />{hasDraft ? 'Resume route' : 'Plan a route'}
      </button>
      <button onClick={() => useApp.getState().open({ page: 'record' }, 'half')}>
        <Icon name={walking ? 'walk' : 'record'} className={walking ? '' : 'record-symbol'} />{walking ? 'My walk' : 'Record a walk'}
      </button>
      <button title="Measure distance and bearing" onClick={() => startPlan({ measuring: true })}><Icon name="ruler" />Measure</button>
      <button onClick={() => useApp.getState().open({ page: 'library' }, 'half')}><Icon name="library" />Library</button>
    </div>
  );
}

export function TripActions({ point, saved }: { point: Waypoint; saved?: boolean }) {
  const draft = usePlan((s) => !!s.resume);
  const open = useApp((s) => s.open);
  return (
    <>
      <div className="actions trip-actions">
        <Action primary icon="route" onClick={() => open({ page: 'choose', to: point }, 'half')}>Plan to here</Action>
        {!saved && <Action icon="pin" onClick={() => open({ page: 'save-place', point }, 'half')}>Save place</Action>}
        {saved && <Action icon="walk" onClick={() => { if (startPlan({ first: point })) fitPlan(); }}>Plan from here</Action>}
      </div>
      <div className="minor-actions">
        {!saved && <button onClick={() => { if (startPlan({ first: point })) fitPlan(); }}>Plan from here</button>}
        {draft && <button onClick={() => choosePoint(point)}>Add to draft</button>}
      </div>
    </>
  );
}

export function useMatches(query: string, picking = false) {
  const rows = useLibrary((s) => s.rows);
  return useMemo(() => {
    const q = fold(query.trim());
    if (!q) return picking ? rows.filter((r) => r.type === 'place') : rows;
    return rows.filter((r) => (r.type === 'place' || !picking) &&
      (fold(r.name).includes(q) || (r.type === 'place' && fold(r.note).includes(q))));
  }, [rows, query, picking]);
}

export function SavedRow({ row, picking }: { row: IndexRow; picking?: boolean }) {
  return <Row mark={row.type === 'route' ? row.walk ? 'walk' : 'route' : 'place'} title={row.name}
    sub={row.type === 'route' ? (row.walk ? 'Recorded walk' : row.source ? 'Imported track' : 'Planned route') : row.note || formatLatLon(row.point.at)}
    trail={row.type === 'route' ? lengthText(row.metres) : undefined}
    onClick={() => picking && row.type === 'place' ? choosePoint({ ...row.point, name: row.name }) : mainTrip(row)} />;
}

export function UsePosition() {
  const position = useMap((s) => s.position);
  const locating = useMap((s) => s.locating);
  if (!position) return <Row mark="coords" title={locating ? 'Getting a location fix…' : 'Find my location'} onClick={locating ? undefined : locate} />;
  return (
    <Row mark="coords" title="My location" sub={formatLatLon(position.at)} trail={`±${Math.round(position.accuracy)} m`}
      onClick={() => choosePoint({ at: position.at, name: 'My location' })} />
  );
}

export function Paged<T>({ items, render, memory }: {
  items: T[]; render: (item: T, i: number) => React.ReactNode; memory?: {shown?: number};
}) {
  const [count, setCount] = useState(memory?.shown ?? 30);
  const showMore = () => {
    if (memory) memory.shown = count+30;
    setCount(count+30);
  };
  return <>
    {items.slice(0, count).map(render)}
    {count < items.length && <button className="more-rows" onClick={showMore}>Show more · {items.length - count} left</button>}
  </>;
}
