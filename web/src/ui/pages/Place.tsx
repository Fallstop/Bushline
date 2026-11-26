import * as maplibregl from 'maplibre-gl';
import { useEffect, useState } from 'react';
import { nearby } from '../../lib/data';
import { formatLatLon, formatNztm, fromHere, toNztm, type LngLat } from '../../lib/geo';
import type { SearchHit } from '../../lib/types';
import { flyTo, getMap, useMap } from '../../map/controller';
import { Action, Fact, PageHeader, Row, Section, shareLink } from '../common';
import { openHit } from './Home';

/** A red pin on the map at `at` while the page is open. */
export function usePin(at: LngLat) {
  useEffect(() => {
    const map = getMap();
    if (!map) return;
    const el = document.createElement('div');
    el.innerHTML = '<svg width="30" height="38" viewBox="0 0 24 30"><path d="M12 28s-9-8.6-9-15.2a9 9 0 0 1 18 0C21 19.4 12 28 12 28Z" fill="#b5432a" stroke="#fff" stroke-width="1.8"/><circle cx="12" cy="12.6" r="3.2" fill="#fff"/></svg>';
    const marker = new maplibregl.Marker({ element: el, anchor: 'bottom' }).setLngLat(at).addTo(map);
    return () => void marker.remove();
  }, [at[0], at[1]]);
}

/** A gazetteer place or a dropped pin: where it is, and what DOC has nearby. */
export function Place({ hit }: { hit: SearchHit }) {
  const position = useMap((s) => s.position);
  const [near, setNear] = useState<SearchHit[]>([]);

  usePin(hit.at);

  useEffect(() => {
    let live = true;
    nearby(hit.at, 5000, 6).then((r) => live && setNear(r));
    return () => {
      live = false;
    };
  }, [hit]);

  const link = `${location.origin}/#map=14/${hit.at[1].toFixed(5)}/${hit.at[0].toFixed(5)}`;
  return (
    <div>
      <div data-peek>
        <PageHeader eyebrow={hit.id.startsWith('pin:') ? 'Coordinates' : 'Place name'} title={hit.name} meta={[hit.detail, position && fromHere(position.at, hit.at)].filter(Boolean).join(' · ')} />
      </div>
      <div className="actions">
        <Action icon="pin" primary onClick={() => flyTo(hit.at, 14)}>
          Show on map
        </Action>
        <Action icon="share" onClick={() => shareLink(hit.name, link)}>
          Share
        </Action>
      </div>
      <Section title="Coordinates">
        <Fact k="NZTM grid" v={<span className="t-mono">{formatNztm(toNztm(hit.at))}</span>} />
        <Fact k="Lat/lon" v={<span className="t-mono">{formatLatLon(hit.at)}</span>} />
      </Section>
      {near.length > 0 && (
        <Section title="DOC nearby">
          {near.map((h) => (
            <Row key={h.id} mark={h.kind as 'hut'} title={h.name} sub={h.kind.charAt(0).toUpperCase() + h.kind.slice(1)} trail={h.detail} onClick={() => openHit(h)} />
          ))}
        </Section>
      )}
      {!hit.id.startsWith('pin:') && <p className="t-small" style={{ marginTop: 16 }}>From the NZ Gazetteer. Not all names are official.</p>}
    </div>
  );
}
