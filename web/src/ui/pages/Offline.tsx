import { useEffect, useMemo, useState } from 'react';
import { distance, formatLatLon, type LngLat } from '../../lib/geo';
import { frame, uncoveredBounds, useMap } from '../../map/controller';
import { pointerOf } from '../../map/topoBoot';
import { useApp, type Basemap, type Page } from '../../state/store';
import { lengthText, type IndexRow, type Track } from '../../planner/model';
import { heightWindow, measureHeights, heightBytes, readableTerrain } from '../../offline/elevation';
import { missingHeights, readArea, storageBytes, type Area } from '../../offline/catalog';
import { hasKit } from '../../offline/kit';
import { blank } from '../../offline/boundary';
import { canAddLayers, SavedLayers, useLayerQuote } from '../SaveLayers';
import { CheckMap } from '../CheckMap';
import { routeMap, tripBounds } from '../../offline/geometry';
import { quote, type Quote } from '../../offline/download';
import { networkPointer, type Pointer } from '../../offline/networkFile';
import { storeNetwork, bytesText, deleteMap, errorText, inventory, pauseMap, pausedMessage, removeNetwork, saveMap, useAreas } from '../../offline/jobs';
import { Action, Fact, PageHeader, Row, Section, Switch } from '../common';
import { Icon } from '../icons';
import { inputFocus } from '../TripTools';

type Target = Extract<Page, { page: 'keep' }>;

export function OfflineLink() {
  const progress = useAreas((s) => s.progress);
  return <button className="offline-link" onClick={() => useApp.getState().open({ page: 'offline' }, 'half')}>
    <Icon name="download" size={20} />Offline maps
    {progress && <span className="t-small">{bytesText(progress.done)}</span>}
    <Icon name="next" size={17} />
  </button>;
}

export function KeepTrip(props: { row: IndexRow; track?: Track } | { name: string; lines: LngLat[][] }) {
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  async function open() {
    const app = useApp.getState();
    setBusy(true);
    setFailed(false);
    try {
      const row = 'row' in props ? props.row : undefined;
      const lines = 'lines' in props ? props.lines : props.track?.legs.flatMap((l) => l.runs.map((r) => r.line));
      const area = lines ? await routeMap(lines) : { bounds: tripBounds(row!) };
      if (app.stack === useApp.getState().stack) {
        app.open({ page: 'keep', name: 'name' in props ? props.name : props.row.name, tripId: row?.id, ...area }, 'half');
      }
    } catch { setFailed(true); }
    finally { setBusy(false); }
  }
  return <>
    <button className="offline-link" onClick={() => void open()} disabled={busy}>
      <Icon name="download" size={20} />{busy ? 'Preparing outline…' : 'Save offline map'}<Icon name="next" size={17} />
    </button>
    {failed && <p className="note warn" role="alert">Couldn’t prepare this area. Check the connection and try again.</p>}
  </>;
}

function chooseView() {
  const bounds = uncoveredBounds();
  if (!bounds) return;
  const [w,s,e,n] = bounds;
  useApp.getState().open({ page: 'keep', name: formatLatLon([(w+e)/2,(s+n)/2]), bounds }, 'half');
}

async function showArea(area: Area, basemap: Basemap = 'topo') {
  const app = useApp.getState();
  app.setBasemap(basemap);
  const [w,s,e,n] = area.bounds;
  // Stored versions remain available after new national packs are published.
  const active = await pointerOf('current').catch(() => undefined);
  if (area.packs[0].pointer.url !== active?.url) {
    const next = new URL(location.href);
    next.searchParams.set('area', area.id);
    next.searchParams.delete('doc');
    next.hash = `map=12/${(s+n)/2}/${(w+e)/2}`;
    location.assign(next);
    return;
  }
  app.home();
  frame(area.bounds);
}

export function DownloadNotice() {
  const { progress, done, error } = useAreas();
  const onPage = useApp((s) => ['offline','keep'].includes(s.stack.at(-1)!.page));
  const text = progress ? `${progress.phase} · ${bytesText(progress.done)} of ${bytesText(progress.total)}` :
    done ? 'Offline map ready' : error;
  if (!text || onPage) return null;
  return <div className="status-slip quiet" role="status">
    <Icon name="download" size={16} />
    <button onClick={() => useApp.getState().open({ page: 'offline' },'half')}>{text}</button>
    {!progress && <button className="clear-input" aria-label="Dismiss download notice" onClick={() => useAreas.setState({ done: undefined, error: undefined })}><Icon name="close" size={15} /></button>}
  </div>;
}

