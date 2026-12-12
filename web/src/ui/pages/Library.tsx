import { pinLink } from '../../lib/mapLinks';
import { Share } from '../Share';
import { WalkSource } from '../WalkReference';
import { RouteStops } from '../LineStops';
import { PersonalLink } from '../PersonalLink';
import { duration } from '../../recording/trail';
import { KeepTrip, OfflineLink } from './Offline';
import { Elevation } from '../Elevation';
import { useEffect, useMemo, useRef, useState } from 'react';
import { fold, formatLatLon, formatNztm, toNztm } from '../../lib/geo';
import { flyTo, frame } from '../../map/controller';
import { currentPage, useApp, visit } from '../../state/store';
import { editItem, loadIndex, newId, openItem, removeItem, RevisionChanged, saveItems, useLibrary } from '../../planner/library';
import { indexOf, lengthText, onMainland, summary, type IndexRow, type Place, type Track, type Waypoint } from '../../planner/model';
import { downloadGpx } from '../../planner/gpx';
import { startPlan } from '../../planner/navigation';
import { followRoute } from '../../planner/follow';
import { readFiles, useTransfer } from '../../planner/transfer';
import { Action, Fact, PageHeader, Section } from '../common';
import { Icon } from '../icons';
import { collapse, inputFocus, mainTrip, Paged, SavedRow, TripActions, useMatches } from '../TripTools';
import { Course, LegNotes, Points } from './Plan';
import { usePin } from './Place';

function FilePicker() {
  const file = useRef<HTMLInputElement>(null);
  return <>
    <input ref={file} hidden type="file" multiple aria-label="Choose GPX file" accept=".gpx,application/gpx+xml,application/xml,text/xml" onChange={(e) => {
      if (e.target.files) readFiles(e.target.files);
      e.target.value = '';
    }} />
    <Action icon="share" onClick={() => file.current?.click()}>Import GPX</Action>
  </>;
}

export function Library() {
  const { rows, ready, error } = useLibrary();
  const saved = visit(useApp(currentPage));
  const [filter, updateFilter] = useState(saved.filter ?? 'all');
  const [query, updateQuery] = useState(saved.query ?? '');
  const setFilter = (value: typeof filter) => { if (filter !== value) saved.shown = undefined; saved.filter = value; updateFilter(value); };
  const setQuery = (value: string) => { saved.shown = undefined; saved.query = value; updateQuery(value); };
  const matches = useMatches(query);
  const visible = filter === 'all' ? matches : matches.filter((r) => (r.type === 'route' && r.walk ? 'walk' : r.type) === filter);
  const walks = rows.filter((r) => r.type === 'route' && r.walk).length;
  const pins = rows.filter((r) => r.type === 'place').length;
  const routes = rows.length - walks - pins;
  const counts = [[routes, 'route'], [walks, 'walk'], [pins, 'place']].filter(([n]) => n)
    .map(([n, type]) => String(n) + ' ' + type + (n === 1 ? '' : 's')).join(' · ');
  return (
    <>
      <div data-peek>
        <PageHeader title="Library" meta={counts || 'Saved in this browser'} />
        <div className="actions">
          <Action primary icon="route" onClick={() => startPlan()}>Plan a route</Action>
          <FilePicker />
        </div>
      </div>
      <OfflineLink />
      <PersonalLink />
      {!!rows.length && <button className="offline-link" onClick={() => useApp.getState().open({ page:'export' },'half')}>
        <Icon name="share" size={20} />Export GPX files
        <span className="t-small">Save a ZIP</span>
        <Icon name="next" size={17} />
      </button>}
      {error && <div className="note warn" role="alert">{error} <button onClick={() => void loadIndex()}>Retry</button></div>}
      {!ready && <p className="loading-dots">Opening Library</p>}
      {rows.length > 0 ? <>
        <label className="search library-search">
          <Icon name="search" size={18} />
          <input value={query} onChange={(e) => setQuery(e.target.value)} onFocus={inputFocus} placeholder="Find a name or note" aria-label="Search Library" />
        </label>
        <div className="filter-bar" aria-label="Library filter">
          {(['all', 'route', 'walk', 'place'] as const).map((k, i) => <button key={k} aria-pressed={k === filter} onClick={() => setFilter(k)}>{['All','Routes','Walks','Places'][i]}</button>)}
        </div>
        {visible.length ? <Paged key={filter + ':' + query} memory={saved} items={visible} render={(r) => <SavedRow key={r.id} row={r} />} /> : <p className="t-body">No matching items.</p>}
      </> : ready && !error && <Section title="Save a trip">
        <p className="t-body">Plan a route or tap the map to save a place and add a note. To bring in tracks from another device, choose GPX files or drop them on the map.</p>
      </Section>}
      <p className="t-small">Your Library stays in this browser. Export a GPX copy before clearing site data or changing devices.</p>
    </>
  );
}

