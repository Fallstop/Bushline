import { RouteStops } from '../LineStops';
import { Elevation } from '../Elevation';
import { useMemo, useState } from 'react';
import { areaText } from '../../offline/boundary';
import { formatLatLon } from '../../lib/geo';
import { fitPlan, flyTo } from '../../map/controller';
import { useApp } from '../../state/store';
import { newId, RevisionChanged, saveItems } from '../../planner/library';
import { direction, indexOf, lengthText, routeName, same, summary, type Leg, type RunKind, type Track, type Waypoint } from '../../planner/model';
import type { Selection } from '../../planner/edits';
import { endTitle } from '../../planner/navigation';
import { amend, editPlan, endPlan, hasOneEnd, retryLegs, setPoint, usePlan, worthKeeping } from '../../planner/plan';
import { Action, Fact, More, Section, Switch, Tool } from '../common';
import { Icon } from '../icons';
import { useWide } from '../Sheet';
import { collapse, inputFocus, mainTrip, Paged, UsePosition } from '../TripTools';

export const kinds: Record<RunKind, string> = {
  track: 'Walking track', route: 'Unformed route', cycle: 'Cycleway', vehicle: 'Vehicle track',
  road: 'Road', ferry: 'Ferry', straight: 'Straight line', imported: 'GPX segment', recorded: 'Recorded walk',
};

export function LegNotes({ stats, follow, pending = false }: { stats: ReturnType<typeof summary>; follow: boolean; pending?: boolean }) {
  if (pending) return null;
  return <>
    {stats.failed && <p className="note warn" role="alert">Part of the walking network couldn’t load. Dashed lines join the missing sections.</p>}
    {!!stats.straight && follow && !stats.failed && <p className="note">{lengthText(stats.straight)} in a straight line. Dashed sections connect points directly.</p>}
    {stats.closed && <p className="note warn">A section is marked closed. Check current access before you go.</p>}
    {stats.offTrack && <p className="note warn">Includes an unformed route. You may need to navigate off track.</p>}
    {stats.vehicle && <p className="note">Includes a vehicle track. Check public access before setting out.</p>}
  </>;
}

/** Adjacent runs often use the same road across multiple network tiles. Keep breaks explicit. */
export function Course({ legs }: { legs: Leg[] }) {
  const sections = useMemo(() => {
    const list: { name: string; kind: string; metres: number; closed?: boolean; at: Waypoint['at'] }[] = [];
    for (const leg of legs) for (const run of leg.runs) {
      const name = run.name || kinds[run.kind], last = list.at(-1);
      if (!run.breakBefore && last && name === last.name && last.closed === run.closed && last.kind === run.kind) last.metres += run.metres;
      else list.push({ name, kind: run.kind, metres: run.metres, closed: run.closed, at: run.line[0] });
    }
    return list;
  }, [legs]);
  if (!sections.length) return null;
  return <More title={`Sections · ${sections.length}`}>
    <Paged items={sections} render={(r, i) =>
      <button className="row" key={i} onClick={() => { collapse(); flyTo(r.at); }}>
        <span className={`run-swatch ${r.kind}`} />
        <span className="row-text"><span className="row-title">{r.name}{r.closed ? ' · Closed' : ''}</span></span>
        <span className="row-trail">{lengthText(r.metres)}</span>
      </button>} />
  </More>;
}