function TransferStatus() {
  const { progress, error } = useAreas();
  if (error === pausedMessage) return <p className="note" role="status">{error}</p>;
  if (error) return <p className="note warn" role="alert">{error}</p>;
  if (!progress) return null;
  return <div className="map-progress" role="status">
    <div className="t-label">{progress.phase}</div>
    <progress max={progress.total || 1} value={progress.done} />
    <div className="progress-detail">{bytesText(progress.done)} of {bytesText(progress.total)}
      <button className="t-label" onClick={pauseMap}>Pause</button>
    </div>
  </div>;
}

function openQuote(a: Area) {
  useApp.getState().open({ page: 'keep', id: a.id, name: a.name, tripId: a.tripId, bounds: a.bounds, outline: a.outline }, 'half');
}

/** Never trigger a permission prompt just by opening the Library. */
function BrowserStorage() {
  const [state, set] = useState<'available' | 'asking' | 'persistent' | 'declined'>();
  useEffect(() => {
    let live = true;
    async function check() {
      try {
        const api = navigator.storage;
        if (typeof api?.persisted !== 'function' || typeof api.persist !== 'function') return;
        const granted = await api.persisted();
        if (live) set(granted ? 'persistent' : 'available');
      } catch { /* Some browser profiles restrict storage APIs. */ }
    }
    void check();
    return () => { live = false; };
  }, []);
  async function ask() {
    set('asking');
    try { set(await navigator.storage.persist() ? 'persistent' : 'declined'); }
    catch { set('declined'); }
  }
  return <Section title="Browser storage">
    <div role="status">
      {state === 'persistent' ?
        <p className="t-body">Persistent storage is on. Clearing site data will still remove your maps and Library.</p> :
        <p className="t-body">{state === 'declined' && 'Persistent storage wasn’t granted. '}This browser may remove saved maps and trips when space runs low.</p>}
    </div>
    {(state === 'available' || state === 'asking') && <div className="actions">
      <Action disabled={state === 'asking'} onClick={() => void ask()}>{state === 'asking' ? 'Requesting…' : 'Request persistent storage'}</Action>
    </div>}
    <p className="t-small">Back up important routes and walks by exporting GPX.</p>
  </Section>;
}

// Trips and overlapping views can have identical names. Use the saved
// receipt so the list still describes each map without a connection.
function areaSubtitle(area: Area, saving: boolean) {
  if (saving) return 'Saving…';
  if (!area.complete) return 'Incomplete · Resume';
  const labels = ['Topo'];
  if (area.layers?.some(l => l.layer === 'aerial')) labels.push('Aerial');
  if (area.layers?.some(l => l.layer === 'satellite')) labels.push('Satellite');
  if (area.heights?.length) labels.push('Elevation');
  if (area.layers?.some(l => l.layer === 'osm')) labels.push('Streets');
  return 'Saved · ' + labels.join(', ');
}