function focusRow(row: IndexRow) {
  if (row.type === 'route') frame(row.bounds);
  else flyTo(row.point.at);
}

export function ImportPage() {
  const { name, preview, rows, shown, saving, error } = useTransfer();
  const [skip, setSkip] = useState<Set<string>>(() => new Set());
  const [query, setQuery] = useState('');
  const index = useMemo(() => rows?.map((row, i) => ({ row, i, text:fold(row.name + ' ' + (row.type === 'place' ? row.note : '')) })) ?? [], [rows]);
  const search = fold(query);
  const visible = useMemo(() => search ? index.filter(v => v.text.includes(search)) : index, [index, search]);
  const closed = useMemo(() => preview?.items.filter(item => item.type === 'route' &&
    item.legs.some(leg => leg.runs.some(run => run.closed))) ?? [], [preview]);
  function choose(select: boolean) {
    const next = new Set(skip);
    for (const { row } of visible) {
      if (select) next.delete(row.id);
      else next.add(row.id);
    }
    setSkip(next);
  }
  const app = useApp();
  const count = (rows?.length ?? 0) - skip.size;
  useEffect(() => {
    if (shown) focusRow(indexOf(shown));
  }, [shown]);
  async function save() {
    if (!preview || !count || saving) return;
    const items = preview.items.filter((item) => !skip.has(item.id));
    useTransfer.setState({ saving: true, error: undefined });
    try {
      await saveItems(items);
      if (preview !== useTransfer.getState().preview) return;
      if (items.length === 1) mainTrip(indexOf(items[0]), true);
      else useApp.setState({ stack: [{ page: 'home' }, { page: 'library' }], detent: 'half' });
    } catch {
      useTransfer.setState({ saving: false, error: 'Couldn’t save the selection. Check the available space and try again.' });
    }
  }
  return (
    <>
      <div data-peek>
        <PageHeader title="Import GPX" meta={name} />
        {closed.some(item => item === shown || !skip.has(item.id)) && <div className="closed-mark">Section marked closed in GPX</div>}
        {rows && <div className="actions">
          <Action primary icon="check" disabled={saving || !count} onClick={() => void save()}>{saving ? 'Saving…' : `Save ${count} to Library`}</Action>
          <Action disabled={saving} onClick={app.back}>Cancel</Action>
        </div>}
      </div>
      {error && <p className="note warn" role="alert">{error}</p>}
      {preview && rows ? <>
        {preview.skipped > 0 && <p className="note warn">{preview.skipped} invalid or isolated points skipped. Gaps are kept separate.</p>}
        <p className="t-small">Select a name to preview it on the map. Uncheck items to leave them out.</p>
        {rows.length > 12 && <label className="search library-search">
          <Icon name="search" size={18} />
          <input type="search" value={query} onChange={e => setQuery(e.target.value)} onFocus={inputFocus} placeholder="Find a name or note" aria-label="Search GPX" />
        </label>}
        {rows.length > 1 && !!visible.length && <div className="minor-actions">
          <button disabled={saving} onClick={() => choose(true)}>{search ? `Select ${visible.length} ${visible.length === 1 ? 'match' : 'matches'}` : 'Select all'}</button>
          <button disabled={saving} onClick={() => choose(false)}>{search ? 'Clear matches' : 'Clear selection'}</button>
        </div>}
        {!visible.length && <p className="t-small">No matching items.</p>}
        <Paged key={search} items={visible} render={({row, i}) =>
          <div className="import-row" key={row.id}>
            <label><input type="checkbox" checked={!skip.has(row.id)} aria-label={`Import ${row.name}`} disabled={saving} onChange={() => {
              const next = new Set(skip);
              if (next.has(row.id)) next.delete(row.id); else next.add(row.id);
              setSkip(next);
            }} /></label>
            <button className="row" aria-pressed={shown?.id === row.id} onClick={() => {
              collapse();
              if (shown === preview.items[i]) focusRow(row);
              else useTransfer.setState({ shown: preview.items[i] });
            }}>
              <span className="row-text">
                <span className="row-title">{row.name}</span>
                <span className="row-sub">{row.type === 'route' ? lengthText(row.metres) : formatLatLon(row.point.at)}</span>
              </span><Icon name="frame" size={17} />
            </button>
          </div>} />
      </> : error ? <FilePicker /> : <p className="loading-dots" role="status">Reading GPX</p>}
    </>
  );
}

