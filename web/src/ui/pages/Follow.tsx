import { openHit } from './Home';
import { WalkSource } from '../WalkReference';
import { useEffect, useMemo, useState } from 'react';
import { routeStops } from '../../lib/data';
import type { RouteStop } from '../../lib/types';
import { flyTo, frame, locate, useMap } from '../../map/controller';
import { reverseDirection, useFollow, type Session } from '../../planner/follow';
import { lengthText } from '../../planner/model';
import { nextControl, travelled, type Course, type Progress } from '../../planner/progress';
import { useApp } from '../../state/store';
import { collapse } from '../TripTools';
import { Action, PageHeader, Row, Switch } from '../common';
import { kinds } from './Plan';

function condition(reading: Progress | undefined, locating: boolean) {
  if (!locating) return 'Location off';
  switch (reading?.status) {
    case 'matched': return 'On the line';
    case 'poor': return 'Low GPS accuracy';
    case 'off': return lengthText(reading.away) + ' from the line';
    case 'ambiguous': return 'Two or more possible positions';
    case 'jump': return 'Position changed suddenly';
    case 'stale': return 'Waiting for a fresh position';
    default: return 'Finding your position…';
  }
}

function warning(course: Course) {
  let straight = 0, closed = 0, start = 0;
  for (const part of course.stretches) {
    const metres = course.metres[part.end] - course.metres[start];
    if (part.closed) closed += metres;
    else if (part.kind === 'straight') straight += metres;
    start = part.end;
  }
  return [closed && lengthText(closed) + ' marked closed', straight && lengthText(straight) + ' straight, no mapped path']
    .filter(Boolean).join(' · ');
}

/** Values on the form count from the departure end, even after reversing. The
 * rounded last metre selects the true endpoint, so cuts never lose a sliver. */
function Stretch({ session }: { session: Session }) {
  const { sections, index, from, to, reverse, trim } = session;
  const { length } = sections[index];
  const max = Math.round(length);
  const original = Math.round(reverse ? length - to : from);
  const finish = Math.round(reverse ? length - from : to);
  const [a, setA] = useState(String(original)), [b, setB] = useState(String(finish));
  if (max < 2) return null;
  const whole = from === 0 && to === length;
  const x = Number(a), y = Number(b);
  const valid = a && b && Number.isInteger(x) && Number.isInteger(y) && x >= 0 && x < y && y <= max;
  const changed = x !== original || y !== finish;
  function apply() {
    if (!valid) return;
    const end = y === max ? length : y;
    if (reverse) trim(length - end, length - x);
    else trim(x, end);
  }
  const slider = (label: string, value: string, change: (v: string) => void, min: number, max: number) =>
    <div className="follow-slider">
      <label>{label}<input type="number" inputMode="numeric" className="field" min={min} max={max} value={value}
        onChange={e => change(e.currentTarget.value)} /> m</label>
      <input type="range" aria-label={label + ' distance'} min={min} max={max} value={value || min}
        aria-valuetext={value + ' metres'} onChange={e => change(e.currentTarget.value)} />
    </div>;
  return <details className="follow-trim">
    <summary>{whole ? 'Follow part of the line' : lengthText(original) + ' to ' + lengthText(finish) + ' · Change stretch'}</summary>
    <p className="t-small">Metres from the {reverse ? 'recorded finish, travelling in reverse' : 'start of this section'}. The full line stays intact.</p>
    {slider('Start at', a, setA, 0, max - 1)}
    {slider('Finish at', b, setB, 1, max)}
    <div role="status" className="t-small">{valid ? lengthText(y-x) + ' selected' :
      `Choose a finish after the start, within 0–${max} m.`}</div>
    <div className="actions trip-actions">
      <Action primary disabled={!valid || !changed} onClick={apply}>Use this stretch</Action>
      {!whole && <Action onClick={() => trim(0, length)}>Whole section</Action>}
    </div>
  </details>;
}

/** Calculate nearest approaches once for the chosen direction. GPS updates only look up a distance. */
function NextStop({ course, reverse, done }: { course: Course; reverse: boolean; done: number }) {
  const point = nextControl(course, reverse, done);
  const doc = useMap(s => s.datasets.find(d => d.id === 'doc'));
  const alertsAt = useMap(s => s.datasets.find(d => d.id === 'doc-guide')?.alertsAt);
  const [near, setNear] = useState<{ points: Course['points']; reverse: boolean; doc: typeof doc; sites: RouteStop[] }>();
  const needSites = !point && !!doc;
  useEffect(() => {
    if (!needSites) return;
    let current = true;
    const points = course.points;
    void routeStops([points], reverse).then(sites => {
      if (current) setNear({ points, reverse, doc, sites });
    }, () => { if (current) setNear(undefined); });
    return () => { current = false; };
  }, [course, reverse, needSites, doc, alertsAt]);
  if (point) return <div className="next-stop">
    <Row mark="place" title={'Next · ' + point.name} trail={lengthText(point.ahead)}
      onClick={() => { collapse(); flyTo(point.at, 15); }} />
  </div>;
  if (!doc || near?.points !== course.points || near.reverse !== reverse || near.doc !== doc) return null;
  const next = near.sites.find(s => s.along > done);
  if (!next) return null;
  return <div className="next-stop">
    <Row mark={next.place.kind} alerts={next.place.alertCount} title={next.place.name} trail={lengthText(next.along - done) + ' along'}
      sub={lengthText(next.offset) + ' off line · ' + (next.place.alertCount ? 'Read alerts' : 'Check access')}
      onClick={() => { if (next.place.alertCount) openHit(next.place); else { collapse(); flyTo(next.place.at, 15); } }} />
  </div>;
}