export function Offline() {
  const { list, network, busy } = useAreas();
  const [published, setPublished] = useState<Pointer>();
  const update = published && published.sha256 !== network?.sha256;
  const ready = useMap((s) => s.ready);
  useEffect(() => {
    void inventory();
    const controller = new AbortController();
    networkPointer(controller.signal).then(setPublished).catch(() => {});
    return () => { controller.abort(); useAreas.setState({ done: undefined, error: undefined }); };
  }, []);
  return <>
    <div data-peek>
      <PageHeader title="Offline maps" meta={list?.length ? bytesText(storageBytes(list)) + ' of map data' : 'Keep maps on this device'} />
      <div className="actions">
        <Action primary icon="download" disabled={!ready || !!busy} onClick={chooseView}>Save this view</Action>
        <Action icon="edit" disabled={!ready || !!busy} onClick={() => useApp.getState().open({ page: 'draw', draft: blank }, 'peek')}>Draw area</Action>
      </div>
      <TransferStatus />
    </div>
    {!list && <p className="loading-dots" role="status">Checking storage</p>}
    {list?.map((a) =>
      <Row key={a.id} mark="map" title={a.name} sub={areaSubtitle(a, busy === a.id)} trail={bytesText(a.bytes)}
        onClick={() => openQuote(a)} />)}
    {(!!network || !!update) && <Section title="Paths & roads">
      {network && <Fact k="New Zealand" v={`${bytesText(network.bytes)} · Available offline`} />}
      {update && published && <div className="actions"><Action icon="route" disabled={!!busy} onClick={() => void storeNetwork(published)}>{network ? 'Update offline routing' : 'Save NZ routing'} · {bytesText(published.bytes)}</Action></div>}
      {network && <button className="danger full-action" disabled={!!busy} onClick={() => {
        if (confirm('Remove offline routing? Your saved routes and Topo maps will stay here.')) void removeNetwork();
      }}>Remove offline routing</button>}
    </Section>}
    <p className="t-body">You can also save a map around a place or route from the Library. Overlapping maps share their tiles.</p>
    <p className="t-small">Includes vector Topo50 and Topo250, place search and DOC information. For smaller areas, add streets, imagery and elevation profiles. Scanned maps, DOC photos and live alerts need a connection.</p>
    <BrowserStorage />
  </>;
}

/** Ignore the previous frame’s reply and cancel outstanding lookups as soon as
 * the user edits the area or switches profiles off. Saving needs a final size. */
function useHeightQuote(base: Quote | undefined, selected: boolean) {
  const layer = useMap(s => s.layers.get('elevation'));
  const urls = useMemo(() => base && !base.area.heights && readableTerrain(layer)
    ? heightWindow(base.kit.release.release,base.area.bounds,base.area.outline) : undefined, [base,layer]);
  const [answer,setAnswer] = useState<{ base: Quote; quote?: Quote; error?: string }>();
  const needed = selected && !!urls;
  useEffect(() => {
    if (!needed || !base || !urls || answer?.base === base) return;
    const stop = new AbortController();
    async function measure(q: Quote, urls: string[]) {
      const heights = await measureHeights(urls,stop.signal);
      const area = { ...q.area, heights, bytes: q.area.bytes + heightBytes(heights) };
      const elevation = heightBytes(await missingHeights(area));
      if (!stop.signal.aborted) setAnswer({ base: q, quote: { ...q, area, elevation } });
    }
    measure(base,urls).catch(e => {
      if (!stop.signal.aborted) setAnswer({ base, error: errorText(e) });
    });
    return () => stop.abort();
  },[base,urls,needed,answer]);
  const result = needed && answer?.base === base ? answer : undefined;
  return { estimate: result?.quote ?? base, eligible: !!urls, blocked: needed && !result?.quote,
    error: result?.error, retry: () => setAnswer(undefined) };
}

