import { pinLink } from '../../lib/mapLinks';
import { Share } from '../Share';
import * as maplibregl from 'maplibre-gl';
import { useEffect, useState } from 'react';
import { nearby } from '../../lib/data';
import { formatLatLon, formatNztm, fromHere, toNztm, type LngLat } from '../../lib/geo';
import type { SearchHit } from '../../lib/types';
import { flyTo, getMap, useMap } from '../../map/controller';
import { Action, Fact, PageHeader, Row, Section } from '../common';
import { onMainland } from '../../planner/model';
import { TripActions, collapse } from '../TripTools';
import { openHit } from './Home';

/** A red pin on the map at `at` while the page is open. */
export function usePin(at?: LngLat) {
  const ready = useMap((s) => s.ready);
  useEffect(() => {
    const map = getMap();
    if (!map || !at) return;
    const el = document.createElement('div');
    el.className = 'selected-place';
    el.style.pointerEvents = 'none';
    el.setAttribute('aria-hidden', 'true');
    el.innerHTML = '<svg width="30" height="38" viewBox="0 0 24 30"><path d="M12 28s-9-8.6-9-15.2a9 9 0 0 1 18 0C21 19.4 12 28 12 28Z" fill="#b5432a" stroke="#fff" stroke-width="1.8"/><circle cx="12" cy="12.6" r="3.2" fill="#fff"/></svg>';
    const marker = new maplibregl.Marker({ element: el, anchor: 'bottom' }).setLngLat(at).addTo(map);
    return () => void marker.remove();
  }, [at?.[0], at?.[1], ready]);
}

/** A gazetteer place or a dropped pin: where it is, and what DOC has nearby. */
export function Place({ hit }: { hit: SearchHit }) {
  const position = useMap((s) => s.position);
  const doc = useMap(s => s.availability.doc);
  const [near, setNear] = useState<SearchHit[]>([]);

  usePin(hit.at);

  useEffect(() => {
    let live = true;
    setNear([]);
    if (doc === 'ready' || doc === 'failed') {
      nearby(hit.at, 5000, 6).then(r => live && setNear(r), () => {});
    }
    return () => {
      live = false;
    };
  }, [hit, doc]);

  const shared = hit.id.startsWith('shared:');
  const dropped = hit.id.startsWith('pin:') || (shared && hit.name === 'Shared pin');
  return (
    <div>
      <div data-peek>
        <PageHeader eyebrow={shared ? 'Shared location' : dropped ? 'Coordinates' : 'Place name'} title={hit.name} meta={[hit.detail, position && fromHere(position.at, hit.at)].filter(Boolean).join(' · ')} />
      </div>
      <TripActions point={{ at: hit.at, name: dropped ? undefined : hit.name }} />
      <div className="actions">
        <Action icon="frame" onClick={() => { collapse(); flyTo(hit.at, 14); }}>
          Show on map
        </Action>
        <Share title={hit.name} hash={pinLink(hit.at, dropped ? undefined : hit.name)} />
      </div>
      <Section title="Coordinates">
        {onMainland(hit.at) && <Fact k="NZTM grid" v={<span className="t-mono">{formatNztm(toNztm(hit.at))}</span>} />}
        <Fact k="Lat/lon" v={<span className="t-mono">{formatLatLon(hit.at)}</span>} />
      </Section>
      {near.length > 0 && (
        <Section title="DOC nearby">
          {near.map((h) => (
            <Row key={h.id} mark={h.kind as 'hut'} title={h.name} sub={h.kind.charAt(0).toUpperCase() + h.kind.slice(1)} trail={h.detail} onClick={() => openHit(h)} />
          ))}
        </Section>
      )}
      {!shared && !dropped && <p className="t-small" style={{ marginTop: 16 }}>From the NZ Gazetteer. Not all names are official.</p>}
    </div>
  );
}