export function Follow({ id }: { id: string }) {
  const session = useFollow(s => s.session);
  const alerts = useMemo(() => session && warning(session.course), [session?.course]);
  const locating = useMap(s => s.locating);
  const centred = useMap(s => s.following);
  const position = useMap(s => s.position);
  if (!session || session.id !== id) return <>
    <PageHeader title="Following ended" />
    <p className="t-body">Go back to check the latest version of this route.</p>
  </>;
  const { index, sections, reverse, reading, course, name, active, from, to } = session;
  const multiple = sections.length > 1;
  const part = multiple && `Section ${index+1} of ${sections.length}`;
  const match = reading?.status === 'matched' ? reading.match : undefined;
  const trip = match && travelled(course, match, reverse);
  const status = condition(reading, locating);
  const path = match?.stretch;
  const caution = path?.closed ? 'Marked closed'
    : path?.kind === 'straight' ? 'Straight line · no mapped path'
    : path?.kind === 'ferry' ? 'Ferry crossing' : undefined;
  const sub = path ? (caution ?? path.name ?? kinds[path.kind]) : undefined;
  const detail = [sub, match && lengthText(match.away) + ' from line',
    position && 'GPS ±' + lengthText(position.accuracy)].filter(Boolean).join(' · ');
  return <div className="following">
    <div data-peek>
      {active ? <>
      <PageHeader eyebrow={['Following', part, reverse && 'Reverse'].filter(Boolean).join(' · ')}
        title={trip ? lengthText(trip.left) + ' left' : status}
        meta={<span className={caution ? 'caution' : undefined}>{detail || name}</span>} />
      {trip && <progress aria-label="Distance along route" value={trip.fraction} max={1}
        aria-valuetext={lengthText(trip.done) + ' of ' + lengthText(course.length)} />}
      <span className="sr-only" role="status">{caution ?? status}</span>
      </> : <>
        <PageHeader eyebrow={['Follow', part].filter(Boolean).join(' · ')} title={name}
          meta={lengthText(course.length) + (reverse ? ' · Reverse direction' : session.guideId ? ' · As mapped' : ' · As recorded')} />
        {session.guideId && <WalkSource id={session.guideId} />}
        {alerts && <div className="t-small caution" role="status">{alerts}</div>}
        <div className="actions trip-actions">
          <Action primary icon="play" onClick={session.begin}>Start following</Action>
          <Action icon="frame" onClick={() => { collapse(); frame(course.bounds, 15, 58); }}>{multiple ? 'Fit section' : 'Fit route'}</Action>
        </div>
      </>}
      {(!active || trip) && <NextStop course={course} reverse={reverse} done={trip?.done ?? 0} />}
    </div>
    {active && <div className="follow-name"><strong>{name}</strong><span>{trip && lengthText(trip.done) + ' of '}{lengthText(course.length)}</span></div>}
    {reading?.status === 'ambiguous' && <p className="note">The route comes close to itself here. Check the map until the paths separate.</p>}
    {reading?.status === 'jump' && <p className="note">This fix is too far along the line for the time since the last match. Check your position before starting again here.</p>}
    {multiple && <label className="entry">Section to follow
      <select className="field" value={index} onChange={e => session.select(Number(e.currentTarget.value))}>
        {sections.map((s, i) => <option key={i} value={i}>{i+1} of {sections.length} · {lengthText(s.length)}</option>)}
      </select>
      Distance stops at the end of this section. Gaps are skipped.
    </label>}
    <Switch label="Reverse direction" on={reverse} onChange={reverseDirection} />
    {!active && <Stretch key={[index, reverse, from, to].join('/')} session={session} />}
    {active && <div className="actions trip-actions">
      {!centred && <Action primary icon="locate" onClick={() => { collapse(); locate(); }}>{locating ? 'Re-centre' : 'Use my location'}</Action>}
      <Action icon="frame" onClick={() => { collapse(); frame(course.bounds); }}>{multiple ? 'Fit section' : 'Fit route'}</Action>
      {reading?.status === 'jump' && <Action onClick={session.reacquire}>Match here</Action>}
      <Action onClick={useApp.getState().back}>Stop following</Action>
    </div>}
    <p className="t-small">Keep this tab visible for live progress. Following uses your position on this device. Record a walk separately to keep a copy of where you went.</p>
  </div>;
}