function selectPoint(point: Waypoint, index: number) {
  setPoint({ mode: 'select', index });
  collapse();
  flyTo(point.at);
}
export function Points({ points, legs, edit, arriving }: { points: Waypoint[]; legs?: Leg[]; edit?: boolean; arriving?: boolean }) {
  return <Section title={`Points · ${points.length}`}>
    <Paged items={points} render={(p, i) => {
      const metres = legs?.[i-1]?.runs.reduce((m, run) => m + run.metres, 0);
      return <button className="row" key={i} onClick={() => {
        if (edit) selectPoint(p, i);
        else { collapse(); flyTo(p.at); }
      }}>
        <span className="node-num">{i+1}</span>
        <span className="row-text">
          <span className="row-title">{p.name || (i === 0 && !arriving ? 'Start' : i === points.length-1 ? 'Finish' : `Point ${i+1}`)}</span>
          <span className="row-sub">{i && legs ? (p.followIn == null ? '' : p.followIn ? 'Paths · ' : 'Straight · ') + direction(points[i-1].at, p.at) : formatLatLon(p.at)}</span>
        </span>
        {metres != null && <span className="row-trail">{lengthText(metres)}</span>}
        <Icon name={edit ? 'edit' : 'frame'} size={16} />
      </button>;
    }} />
  </Section>;
}

function PointTools({ selected, target, measuring, follow }: {
  selected: Selection; target: Waypoint; measuring: boolean; follow: boolean;
}) {
  const [name, setName] = useState<string>();
  const { open } = useApp();
  const index = selected.index;
  if (name != null) return <form className="point-name" onSubmit={(event) => {
    event.preventDefault();
    editPlan({ op: 'name', index, name });
    setName(undefined);
    collapse();
  }}>
    <label className="entry">Name for point {index + 1}
      <input className="field" value={name} autoFocus maxLength={160} onFocus={inputFocus}
        onChange={(event) => setName(event.target.value)}
        onKeyDown={(event) => { if (event.key === 'Escape') { event.stopPropagation(); setName(undefined); } }} />
    </label>
    <div className="point-tools">
      <button type="button" onClick={() => { setName(undefined); collapse(); }}>Cancel</button>
      <button type="submit">Done</button>
    </div>
  </form>;
  if (selected.mode !== 'select') return <div className="point-tools">
    <button onClick={() => open({ page: 'choose' }, 'half')}>Find a place</button>
  </div>;
  return <>
    <div className="point-tools">
      <button onClick={() => setPoint({ ...selected, mode: 'move' })}>Move</button>
      <button onClick={() => setPoint({ ...selected, mode: 'insert' })}>Add after</button>
      <button onClick={() => setName(target.name ?? '')}>Name</button>
      <button className="danger" onClick={() => editPlan({ op: 'remove', index })}>Remove</button>
    </div>
    {!measuring && index > 0 && <label className="leg-mode">From point {index}
      <select value={target.followIn == null ? 'default' : target.followIn ? 'paths' : 'straight'}
        onChange={(e) => editPlan({ op: 'approach', index,
          follow: e.target.value === 'default' ? undefined : e.target.value === 'paths' })}>
        <option value="default">Default · {follow ? 'Paths' : 'Straight'}</option>
        <option value="paths">Paths &amp; roads</option>
        <option value="straight">Straight line</option>
      </select>
    </label>}
  </>;
}

