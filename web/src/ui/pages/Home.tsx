import { useEffect, useMemo, useRef, useState } from 'react';
import { nearby, search, wantData } from '../../lib/data';
import { formatLatLon, parseCoordinates, type LngLat } from '../../lib/geo';
import { pastedLocation, pinLink } from '../../lib/mapLinks';
import type { SearchHit } from '../../lib/types';
import { flyTo, frame, getMap, showCountry, useMap, visibleCentre } from '../../map/controller';
import { currentPage, useApp, visit } from '../../state/store';
import { AppHint } from '../AppHint';
import { Icon } from '../icons';
import { MissingData } from '../ReferenceStatus';
import { useWide } from '../Sheet';
import { PageHeader, Row, Section } from '../common';
import { asPoint, goBack } from '../../planner/navigation';
import { usePlan } from '../../planner/plan';
import type { IndexRow, Waypoint } from '../../planner/model';
import { choosePoint, collapse, mainTrip, SavedRow, StartTools, UsePosition, useMatches } from '../TripTools';

/** Places to start: mountains and tracks where the vector Topo is at its best. */
const STARTS: { name: string; sub: string; at: LngLat; zoom: number }[] = [
  { name: 'Tongariro Alpine Crossing', sub: 'Volcanic plateau', at: [175.64, -39.14], zoom: 12.5 },
  { name: 'Aoraki / Mount Cook', sub: 'Southern Alps', at: [170.14, -43.6], zoom: 12 },
  { name: 'Mount Taranaki', sub: 'Egmont National Park', at: [174.06, -39.3], zoom: 12 },
  { name: 'Wellington', sub: 'Town belt and south coast', at: [174.77, -41.29], zoom: 13 },
];

export function openHit(hit: SearchHit) {
  const app = useApp.getState();
  if (hit.kind === 'place') {
    app.open({ page: 'place', hit }, 'half');
    flyTo(hit.at, 13);
    return;
  }
  app.selectTrack(hit.kind === 'track' ? hit.id.replace(/^doc:/, '') : null);
  app.open({ page: 'doc', id: hit.id }, 'half', true);
  // Topo50 is a 1:50,000 map; about z13.5 shows it at paper size, closer only magnifies.
  if (hit.bounds) frame(hit.bounds, 14);
  else flyTo(hit.at, 13.5);
}

/** Query at rest, and only while the results can be seen. Movement doesn't redraw the sheet. */
function AroundHere() {
  const wide = useWide();
  const show = useApp((s) => s.detent !== 'peek') || wide;
  const ready = useMap((s) => s.ready && s.datasets.some((d) => d.id === 'doc'));
  const [area, setArea] = useState<{ at: LngLat; hits: SearchHit[] }>();
  useEffect(() => {
    const map = getMap();
    if (!ready || !map || !show) return;
    let job: ReturnType<typeof setTimeout>, current = 0;
    function look() {
      const id = ++current;
      const at = visibleCentre();
      const radius = Math.min(25000, Math.max(3500, useMap.getState().mpp*450));
      if (useMap.getState().zoom < 8) setArea({ at, hits: [] });
      else void nearby(at,radius,4).then((hits) => { if (current === id) setArea({ at,hits }); }).catch(() => {});
    }
    function refresh() {
      ++current;
      clearTimeout(job);
      job = setTimeout(look,240);
    }
    // The list makes the sheet taller. Coming after the sheet has opened, it would move the buttons above it under a finger.
    if (map.isMoving()) refresh();
    else look();
    map.on('moveend',refresh);
    return () => { ++current; clearTimeout(job); map.off('moveend',refresh); };
  },[show,ready]);
  if (!show || !area) return null;
  return <>
    {area.hits.length > 0 && <Section title="Near the map centre">
      {area.hits.map((h) => <Row key={h.id} mark={h.kind} alerts={h.alertCount} title={h.name} trail={h.detail} onClick={() => openHit(h)} />)}
    </Section>}
    <button className="map-reference" onClick={() => goTo(area.at)}><Icon name="frame" size={16} /> {formatLatLon(area.at)}</button>
  </>;
}

type Hits = { doc: SearchHit[]; places: SearchHit[] };

