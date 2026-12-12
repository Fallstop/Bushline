import { useEffect, useState } from 'react';
import { wantGuide, walkReference } from '../lib/data';
import type { WalkReference } from '../lib/guide';
import { useMap } from '../map/controller';
import { MissingData } from './ReferenceStatus';
import { GuideAlerts } from './GuideAlerts';
import { Row } from './common';
import { openHit } from './pages/Home';

/** Alerts belong to the current guide, even if the geometry was saved months earlier. */
export function WalkSource({ id, link = false }: { id: string; link?: boolean }) {
  const state = useMap(s => s.availability['doc-guide']);
  const guide = useMap(s => s.datasets.find(d => d.id === 'doc-guide'));
  const [ref, set] = useState<WalkReference | null>();
  useEffect(() => {
    if (!guide) { wantGuide(); return; }
    let active = true;
    void walkReference(id).then(r => { if (active) set(r); }, () => { if (active) set(null); });
    return () => { active = false; };
  }, [id, guide]);
  if (state === 'failed') return <MissingData guideOnly />;
  if (state === 'loading' || (state === 'ready' && (ref === undefined || ref && ref.hit.id !== id)))
    return <p className="t-small loading-dots" role="status">Checking DOC alerts</p>;
  if (!ref) return <p className="t-small">Saved DOC line · Alerts unavailable</p>;
  return <>
    <GuideAlerts compact alerts={ref.alerts} url={ref.url} />
    {link && <Row mark="walk" title={ref.hit.name} sub={ref.time ? 'View DOC guide · ' + ref.time : 'View DOC guide'} onClick={() => openHit(ref.hit)} />}
  </>;
}