export function Plan() {
  const { plan, preview, error, saving } = usePlan();
  const [form, setForm] = useState(false);
  const [stale, setStale] = useState(false);
  const { open, home, back, setDetent, detent } = useApp();
  const wide = useWide();
  const stats = useMemo(() => summary(preview?.legs ?? []), [preview?.legs]);
  if (!plan || !preview) return null;
  const { measuring, follow, selected, past, future } = plan;
  const { points, legs, pending, loop } = preview;
  const count = points.length;
  const custom = points.some((p) => p.followIn != null);
  const canSave = count > 1 && !pending && !saving && stats.metres > 0;
  const target = selected && points[selected.index];
  const last = legs.at(-1);
  const legMetres = last?.runs.reduce((d, run) => d+run.metres, 0);
  const lone = count === 1 && !measuring, kept = worthKeeping(plan);
  const other = selected?.mode === 'move' ? 'Tap a new position' :
    plan.arriving && selected?.mode !== 'insert' ? 'Tap the start' : 'Tap the next point';
  const next = !count ? 'Tap the map to start' : lone ? other : count === 1 ? 'Tap the map to add a second point' :
    pending ? 'Finding a path…' : measuring ? direction(points[count-2].at,points[count-1].at) :
      `${count} points · ${custom ? 'Custom legs' : follow ? 'Paths & roads' : 'Straight lines'}`;
  const derivedName = routeName(points);
  const save = async () => {
    if (!canSave || usePlan.getState().saving) return;
    const item: Track = { id: !stale && plan.id || newId(), type: 'route', updated: Math.max(Date.now(), (plan.baseUpdated ?? 0) + 1),
      name: plan.name.trim() || derivedName, guideId: plan.guideId, follow, points: points.map(({ anchor: _i, ...p }) => p), legs };
    usePlan.setState({ saving: true, error: undefined });
    try {
      await saveItems([item], stale ? undefined : plan.baseUpdated);
      endPlan(true);
      mainTrip(indexOf(item), true);
    } catch (e) {
      if (e instanceof RevisionChanged) setStale(true);
      usePlan.setState({ saving: false, error: e instanceof RevisionChanged ?
        'The saved route changed since you started. Save a copy to keep your changes.' :
        'Can’t save this route. Check the available storage and try again.' });
    }
  };

  // Repeated presses of Undo and Redo must not land on another button, so the row comes on the side that the sheet
  // grows to: up only while it is tucked away.
  const below = wide || detent !== 'peek';
  const ends = hasOneEnd(plan) && <div className="plan-end">
    <div className="filter-bar" role="group" aria-label="Which end this point is">
      {[false, true].map((to) => <button key={String(to)} aria-pressed={to === !!plan.arriving}
        onClick={(e) => {
          // The second click of a double one on Plan from here lands on this row.
          if (e.detail < 2) editPlan({ op: 'end', arriving: to });
        }}>{to ? 'To' : 'From'}</button>)}
    </div>
    <UsePosition inline />
  </div>;

  return (
    <div className="planner">
      <div data-peek>
        <div className={`plan-head${lone ? ' lone' : ''}`} data-grab>
          <div className="plan-intro">
            {!lone && <div className="t-eyebrow">{measuring ? 'Measure' : plan.id ? 'Edit route' : 'Plan a route'}</div>}
            <h1 className="t-title">{count > 1 ? lengthText(stats.metres) : lone ? endTitle(plan) : count ? points[0].name || 'Start set' : measuring ? 'Straight line' : follow ? 'Paths & roads' : 'Straight lines'}</h1>
          </div>
          <div className="plan-next" role="status">{next}</div>
          <Tool title={measuring ? 'Close measurement' : kept ? 'Close and keep draft' : 'Close plan'} name="close" run={kept ? home : back} disabled={saving} />
        </div>
        {!below && ends}
        {selected && target ? (
          <div className="selected-point">
            <div className="point-head"><span className="node-num">{selected.index+1}</span>
              <span className="row-title">{selected.mode === 'select' ? target.name || formatLatLon(target.at) : selected.mode === 'move' ? 'Tap a new position' : 'Tap to insert a point'}</span>
              <Tool title="Deselect point" name="close" run={() => setPoint()} />
            </div>
            <PointTools key={selected.index + selected.mode} selected={selected} target={target} measuring={measuring} follow={follow} />
          </div>
        ) : (
          <div className="plan-tools">
            <Tool title="Find a point" name="search" run={() => open({ page: 'choose' }, 'half')} />
            <Tool title="Undo" name="undo" disabled={!past.length} run={() => editPlan({ op: 'undo' })} />
            <Tool title="Redo" name="redo" disabled={!future.length} run={() => editPlan({ op: 'redo' })} />
            <Tool title="Fit route" name="frame" disabled={!count} run={() => { collapse(); fitPlan(); }} />
            <button className="tool detail-toggle" onClick={() => setDetent(useApp.getState().detent === 'peek' ? 'half' : 'peek')} aria-label="Route options"><Icon name="chevron" size={18} /></button>
            <button className="save-plan" disabled={!canSave} onClick={() => { setForm(true); setDetent('half'); }}>{measuring ? 'Keep' : 'Save'}</button>
          </div>
        )}
        {below && ends}
        {measuring && !selected && !form && !follow && !custom && !pending && count >= 3 &&
          (loop?.problem ? <p className="note warn" role="status">{loop.problem}</p> :
            <div className="minor-actions measure-area">
              {loop?.area ? <>
                <strong role="status">Area ≈ {areaText(loop.area)}</strong>
                {loop.canDownload && <button onClick={() => {
                  const [w,s,e,n] = loop.bounds;
                  open({ page: 'keep', sketch: true, name: formatLatLon([(w+e)/2,(s+n)/2]),
                    bounds: loop.bounds, outline: loop.outline }, 'half');
                }}>Offline map</button>}
              </> : !same(points[0].at,points.at(-1)!.at) &&
                <button onClick={() => editPlan({ op: 'loop' })}>Close to measure area</button>}
            </div>)}
        {error && <p className="note warn" role="alert">{error}</p>}
        {stats.failed && !pending && <button className="retry-route" onClick={retryLegs}>Network unavailable · Retry routing</button>}
        {stats.closed && !pending && <div className="closed-mark">Section marked closed</div>}
      </div>
      {form && count >= 2 && <div className="plan-save">
        <label className="entry">Route name
          <input autoFocus className="field" placeholder={derivedName} value={plan.name} maxLength={140} onFocus={inputFocus} onChange={(e) => amend({ name: e.target.value })}
            onKeyDown={(e) => { if (e.key === 'Enter' && !e.nativeEvent.isComposing) void save(); }} />
        </label>
        <div className="actions">
          <Action primary disabled={!canSave} onClick={() => void save()}>{saving ? 'Saving…' : stale ? 'Save a copy' : plan.id ? 'Save changes' : 'Save to Library'}</Action>
          <Action onClick={() => { setForm(false); collapse(); }} disabled={saving}>Cancel</Action>
        </div>
      </div>}
      {!measuring && <Switch label="Follow paths & roads" detail={follow ? 'Snap to nearby tracks and walking routes' : 'Join points in a straight line'} on={follow} onChange={() => amend({ follow: !follow })} />}
      {custom && <p className="note">Legs with their own setting stay as chosen when the default changes.</p>}
      <LegNotes stats={stats} follow={follow || custom} pending={pending} />
      {!!legMetres && count > 2 && <Fact k="Last leg" v={`${lengthText(legMetres)} · ${direction(points[count-2].at,points[count-1].at)}`} />}
      {count > 1 && <div className="minor-actions">
        <button onClick={() => editPlan({ op: 'reverse' })}>Reverse</button>
        {!same(points[0].at, points.at(-1)!.at) && <button onClick={() => editPlan({ op: 'loop' })}>Close loop</button>}
      </div>}
      {!measuring && !pending && count > 1 && <Elevation legs={legs} walk={!plan.guideId && !stats.closed && !stats.ferry} />}
      {!measuring && !pending && count > 1 && <RouteStops legs={legs} />}
      {count > 0 ? <Points points={points} legs={legs} edit arriving={plan.arriving} /> : <p className="note">Tap a hut, saved place or any spot on the map. Use search for a name or coordinates. Select a numbered point to move or remove it.</p>}
      {!measuring && <Course legs={legs} />}
      {(measuring ? count > 0 : kept) && <button className="danger full-action" disabled={saving} onClick={() => {
        if (measuring || window.confirm('Discard this draft? Your saved routes will stay in the Library.')) { endPlan(true); home(); }
      }}>{measuring ? 'Clear measurement' : 'Discard draft'}</button>}
    </div>
  );
}