export function Home({ picking = false, to }: { picking?: boolean; to?: Waypoint }) {
  const saved = visit(useApp(currentPage));
  const [q, update] = useState(saved.query ?? '');
  const [typed, setTyped] = useState(q);
  const setQ = (v: string) => {
    if (!saved.query || !v) saved.from = v ? visibleCentre() : undefined;
    saved.query = v;
    saved.searchOrder = undefined;
    input.current?.closest('.sheet-body')?.scrollTo({top:0});
    update(v);
  };
  const [result, setResult] = useState<{ q: string; hits: Hits }>();
  const datasets = useMap((s) => s.datasets);
  const availability = useMap(s => s.availability);
  const loaded = !Object.values(availability).includes('loading');
  const setDetent = useApp((s) => s.setDetent);
  const selected = usePlan((s) => s.plan?.selected);
  const input = useRef<HTMLInputElement>(null);
  const pasted = useMemo(() => pastedLocation(q), [q]);
  const docId = pasted?.kind === 'doc' ? pasted.id : undefined;
  const pin = pasted?.kind === 'pin' ? pasted : undefined;
  const coords = pin?.at ?? (q.includes('://') ? null : parseCoordinates(q));
  const matches = useMatches(pasted ? '' : q, picking).slice(0, pasted ? 0 : q ? 6 : 3);
  const hits = result?.q === q ? result.hits : undefined;
  const docFirst = saved.searchOrder?.docFirst ?? false;
  const doc = useMemo(() => {
    const current = hits?.doc ?? [];
    const order = saved.searchOrder?.doc;
    if (!order?.length) return current;
    const rank = new Map(order.map((id,i) => [id,i]));
    return current.slice().sort((a,b) => (rank.get(a.id) ?? order.length) - (rank.get(b.id) ?? order.length));
  }, [hits, saved]);
  const line = picking && docId && (doc[0]?.kind === 'track' || doc[0]?.kind === 'walk');
  const opening = q.trim().length > 0;
  const atRest = useApp(s => s.detent === 'peek');
  const title = to ? 'Start from' : selected?.mode === 'move' ? `Move point ${selected.index+1}` : 'Add a point';

  useEffect(() => {
    if (q.trim() && !coords) wantData();
    if (q.trim().length < 2 || coords) { setTyped(''); return; }
    const t = setTimeout(() => setTyped(q), 110);
    return () => clearTimeout(t);
  }, [q, !!coords]);

  // Debounce keystrokes only. A finished dataset can answer the current
  // query immediately, even when others are still loading.
  useEffect(() => {
    if (!typed || typed !== q || coords) return;
    let live = true;
    void search(q,saved.from ?? visibleCentre(),picking,docId).then(hits => { if (live) setResult({q,hits}); },
      () => { if (live) setResult(undefined); });
    return () => { live = false; };
  }, [q, typed, datasets, availability.doc, picking, saved, docId, !!coords]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === '/' && !e.ctrlKey && !e.metaKey && !/^(INPUT|TEXTAREA)$/.test(document.activeElement?.tagName ?? '')) {
        e.preventDefault();
        input.current?.focus();
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  // Once the user scrolls or opens a result, preserve its position. Keep
  // only ids on the visit so labels, alerts and distances still refresh.
  useEffect(() => {
    const body = input.current?.closest('.sheet-body');
    if (!body || !hits || !doc.length || saved.searchOrder) return;
    function hold() {
      if (saved.query === q && (body?.scrollTop ?? 0) > 0) {
        saved.searchOrder = { doc: doc.map(h => h.id), docFirst: !hits?.places.length };
        body?.removeEventListener('scroll', hold);
      }
    }
    body.addEventListener('scroll', hold);
    return () => body.removeEventListener('scroll', hold);
  }, [doc, hits, q, saved]);

  function openItem(hit: SearchHit) {
    if (!saved.searchOrder) saved.searchOrder = { doc: doc.map(h => h.id), docFirst: !!doc.length && !hits?.places.length };
    if (picking) choosePoint(asPoint(hit));
    else openHit(hit);
  }
  function openCoords(at: LngLat) {
    if (picking) choosePoint({ at, ...(pin?.name && {name:pin.name}) });
    else if (pin?.name) openHit({ kind:'place', id:'shared:' + at, name:pin.name, at, detail:formatLatLon(at) });
    else goTo(at);
  }
  function openSaved(row: IndexRow) {
    if (picking && row.type === 'place') choosePoint({ ...row.point, name: row.name });
    else mainTrip(row);
  }
  const placeHits = hits && hits.places.length > 0 && <Section title="Places">
    {hits.places.slice(0,8).map((h) => <Row key={h.id} mark="place" title={h.name} sub={h.detail} onClick={() => openItem(h)} />)}
  </Section>;
  return (
    <div>
      <div data-peek className={opening ? 'search-anchor' : undefined}>
        {picking && <PageHeader title={title} meta={to ? `Going to ${to.name || formatLatLon(to.at)}` : 'Tap the map or search below'} close={false} />}
        <div className="search">
          <Icon name="search" size={19} />
          <input
            ref={input}
            value={q}
            onChange={(e) => setQ(e.target.value)}
            onPaste={(e) => {
              const input = e.currentTarget;
              if (input.value && (input.selectionStart !== 0 || input.selectionEnd !== input.value.length)) return;
              const text = e.clipboardData.getData('text');
              if (!/[\r\n]/.test(text)) return;
              const link = pastedLocation(text);
              if (link?.kind !== 'pin') return;
              e.preventDefault();
              setQ(new URL(pinLink(link.at, link.name), location.origin).href);
            }}
            onFocus={() => setDetent('full')}
            onKeyDown={(e) => {
              if (e.key === 'Escape') {
                e.stopPropagation();
                if (!q && picking) return goBack();
                setQ('');
                input.current?.blur();
                collapse();
              }
              if (e.key === 'Enter') {
                const first = docFirst ? doc[0] ?? hits?.places[0] : hits?.places[0] ?? doc[0];
                if (coords) openCoords(coords);
                else if (matches[0]) openSaved(matches[0]);
                else if (first && !line) openItem(first);
              }
            }}
            placeholder="Search or paste coordinates"
            aria-label={picking ? 'Search for a route point' : 'Search places, DOC tracks, huts and campsites'}
            enterKeyHint="search"
            autoComplete="off"
            spellCheck={false}
          />
          {opening && <button className="clear-input" onClick={() => { setQ(''); input.current?.focus(); }} aria-label="Clear search"><Icon name="close" size={17} /></button>}
        </div>
        {(!opening || atRest) && !picking && <StartTools />}
      </div>
      {coords && <Section title={pin?.name ? 'Shared pin' : 'Coordinates'}>
        <Row mark="coords" title={pin?.name ?? formatLatLon(coords)}
          sub={pin?.name ? formatLatLon(coords) : picking ? 'Use this point' : 'Drop a pin here'} onClick={() => openCoords(coords)} />
      </Section>}
      {!opening && picking && <>
        <UsePosition />
        <Row mark="coords" title="Choose on the map" sub="Tap a pin or any point on the map" onClick={collapse} />
      </>}
      {matches.length > 0 && <Section title={opening ? 'Your Library' : picking ? 'Saved places' : 'Recently saved'}>
        {matches.map((r) => <SavedRow row={r} picking={picking} key={r.id} />)}
      </Section>}
      {opening && !coords ? (
        <>
          {!docFirst && placeHits}
          {line && <p className="t-body empty">This link opens a whole track. Choose a single point to add to your route.</p>}
          {!line && doc.length > 0 && <Section title="From DOC">
            {doc.map((h) => <Row key={h.id} mark={h.kind} alerts={h.alertCount} title={h.name} sub={h.kind.charAt(0).toUpperCase() + h.kind.slice(1)} trail={h.detail} onClick={() => openItem(h)} />)}
          </Section>}
          {docFirst && placeHits}
          {loaded && !Object.values(availability).includes('failed') && hits && !matches.length && !doc.length && !hits.places.length && !docId && <p className="t-body empty">No matches for “{q.trim()}”. Try a place name, -41.29, 174.78 or NZTM grid coordinates.</p>}
          {docId && hits && !doc.length && loaded && <p className="t-body empty">This item isn’t in the available DOC data.</p>}
          {q.trim().length < 2 ? <p className="t-small empty">Type at least two characters</p> :
           !loaded && <p className="t-small empty loading-dots">Loading DOC data and place names</p>}
          {q.trim().length >= 2 && <MissingData />}
        </>
      ) : !picking && !opening && (
        <><AppHint />
        <section>
          <div className="country-heading">
            <h2 className="t-section">Explore New Zealand</h2>
            <button onClick={() => { collapse(); showCountry(); }}><Icon name="frame" size={16} /> Show NZ</button>
          </div>
          <div className="tiles">
            {STARTS.map((s) => (
              <button key={s.name} className="tile" onClick={() => { collapse(); flyTo(s.at, s.zoom); }}>
                <Icon name="map" size={20} />
                <span>
                  <span className="t-label" style={{ display: 'block' }}>{s.name}</span>
                  <span className="t-small">{s.sub}</span>
                </span>
              </button>
            ))}
          </div>
          <p className="t-small">Tap the map to drop a pin. Select a hut, campsite or track for details.</p>
        </section>
        <AroundHere /></>
      )}
    </div>
  );
}

function goTo(at: LngLat) {
  useApp.getState().open({ page: 'place', hit: { kind: 'place', id: `pin:${at.join(',')}`, name: 'Dropped pin', detail: formatLatLon(at), at } }, 'half');
  flyTo(at, 14);
}