function DetailsForm({ point, row: latest, cancel }: { point?: Waypoint; row?: IndexRow; cancel: () => void }) {
  const [row] = useState(latest);
  const changed = row?.updated !== latest?.updated;
  const [name, setName] = useState(row?.name ?? point?.name ?? '');
  const [note, setNote] = useState(row?.type === 'place' ? row.note : '');
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState(false);
  async function save() {
    if (saving || !name.trim() || changed && !point) return;
    setSaving(true);
    try {
      if (row && !changed) { await editItem(row, name, note); cancel(); }
      else if (point) {
        const place: Place = { type: 'place', id: newId(), name: name.trim(), point, note: note.trim(), updated: Date.now() };
        await saveItems([place]);
        mainTrip(place, true);
      }
    } catch (e) { setError(!(e instanceof RevisionChanged)); }
    finally { setSaving(false); }
  }
  return (
    <div>
      <label className="entry">Name
        <input className="field" value={name} onFocus={inputFocus} placeholder={point ? 'Place name' : 'Route name'} maxLength={160} onChange={(e) => setName(e.target.value)}
          onKeyDown={(e) => { if (e.key === 'Enter' && !e.nativeEvent.isComposing) void save(); }} />
      </label>
      {point && <label className="entry">Notes
        <textarea className="field" aria-label="Notes" rows={3} value={note} placeholder="Water, access, things to remember…" onFocus={inputFocus} maxLength={4000} onChange={(e) => setNote(e.target.value)} />
      </label>}
      {changed && <p role="alert" className="note warn">This item changed in another tab. {point
        ? 'Save a copy to keep both versions, or cancel to see the latest notes.'
        : 'Cancel to review the latest version before renaming it.'}</p>}
      {error && <p role="alert" className="note warn">Couldn’t save. Check the available storage and try again.</p>}
      <div className="actions">
        <Action primary icon="check" disabled={saving || !name.trim() || changed && !point} onClick={() => void save()}>{changed && point ? 'Save a copy' : row ? 'Save changes' : 'Save to Library'}</Action>
        <Action disabled={saving} onClick={cancel}>Cancel</Action>
      </div>
    </div>
  );
}

export function SavePlace({ point }: { point: Waypoint }) {
  usePin(point.at);
  return <>
    <div data-peek><PageHeader title="Save place" meta={formatLatLon(point.at)} /></div>
    <DetailsForm point={point} cancel={useApp.getState().back} />
  </>;
}

function PlaceBody({ place }: { place: Place }) {
  const { point, note } = place;
  usePin(point.at);
  return <>
    <TripActions saved point={{ ...point, name: place.name }} />
    {note && <p className="place-note">{note}</p>}
    <Fact k="Lat/lon" v={<span className="t-mono">{formatLatLon(point.at)}</span>} />
    {onMainland(point.at) && <Fact k="NZTM grid" v={<span className="t-mono">{formatNztm(toNztm(point.at))}</span>} />}
    {point.ele != null && <Fact k="Elevation" v={`${point.ele} m`} />}
    {point.time && <Fact k="Time" v={new Date(point.time).toLocaleString('en-NZ')} />}
  </>;
}

