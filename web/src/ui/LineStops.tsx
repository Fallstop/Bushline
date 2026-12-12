import { useEffect, useState } from 'react';
import { routeStops } from '../lib/data';
import { formatDistance } from '../lib/geo';
import type { RouteStop } from '../lib/types';
import { useMap } from '../map/controller';
import type { Leg } from '../planner/model';
import { parts } from '../planner/terrain';
import { Row, Section, sentence } from './common';
import { openHit } from './pages/Home';

export function LineStops({ stops, pieces }: { stops?: RouteStop[]; pieces: number }) {
  const [count, show] = useState(4);
  if (!stops?.length) return null;
  const more = Math.min(12, stops.length - count);
  return <Section title="Huts and campsites">
    <p className="t-small">Distances follow the route. The gap to each stop is straight across. Check access.</p>
    {stops.slice(0, count).map(({ place, offset, along, piece }) => {
      const info = pieces > 1 ? `Piece ${piece+1}` : sentence(place.kind);
      return <Row key={place.id} mark={place.kind} alerts={place.alertCount} title={place.name} trail={formatDistance(along)}
        sub={`${info} · ${formatDistance(offset)} away`} onClick={() => openHit(place)} />;
    })}
    {more > 0 && <Row title={`Show ${more} more`} trail={`${count} of ${stops.length}`} onClick={() => show(count + more)} />}
  </Section>;
}

/** No storage or network access. Wait for settled edits, then query the already loaded DOC worker. */
export function RouteStops({ legs }: { legs: Leg[] }) {
  const data = useMap(s => s.datasets.find(d => d.id === 'doc'));
  const alertsAt = useMap(s => s.datasets.find(d => d.id === 'doc-guide')?.alertsAt);
  const [result, set] = useState<{ legs: Leg[]; stops: RouteStop[]; pieces: number }>();
  useEffect(() => {
    if (!data || !legs.length) return;
    let active = true;
    const timer = setTimeout(() => {
      const lines = parts(legs);
      void routeStops(lines).then(stops => {
        if (active) set({ legs, stops, pieces: lines.length });
      }, () => { if (active) set(undefined); });
    }, 100);
    return () => { active = false; clearTimeout(timer); };
  }, [legs, data, alertsAt]);
  return data && result?.legs === legs ? <LineStops stops={result.stops} pieces={result.pieces} /> : null;
}
