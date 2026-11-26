import { useEffect, useRef, useState } from 'react';
import { search, wantData } from '../../lib/data';
import { formatLatLon, parseCoordinates, type LngLat } from '../../lib/geo';
import type { SearchHit } from '../../lib/types';
import { flyTo, frame, useMap } from '../../map/controller';
import { useApp } from '../../state/store';
import { Icon } from '../icons';
import { Row, Section } from '../common';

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
  app.open({ page: 'doc', id: hit.id }, 'half');
  // Topo50 is a 1:50,000 map; about z13.5 shows it at paper size, closer only magnifies.
  if (hit.bounds) frame(hit.bounds, 14);
  else flyTo(hit.at, 13.5);
}

/** The map centre, in its own component: it changes every frame the map moves. */
function NearHere() {
  return useMap((s) => formatLatLon(s.centre));
}

export function Home() {
  const [q, setQ] = useState('');
  const [hits, setHits] = useState<{ doc: SearchHit[]; places: SearchHit[] } | null>(null);
  const datasets = useMap((s) => s.datasets);
  const setDetent = useApp((s) => s.setDetent);
  const input = useRef<HTMLInputElement>(null);
  const coords = parseCoordinates(q);

  useEffect(() => {
    if (q.trim()) wantData();
    if (q.trim().length < 2) return setHits(null);
    let live = true;
    const t = setTimeout(() => search(q, useMap.getState().centre).then((r) => live && setHits(r)), 120);
    return () => {
      live = false;
      clearTimeout(t);
    };
  }, [q, datasets]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === '/' && document.activeElement?.tagName !== 'INPUT') {
        e.preventDefault();
        input.current?.focus();
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  const searching = q.trim().length > 0;
  // Place names load after DOC, so this waits for both.
  const loaded = useMap((s) => s.dataDone);
  return (
    <div>
      <label className="search" data-peek>
        <Icon name="search" size={19} />
        <input
          ref={input}
          value={q}
          onChange={(e) => setQ(e.target.value)}
          onFocus={() => setDetent('full')}
          onKeyDown={(e) => {
            if (e.key === 'Escape') {
              setQ('');
              input.current?.blur();
            }
            if (e.key === 'Enter') {
              const first = hits?.places[0] ?? hits?.doc[0];
              if (coords) goTo(coords);
              else if (first) openHit(first);
            }
          }}
          placeholder="Search or paste coordinates"
          aria-label="Search places, DOC tracks, huts and campsites"
          enterKeyHint="search"
          autoComplete="off"
          spellCheck={false}
        />
        {searching && (
          <button className="round-icon" style={{ width: 28, height: 28 }} onClick={() => setQ('')} aria-label="Clear search">
            <Icon name="close" size={15} />
          </button>
        )}
      </label>

      {searching ? (
        <>
          {coords && (
            <Section title="Coordinates">
              <Row mark="coords" title={`Go to ${formatLatLon(coords)}`} sub="Drops a pin there" onClick={() => goTo(coords)} />
            </Section>
          )}
          {hits && hits.places.length > 0 && (
            <Section title="Places">
              {hits.places.slice(0, 8).map((h) => (
                <Row key={h.id} mark="place" title={h.name} sub={h.detail} onClick={() => openHit(h)} />
              ))}
            </Section>
          )}
          {hits && hits.doc.length > 0 && (
            <Section title="DOC tracks, walks, huts and campsites">
              {hits.doc.map((h) => (
                <Row key={h.id} mark={h.kind as 'track'} title={h.name} sub={h.kind.charAt(0).toUpperCase() + h.kind.slice(1)} trail={h.detail} onClick={() => openHit(h)} />
              ))}
            </Section>
          )}
          {hits && !coords && hits.doc.length + hits.places.length === 0 && q.trim().length >= 2 && (
            <p className="t-body empty">
              Nothing called “{q.trim()}”. Coordinates work too: -41.29, 174.78 or an NZTM pair.
            </p>
          )}
          {!loaded && <p className="t-small empty loading-dots">Loading DOC data and place names</p>}
        </>
      ) : (
        <Section title="Start somewhere">
          <div className="tiles">
            {STARTS.map((s) => (
              <button key={s.name} className="tile" onClick={() => flyTo(s.at, s.zoom)}>
                <Icon name="map" size={20} />
                <span>
                  <span className="t-label" style={{ display: 'block' }}>{s.name}</span>
                  <span className="t-small">{s.sub}</span>
                </span>
              </button>
            ))}
          </div>
          <p className="t-small" style={{ marginTop: 12 }}>
            Tap a hut, campsite or track on the map for its details. Near <NearHere />.
          </p>
        </Section>
      )}
    </div>
  );
}

function goTo(at: LngLat) {
  useApp.getState().open({ page: 'place', hit: { kind: 'place', id: `pin:${at.join(',')}`, name: 'Dropped pin', detail: formatLatLon(at), at } }, 'half');
  flyTo(at, 14);
}