export function Keep({ target }: { target: Target }) {
  const { bounds, tripId } = target;
  const [repair, setRepair] = useState<string>();
  const [lostRouting, setLostRouting] = useState(false);
  const [resume,setResume] = useState<string>();
  const id = resume ?? repair ?? target.id;
  const [name, setName] = useState(target.name);
  const [base, setQuote] = useState<Quote>();
  const [profiles, setProfiles] = useState(false);
  const [extend, setExtend] = useState<Area>();
  const terrain = useHeightQuote(base,profiles);
  const [error, setError] = useState('');
  const [again, setAgain] = useState(0);
  const [routing, setRouting] = useState(true);
  const [existing, setExisting] = useState<Area>();
  const release = useMap((s) => s.release);
  const { busy, done, list, progress, error: failure } = useAreas();
  const interrupted = list?.find(a => a.id === id && a.before);
  const maps = useLayerQuote(base, terrain.estimate, !!busy);
  const q = maps.quote;
  const app = useApp();
  useEffect(() => {
    frame(bounds);
    return () => useAreas.setState({ error: undefined, done: undefined });
  },[bounds]);
  useEffect(() => {
    let live = true;
    async function prepare() {
      setError(''); setQuote(undefined); setExisting(undefined);
      const previous = extend ?? (id ? await readArea(id) : undefined);
      if (!live) return;
      if (!extend && !repair && previous?.complete && useAreas.getState().list?.find((a) => a.id === id)?.complete) {
        setExisting(previous);
        return;
      }
      if (!release) throw Error('The map release hasn’t loaded yet.');
      const estimate = await quote(bounds, target.name,release,tripId,previous,target.rectangle ? undefined : target.outline);
      const duplicate = await readArea(estimate.area.id);
      if (live) {
        if (!extend && !repair && duplicate?.complete && !estimate.tiles && !estimate.elevation && !estimate.maps && !estimate.kit.bytes &&
          !(await missingHeights(duplicate)).length && await hasKit() && live) setExisting(duplicate);
        setQuote(estimate);
      }
    }
    prepare().catch((e) => { if (live) setError(errorText(e)); });
    return () => { live = false; };
  },[target, release, again, bounds, id, tripId, extend, repair]);
  useEffect(() => {
    if (failure && !busy) {
      if (extend) {
        // Once an extension has started, its on-disk receipt also owns the
        // partial downloads. Resume from that exact set of layers.
        setResume(extend.id);
        setExtend(undefined);
      }
      setAgain(n => n+1);
    }
  },[failure,busy,extend]);
  const complete = done && done.id === q?.area.id ? done : existing;
  const [w,s,e,n] = bounds;
  const size = lengthText(distance([w,(s+n)/2],[e,(s+n)/2])) + ' × ' + lengthText(distance([w,s],[w,n]));
  const bytes = q ? q.tiles + q.elevation + q.maps + q.kit.bytes + (routing ? q.network?.bytes ?? 0 : 0) : 0;
  const blocked = terrain.blocked || maps.blocked;
  const unchanged = extend && q?.area.heights === base?.area.heights && q?.area.layers === base?.area.layers;
  function addTo(area: Area, elevation: boolean) {
    setName(area.name);
    maps.reset();
    setExisting(undefined); setQuote(undefined); setExtend(area); setProfiles(elevation); setRouting(false);
    useAreas.setState({ done: undefined, error: undefined });
  }
  const noRoom = !!q && q.available !== undefined && bytes > q.available;
  return <>
    <div data-peek>
      <PageHeader eyebrow={size} title={complete ? complete.name : extend ? 'Add map layers' : 'Save offline map'}
        meta={complete ? `${bytesText(complete.bytes)} · Available offline` : target.sketch ? 'Inside the green outline' : tripId || target.outline ? 'Topo around your trip' : 'Inside the green outline'} />
      {target.outline && !id && !extend && !done && <div className="filter-bar" role="group" aria-label="Map coverage">
        {[false,true].map((rectangle) => <button key={String(rectangle)} disabled={!!busy}
          aria-pressed={rectangle === !!target.rectangle} onClick={() => {
            if (rectangle === !!target.rectangle) return;
            setQuote(undefined);
            setExisting(undefined);
            app.open({ ...target, rectangle }, app.detent);
          }}>{rectangle ? 'Rectangle' : target.sketch ? 'Your outline' : 'Around route'}</button>)}
      </div>}
      {complete ? <div className="actions">
        <Action primary icon="map" onClick={() => void showArea(complete)}>Open map</Action>
        <Action onClick={() => app.stack.at(-2)?.page === 'offline' ? app.back() : app.open({ page: 'offline' },'half')}>All maps</Action>
      </div> : q && !progress ? <div className="actions">
        <Action primary icon="download" disabled={!!busy || !name.trim() || noRoom || blocked || !!unchanged} onClick={() =>
          void saveMap({ ...q, area: { ...q.area, name: name.trim() } },routing)}>
          {blocked ? terrain.error || maps.failed ? 'Check selected layers' : 'Checking size…' : unchanged ? 'Choose a layer' : `${extend ? 'Update' : failure || id ? 'Resume' : 'Save'} · ${bytesText(bytes)}`}
        </Action>
        {extend && !failure ? <Action disabled={!!busy} onClick={() => {
          maps.reset(); setProfiles(false); setExtend(undefined);
        }}>Cancel</Action> : !extend && !tripId && !target.outline && !id && <Action icon="frame" disabled={!!busy} onClick={chooseView}>Use new view</Action>}
      </div> : !error && !progress && <p className="loading-dots">Checking map size</p>}
      <TransferStatus />
      {repair && !complete && !progress && !failure && <p className="note warn" role="alert">Some map files are missing or damaged. Resume to replace them.{lostRouting && ' Offline routing also needs to be downloaded again.'}</p>}
      {error && <p className="note warn" role="alert">{error} <button onClick={() => setAgain(again+1)}>Retry</button></p>}
    </div>
    {complete ? <>
      <Fact k="Saved" v={new Date(complete.updated).toLocaleDateString('en-NZ')} />
      <Fact k="Map" v="Vector Topo50 & Topo250" />
      {complete.heights && <Fact k="Elevation profiles" v={bytesText(heightBytes(complete.heights))} />}
      <SavedLayers area={complete} show={osm => void showArea(complete,osm ? 'osm' : 'aerial')} />
      {release && (canAddLayers(complete) ?
        <button className="full-action" disabled={!!busy} onClick={() => addTo(complete,false)}>Add map layers</button> :
        !complete.heights && heightWindow(release.release,complete.bounds,complete.outline) &&
        <button className="full-action" disabled={!!busy} onClick={() => addTo(complete,true)}>Add elevation profiles</button>)}
      <CheckMap key={complete.id} area={complete} busy={!!busy} repair={routing => {
        maps.reset(); setProfiles(false);
        setResume(undefined); setRepair(complete.id); setLostRouting(routing);
        setExisting(undefined);
        setQuote(undefined);
        setExtend(undefined);
        setRouting(routing);
        useAreas.setState({done:undefined});
        setAgain(n => n+1);
      }} />
      <button className="danger full-action" disabled={!!busy} onClick={async () => {
        if (!confirm(`Remove the offline map “${complete.name}”? Locations and routes in your Library will stay here.`)) return;
        await deleteMap(complete);
        if (!useAreas.getState().error) useApp.setState({ stack: [{ page: 'home' },{ page: 'offline' }], detent: 'half' });
      }}>Remove offline map</button>
    </> : q && <>
      {noRoom && <p className="note warn">There isn’t enough room for this map. Choose a smaller area or free up some space.</p>}
      <label className="entry">Map name<input className="field" value={name} maxLength={140} onFocus={inputFocus} disabled={!!busy} onChange={(e) => setName(e.target.value)} /></label>
      <Fact k="Topo tiles" v={q.tiles ? bytesText(q.tiles) : 'Already stored'} />
      {base?.area.heights ? <Fact k="Elevation profiles" v={q.elevation ? bytesText(q.elevation) : 'Already stored'} /> :
        terrain.eligible ? <Switch label="Elevation profiles" on={profiles}
          detail={!profiles ? 'Check size for this area' : terrain.blocked ? (terrain.error || 'Checking size…') :
            q.elevation ? bytesText(q.elevation) : 'Already stored'}
          disabled={!!busy} onChange={() => setProfiles(!profiles)} /> :
          <Fact k="Elevation profiles" v="Choose a smaller area with terrain coverage" />}
      {terrain.error && <button className="full-action" onClick={terrain.retry}>Retry elevation</button>}
      {maps.options}
      <Fact k="App & search" v={q.kit.bytes ? `${bytesText(q.kit.bytes)} · Shared by all maps` : 'Already stored'} />
      {q.network ? <Switch label={q.local ? 'Update offline routing' : 'Route offline'} detail={`Paths & roads across New Zealand · ${bytesText(q.network.bytes)}`} on={routing} onChange={() => !busy && setRouting(!routing)} /> :
        <Fact k="Paths & roads" v={q.local ? 'Already stored' : 'Unavailable for download'} />}
      {q.available != null && <p className="t-small">About {bytesText(q.available)} available in browser storage. Sizes exclude data already kept by Bushline.</p>}
      <p className="t-small">Keep this tab open until saving finishes. You can browse while the map downloads.</p>
    </>}
    {!complete && !extend && id && !busy && (interrupted ? <>
      <p className="t-small">The original map stays on this device while you add layers.</p>
      <button className="danger full-action" onClick={async () => {
        if (!confirm('Discard the unfinished layers and keep your original map?')) return;
        await deleteMap(interrupted,true);
        if (!useAreas.getState().error) {
          maps.reset(); setProfiles(false);
          setAgain(n => n+1);
        }
      }}>Discard added layers</button>
    </> : <button className="danger full-action" onClick={async () => {
      const area = await readArea(id);
      if (area && confirm('Delete this unfinished download?')) { await deleteMap(area); app.back(); }
    }}>Remove unfinished map</button>)}
  </>;
}