function RouteBody({ track }: { track: Track }) {
  const stats = useMemo(() => summary(track.legs), [track.legs]);
  const walk = track.walk;
  if (walk) return <>
    <Fact k="Active time" v={duration(walk.activeMs)} />
    <Fact k="Started" v={new Date(walk.started).toLocaleString('en-NZ')} />
    <Fact k="Ended" v={new Date(walk.ended).toLocaleString('en-NZ')} />
    <Fact k="Positions" v={String(walk.fixes)} />
    {walk.segments > 1 && <p className="t-small">{walk.segments} segments. Distance skips gaps in the recording.</p>}
    <Elevation legs={track.legs} walk={false} />
    <RouteStops legs={track.legs} />
  </>;
  return <>
    <LegNotes stats={stats} follow={track.follow || !!track.source} />
    {track.source && <p className="t-small">Original line from {track.source}. Import keeps the shape and segment breaks.</p>}
    <Elevation legs={track.legs} walk={!track.guideId && !stats.closed && !stats.ferry && !track.source} />
    <RouteStops legs={track.legs} />
    <Course legs={track.legs} />
    <Points points={track.points} legs={track.source ? undefined : track.legs} />
  </>;
}

export function Saved({ id }: { id: string }) {
  const { rows, opened, ready } = useLibrary();
  const row = rows.find((r) => r.id === id);
  const track = opened?.id === id && opened.updated === row?.updated ? opened : undefined;
  const closed = useMemo(() => track?.legs.some(leg => leg.runs.some(run => run.closed)), [track]);
  const [editing, setEditing] = useState(false);
  const [error, setError] = useState('');
  const [retry, setRetry] = useState(0);
  useEffect(() => {
    if (row?.type !== 'route' || track) return;
    let live = true;
    openItem(id).then((opened) => {
      if (!live) return;
      if (opened.updated !== row.updated) void loadIndex();
      else useLibrary.setState({ opened });
    }).catch(() => { if (live) setError('Can’t read the saved route.'); });
    return () => { live = false; };
  }, [row?.type, row?.updated, track, id, retry]);
  if (!row) return <PageHeader title={ready ? 'Item unavailable' : 'Opening…'} />;
  const item = row.type === 'place' ? row : track;
  const place = row.type === 'place';
  async function remove() {
    if (!window.confirm(`Delete “${row!.name}” from this browser? This can’t be undone.`)) return;
    try {
      await removeItem(row!);
      useApp.setState({ stack: [{ page: 'home' }, { page: 'library' }], detent: 'half' });
    } catch (e) { setError(e instanceof RevisionChanged ? 'This item changed in another tab. Review it before deleting.' : 'Couldn’t delete this item.'); }
  }
  return (
    <div>
      <div data-peek>
        <PageHeader eyebrow={place ? 'Saved place' : row.walk ? 'Recorded walk' : row.source ? 'Imported track' : 'Saved route'} title={row.name}
          meta={place ? undefined : lengthText(row.metres)} />
        {closed && <div className="closed-mark">Section marked closed</div>}
        {!editing && !place && <div className="actions trip-actions">
          {row.metres > 0 && <Action primary icon="play" disabled={!track} onClick={() => track && followRoute(track)}>Follow</Action>}
          {track && !track.source && !track.walk && <Action icon="edit" onClick={() => startPlan({ edit: track })}>Edit route</Action>}
          <Action icon="frame" onClick={() => { collapse(); focusRow(row); }}>{row.walk ? 'Fit walk' : 'Fit route'}</Action>
        </div>}
      </div>
      {error && <p role="alert" className="note warn">{error} <button onClick={() => { setRetry(retry+1); setError(''); }}>Retry</button></p>}
      {editing ? <DetailsForm point={place ? row.point : undefined} row={row} cancel={() => setEditing(false)} /> : <>
        {place && <PlaceBody place={row} />}
        <div className="actions">
          {place && <Action icon="frame" onClick={() => { collapse(); focusRow(row); }}>Show on map</Action>}
          {place && <Share label="Share pin" title={row.name} hash={pinLink(row.point.at, row.name)} />}
          <Action icon="edit" onClick={() => { setEditing(true); inputFocus(); }}>{place ? 'Edit place' : 'Rename'}</Action>
          <Action icon="download" disabled={!item} onClick={() => item && downloadGpx(item)}>{place && row.note ? 'Export GPX with notes' : 'Export GPX'}</Action>
        </div>
        {!place && row.guideId && <WalkSource id={row.guideId} link />}
        <KeepTrip row={row} track={track} />
        {!place && (track ? <RouteBody track={track} /> : !error && <p className="loading-dots">Reading route</p>)}
        <button className="danger full-action" onClick={() => void remove()}>Delete {place ? 'place' : row.walk ? 'walk' : 'route'}</button>
      </>}
    </div>
  );
}
