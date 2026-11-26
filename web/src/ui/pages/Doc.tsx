import { useEffect, useState } from 'react';
import { docDetail, wantGuide } from '../../lib/data';
import { formatDistance, formatLatLon, formatNztm, fromHere, toNztm, type LngLat } from '../../lib/geo';
import { detailLines } from '../../lib/guide';
import type { DocDetail, DocFeature } from '../../lib/types';
import { frame, flyTo, useMap } from '../../map/controller';
import { useApp } from '../../state/store';
import { Action, Fact, More, PageHeader, Row, Section, sentence, shareLink, snapshot } from '../common';
import { DocLink, GuideDate, Intro, Photos, Sections } from '../guide';
import { GuideAlerts } from '../GuideAlerts';
import { openHit } from './Home';

const char = (f: DocFeature, key: string) => f.properties.characteristics?.[key]?.filter((v): v is string => v != null) ?? [];
const one = (f: DocFeature, key: string) => char(f, key)[0];
/** "Serviced-Alpine Hut" and "Serviced Alpine" compare equal. */
const letters = (s: string) => s.toLowerCase().replace(/[^a-z]/g, '');

/** Labels for DOC's WEB_* keys (DocPages.kt); the rest drop the prefix and read in sentence case. */
const LABELS: { [k: string]: string } = {
  WEB_ACCESS_CAMP: 'Access',
  WEB_DOGS_ALLOWED: 'Dogs',
  WEB_LANDSCAPE: 'Landscape',
  WEB_ACCEPTED_PASSES: 'Passes',
  WEB_ACTIVITIES: 'Activities',
  WEB_WALKING_DURATION: 'Walking time',
  WEB_TRACK_TYPE: 'Track type',
  WEB_PERMITTED_ACTIVITIES: 'Permitted',
  WEB_MTB_CATEGORY: 'Mountain biking',
  WEB_MTB_DURATION: 'Riding time',
};
const label = (k: string) => LABELS[k] ?? sentence(k.replace(/^WEB_/, '').replace(/_/g, ' ').toLowerCase());
const HIDDEN = new Set(['WEB_FACILITIES_HUT', 'WEB_FACILITIES_CAMP', 'WEB_HUT_BUNKS', 'WEB_NUM_SITES_NON_POWER', 'WEB_NUM_SITES_POWER', 'WEB_CATEGORY_CAMP', 'WEB_CATEGORY_TRACK']);

