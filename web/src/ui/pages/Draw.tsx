import { useLayoutEffect } from 'react';
import { formatLatLon } from '../../lib/geo';
import { change, drawBoundary } from '../../map/boundary';
import { frame, getMap, visibleCentre } from '../../map/controller';
import { areaText, inspect, limit, type Drawing } from '../../offline/boundary';
import { useApp } from '../../state/store';
import { Action, PageHeader, Tool } from '../common';
import { collapse } from '../TripTools';

export default function Draw({ draft }: { draft: Drawing }) {
  const { points, selected, mode } = draft;
  const count = points.length;
  const { bounds, problem, area } = inspect(points);
  const [w,s,e,n] = bounds;
  const size = area ? areaText(area) : '';
  const title = selected !== undefined ? 'Corner ' + (selected+1) : !count ? 'Draw area' : count + (count === 1 ? ' corner' : ' corners');
  const hint = mode === 'move' ? 'Tap the new position' : mode === 'insert' ? 'Tap to insert the next corner' :
    problem ?? ['About ' + size, count >= limit ? 'Corner limit reached' : 'Tap to add, drag to move'].join(' · ');
  useLayoutEffect(() => {
    const map = getMap();
    if (map) return drawBoundary(map);
  }, []);
  function check() {
    if (problem) return;
    useApp.getState().open({ page: 'keep', sketch: true, name: formatLatLon([(w+e)/2,(s+n)/2]), bounds, outline: points }, 'half');
  }
  return <div className="drawing">
    <div data-peek>
      <PageHeader eyebrow="Offline map" title={title} meta={<span role="status"
        className={problem && count >= 3 && !mode ? 'danger' : undefined}>{hint}</span>} />
      {selected !== undefined && <div className="point-tools">
        <button aria-pressed={mode === 'move'} onClick={() => change({op:'move'})}>Move</button>
        <button disabled={count >= limit} aria-pressed={mode === 'insert'} onClick={() => change({op:'insert'})}>Insert after</button>
        <button className="danger" onClick={() => change({op:'remove'})}>Remove</button>
        <Tool title="Deselect corner" name="close" run={() => change({op:'select',index:selected})} />
      </div>}
      <div className="plan-tools">
        <Tool title="Undo" name="undo" disabled={!draft.past.length} run={() => change({op:'undo'})} />
        <Tool title="Redo" name="redo" disabled={!draft.future.length} run={() => change({op:'redo'})} />
        <Tool title="Fit area" name="frame" disabled={!count} run={() => { collapse(); frame(bounds,16,48); }} />
        <button className="save-plan" disabled={!!problem} onClick={check}>Check size</button>
      </div>
    </div>
    <div className="actions trip-actions">
      <Action icon="plus" disabled={count === limit && mode !== 'move'} onClick={() => change({op:'tap',at:visibleCentre()})}>
        {mode === 'move' ? 'Move to map centre' : 'Add at map centre'}
      </Action>
      <Action disabled={!count} onClick={() => change({op:'clear'})}>Clear</Action>
    </div>
    <p className="t-small">Tap a corner to move, insert or remove it. Arrow keys nudge a focused corner. You can use up to {limit} corners.</p>
  </div>;
}
