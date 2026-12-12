import { useEffect, useState } from 'react';
import { locate, stopLocating, useMap } from '../../map/controller';
import { lengthText } from '../../planner/model';
import { closeWalk, loadWalk, pauseWalk, startWalk, useWalk } from '../../recording/store';
import { duration, MAX_ERROR } from '../../recording/trail';
import { currentPage, useApp } from '../../state/store';
import { Action, Fact, PageHeader } from '../common';
import { Icon } from '../icons';
import { inputFocus, mainTrip } from '../TripTools';

function showPosition() {
  const wasOn = useMap.getState().locating;
  if (!wasOn) locate();
  return () => { if (!wasOn) stopLocating(); };
}

export const openWalk = () => useApp.getState().open({ page: 'record' }, 'half');

export function WalkNotice() {
  const showing = useApp((s) => currentPage(s).page === 'record');
  const active = useWalk((s) => !!s.active);
  const head = useWalk((s) => s.head);
  if (showing || !head) return null;
  return <button className="status-slip walk-notice" onClick={openWalk}>
    <Icon name={active ? 'record' : 'pause'} size={17} />
    {active ? 'Recording' : 'Walk paused'} · {lengthText(head.metres)}
    <Icon name="chevron" size={16} />
  </button>;
}

function Timer() {
  const active = useWalk((s) => s.active);
  const saved = useWalk((s) => s.head?.activeMs ?? 0);
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    if (!active) return;
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, [active]);
  return <span className="t-mono">{duration(active ? active.elapsed + now - active.since : saved)}</span>;
}

export function Recording() {
  const { ready, active, busy, head, accuracy, warning, error, trace } = useWalk();
  const [finishing, setFinishing] = useState(false);
  const [name, setName] = useState('');
  const canSave = head && head.fixes > head.segments;
  useEffect(() => {
    if (head && !trace && !active && !busy && ready) void loadWalk(true);
  }, [head, trace, active, busy, ready]);
  async function finish() {
    if (active) await pauseWalk();
    if (useWalk.getState().active || !head) return;
    const date = new Date(head.started).toLocaleDateString('en-NZ', { day: 'numeric', month: 'short' });
    setName((value) => value || 'Walk, ' + date);
    setFinishing(true);
    inputFocus();
  }
  async function save() {
    if (!name.trim()) return;
    const row = await closeWalk(name.trim());
    if (row && row !== true && currentPage(useApp.getState()).page === 'record') mainTrip(row, true);
  }
  async function discard() {
    if (!window.confirm('Discard this unfinished walk? Its recorded positions will be removed.')) return;
    if (await closeWalk() && currentPage(useApp.getState()).page === 'record') useApp.getState().back();
  }
  return <>
    <div data-peek>
      <PageHeader eyebrow={active ? 'Recording' : head ? 'Walk paused' : undefined}
        title={head ? lengthText(head.metres) : 'Record a walk'}
        meta={head && <><Timer /> · {head.fixes} {head.fixes === 1 ? 'position' : 'positions'}{accuracy != null && ' · ±' + accuracy + ' m'}</>} />
      {error && <p className="note warn" role="alert">{error}</p>}
      {!ready && !busy && <Action onClick={() => void loadWalk(true)}>Reopen walk</Action>}
      {ready && !finishing && <div className="actions">
        {active ? <Action icon="pause" primary disabled={busy} onClick={() => void pauseWalk()}>Pause</Action>
          : <Action primary icon={head ? 'play' : 'record'} disabled={busy} onClick={() => void startWalk(showPosition)}>
            {head ? 'Resume recording' : 'Start recording'}
          </Action>}
        {head && <Action icon="check" disabled={busy || !canSave} onClick={() => void finish()}>Finish</Action>}
      </div>}
      {warning && !finishing && <p className="note warn" role="status">{warning}</p>}
    </div>
    {finishing && head && ready && <>
      <label className="entry">Walk name
        <input className="field" value={name} maxLength={160} onChange={(e) => setName(e.target.value)} onFocus={inputFocus}
          onKeyDown={(e) => { if (e.key === 'Enter' && !e.nativeEvent.isComposing) void save(); }} />
      </label>
      <div className="actions">
        <Action primary icon="check" disabled={busy || !name.trim()} onClick={() => void save()}>Save walk</Action>
        <Action disabled={busy} onClick={() => setFinishing(false)}>Cancel</Action>
      </div>
    </>}
    {head && !finishing && !canSave && <p className="t-small">Walk a little further to get two connected positions before finishing.</p>}
    {head && <Fact k="Started" v={new Date(head.started).toLocaleString('en-NZ')} />}
    {head && head.segments > 1 && <p className="t-body">{head.segments} segments. Distance skips pauses and gaps in reception.</p>}
    {!finishing && <>
      <p className="t-body">Keep this tab visible and your screen on. Recording pauses when you switch apps or lock your screen.</p>
      <p className="t-small">Your walk stays in this browser. Positions less accurate than {MAX_ERROR} m are skipped. For screen-off recording, use Bushline on Android.</p>
      {head && !active && <button className="danger full-action" disabled={busy} onClick={() => void discard()}>Discard walk</button>}
    </>}
  </>;
}