export function Doc({ id }: { id: string }) {
  const [d, setD] = useState<DocDetail | null | undefined>(undefined);
  const position = useMap((s) => s.position);
  const datasets = useMap((s) => s.datasets);
  const docDate = datasets.find((x) => x.id === 'doc')?.snapshotDate;
  const guideInfo = datasets.find((x) => x.id === 'doc-guide');
  const guideDate = snapshot(guideInfo?.snapshotDate);
  const selectTrack = useApp((s) => s.selectTrack);

  useEffect(() => wantGuide(), []);
  useEffect(() => {
    let live = true;
    docDetail(id).then((r) => live && setD(r), () => live && setD(null));
    return () => {
      live = false;
    };
    // The guide's info changes when it loads and when newer live alerts arrive.
  }, [id, datasets.length, guideInfo]);

  useEffect(() => {
    if (d?.feature.properties.kind === 'tracks') selectTrack(d.feature.properties.assetId);
  }, [d, selectTrack]);

  if (d === undefined) return <PageHeader title="Loading" meta={<span className="loading-dots">DOC data</span>} />;
  if (d === null) return <PageHeader title="Not found" meta="This DOC item is not in the current data." />;

  const f = d.feature;
  const p = f.properties;
  const raw = (p.rawProperties ?? {}) as { [k: string]: unknown };
  const status = one(f, 'USER_STATUS');
  const link = `${location.origin}/?doc=${encodeURIComponent(f.id)}${location.hash}`;
  const at: LngLat = f.geometry.type === 'Point' ? f.geometry.coordinates : [(d.bounds[0] + d.bounds[2]) / 2, (d.bounds[1] + d.bounds[3]) / 2];

  if (p.kind === 'tracks') {
    const pieces = f.geometry.type === 'MultiLineString' ? f.geometry.coordinates.length : 1;
    const accuracy = String((p.quality as { DataCaptureAccuracyStr?: string })?.DataCaptureAccuracyStr ?? '');
    const meta = [d.lengthMetres != null && formatDistance(d.lengthMetres), one(f, 'WEB_CATEGORY_TRACK'), status && sentence(status)].filter(Boolean).join(' · ');
    return (
      <div>
        <div data-peek>
          <PageHeader eyebrow="DOC track" title={p.name} meta={meta} />
        </div>
        <div className="actions">
          <Action icon="frame" primary onClick={() => frame(d.bounds, 15)}>
            Show all of it
          </Action>
          <Action icon="share" onClick={() => shareLink(p.name, link)}>
            Share
          </Action>
        </div>
        {status === 'CLSD' && <p className="note warn">DOC lists this track as closed. Check DOC for alerts before you go.</p>}
        {accuracy.includes('default geometry') && <p className="note">This line is approximate in places. Follow the track and its markers on the ground.</p>}
        {p.clipped && <p className="note">The map’s DOC data stops part-way along this track.</p>}
        <Details f={f} />
        {d.walks && d.walks.length > 0 && (
          <Section title="DOC walks">
            {d.walks.map((w) => (
              <Row key={w.id} mark="walk" title={w.name} sub={w.detail} onClick={() => openHit(w)} />
            ))}
          </Section>
        )}
        {d.nearby.length > 0 && (
          <Section title="Huts and campsites">
            {d.nearby.map((h) => (
              <Row key={h.id} mark={h.kind as 'hut'} title={h.name} sub={sentence(h.kind)} onClick={() => openHit(h)} />
            ))}
          </Section>
        )}
        <More title="About this data">
          {pieces > 1 && <Fact k="Pieces" v={pieces} />}
          {accuracy && <Fact k="Line drawn" v={accuracy} />}
          {one(f, 'PUBLIC_USE') && <Fact k="Public use" v={one(f, 'PUBLIC_USE')} />}
          <Fact k="DOC asset" v={<span className="t-mono">{p.assetId}</span>} />
          <Fact k="DOC open data" v={`as of ${snapshot(docDate)}`} />
        </More>
      </div>
    );
  }

  const camp = p.kind === 'campsites';
  const sites = [Number(one(f, 'WEB_NUM_SITES_NON_POWER') ?? 0), Number(one(f, 'WEB_NUM_SITES_POWER') ?? 0)];
  const g = d.guide;
  // The guide is newer than the national snapshot.
  const bunks = g?.bunks != null ? String(g.bunks) : one(f, 'WEB_HUT_BUNKS');
  const eyebrow = camp ? ['DOC campsite', one(f, 'WEB_CATEGORY_CAMP')].filter(Boolean).join(' · ') : String(raw.SubObjectType ?? 'DOC hut');
  const meta = [
    bunks && `${bunks.replace(/ each$/, '')} bunks`,
    camp && sites[0] + sites[1] > 0 && `${sites[0] + sites[1]} sites${sites[1] ? `, ${sites[1]} powered` : ''}`,
    status && sentence(status),
    position && fromHere(position.at, at),
  ]
    .filter(Boolean)
    .join(' · ');
  const facilities = g?.facilities?.length ? g.facilities : [...char(f, 'WEB_FACILITIES_HUT'), ...char(f, 'WEB_FACILITIES_CAMP')];
  const nztm = toNztm(at);
  return (
    <div>
      <div data-peek>
        <PageHeader eyebrow={eyebrow} title={p.name} meta={meta} />
      </div>
      <div className="actions">
        <Action icon="frame" primary onClick={() => flyTo(at, 14)}>
          Show on map
        </Action>
        <Action icon="share" onClick={() => shareLink(p.name, link)}>
          Share
        </Action>
      </div>
      {status && status !== 'OPEN' && <p className="note warn">DOC lists this {camp ? 'campsite' : 'hut'} as {sentence(status).toLowerCase()}.</p>}
      <GuideAlerts alerts={d.alerts} url={g?.url} />
      {g?.photos && <Photos photos={g.photos} />}
      {g && <Intro intro={g.intro} body={g.body} />}
      {facilities.length > 0 && (
        <Section title="Facilities">
          <div className="flags">
            {facilities.map((x) => (
              <span key={x} className="flag">
                {x}
              </span>
            ))}
          </div>
        </Section>
      )}
      {g ? (
        <>
          <Section title="Details">
            {([
              ['Bookings', detailLines(g, 'Bookings')?.join(' ')],
              ['Category', g.category && !letters(eyebrow).includes(letters(g.category)) ? g.category : undefined],
              ['From the road', detailLines(g, 'Walking time from nearest road')?.join(' ') ?? g.roadEnd],
            ] as [string, string | undefined][]).map(([k, v]) => v && <Fact key={k} k={k} v={v} />)}
          </Section>
          <Sections sections={g.sections} />
          <DocLink url={g.url} />
        </>
      ) : (
        <>
          <Details f={f} />
          <p className="note">Check DOC for bookings, fees and alerts before you go.</p>
        </>
      )}
      {d.nearby.length > 0 && (
        <Section title="Nearby">
          {d.nearby.map((h) => (
            <Row key={h.id} mark={h.kind as 'hut'} title={h.name} sub={sentence(h.kind)} trail={h.detail} onClick={() => openHit(h)} />
          ))}
        </Section>
      )}
      <More title="Coordinates">
        <Fact k="NZTM grid" v={<span className="t-mono">{formatNztm(nztm)}</span>} />
        <Fact k="Lat/lon" v={<span className="t-mono">{formatLatLon(at)}</span>} />
        <Fact k="DOC asset" v={<span className="t-mono">{p.assetId}</span>} />
        <Fact k="DOC date" v={snapshot(docDate)} />
      </More>
      {g && <GuideDate date={guideDate} />}
    </div>
  );
}

function Details({ f }: { f: DocFeature }) {
  const rows = Object.keys(f.properties.characteristics ?? {})
    .filter((k) => k.startsWith('WEB_') && !HIDDEN.has(k))
    .map((k) => [k, char(f, k).join(', ')] as const)
    .filter(([, v]) => v);
  if (rows.length === 0) return null;
  return (
    <Section title="Details">
      {rows.map(([k, v]) => (
        <Fact key={k} k={label(k)} v={v} />
      ))}
    </Section>
  );
}
