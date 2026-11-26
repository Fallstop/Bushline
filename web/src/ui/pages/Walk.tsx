import { useEffect, useState } from 'react';
import { walkDetail, wantGuide } from '../../lib/data';
import { fromHere } from '../../lib/geo';
import { detailLines, difficulty, type WalkDetail } from '../../lib/guide';
import type { LngLat } from '../../lib/geo';
import { flyTo, frame, showWalkLine, useMap } from '../../map/controller';
import { Action, Fact, PageHeader, Row, Section, sentence, shareLink, snapshot } from '../common';
import { DocLink, GuideDate, Intro, Photos, Sections } from '../guide';
import { GuideAlerts } from '../GuideAlerts';
import { openHit } from './Home';
import { usePin } from './Place';

function WalkPin({ at }: { at: LngLat }) {
  usePin(at);
  return null;
}

/** DOC's line for the walk, drawn as the selected line while the page is open. */
function WalkLine({ lines }: { lines: LngLat[][] }) {
  useEffect(() => {
    showWalkLine(lines);
    return () => showWalkLine(null);
  }, [lines]);
  return null;
}

/** "Tracks here" shows this many, then a row that shows the rest. */
const TRACKS_SHOWN = 4;

/** A DOC walk from the guide: where it is, what DOC says, and the tracks and huts there. */
export function Walk({ id }: { id: string }) {
  const [d, setD] = useState<WalkDetail | null | undefined>(undefined);
  const [allTracks, setAllTracks] = useState(false);
  const position = useMap((s) => s.position);
  const datasets = useMap((s) => s.datasets);
  const guideInfo = datasets.find((x) => x.id === 'doc-guide');
  const guideDate = guideInfo?.snapshotDate;

  useEffect(() => wantGuide(), []);
  useEffect(() => {
    let live = true;
    walkDetail(id).then((r) => live && setD(r), () => live && setD(null));
    return () => {
      live = false;
    };
  }, [id, guideInfo]);

  if (d === undefined || (d === null && !guideDate)) return <PageHeader title="Loading" meta={<span className="loading-dots">DOC guide</span>} />;
  if (d === null) return <PageHeader title="Not found" meta="This walk is not in the current DOC guide." />;

  const w = d.walk;
  const grade = difficulty(w);
  const link = `${location.origin}/?doc=${encodeURIComponent(id)}${location.hash}`;
  // The header has the grade and time; these are the rest worth a glance.
  const facts: [string, string | undefined][] = [
    ['Distance', w.distance ?? detailLines(w, 'Distance')?.join(', ')],
    ['Dogs', w.dogs ?? detailLines(w, 'Dog access')?.join(' ')],
    ['Wheelchairs and buggies', w.wheelchairs === true ? 'Suitable' : undefined],
    ['Mountain biking', w.mtb ? [w.mtb.time, w.mtb.difficulty].filter(Boolean).join(' · ') || 'Yes' : undefined],
  ];
  return (
    <div>
      {d.lines ? <WalkLine lines={d.lines} /> : <WalkPin at={d.at} />}
      <div data-peek>
        <PageHeader eyebrow={['DOC walk', grade].filter(Boolean).join(' · ')} title={w.name} meta={[w.time, position && fromHere(position.at, d.at)].filter(Boolean).join(' · ')} />
      </div>
      <div className="actions">
        <Action icon={d.bounds ? 'frame' : 'pin'} primary onClick={() => (d.bounds ? frame(d.bounds, 15) : flyTo(d.at, 14))}>
          Show on map
        </Action>
        <Action icon="share" onClick={() => shareLink(w.name, link)}>
          Share
        </Action>
      </div>
      <GuideAlerts alerts={d.alerts} url={w.url} />
      {w.photos && <Photos photos={w.photos} />}
      <Intro intro={w.intro} body={w.body} />
      {facts.some(([, v]) => v) && (
        <Section title="Details">
          {facts.map(([k, v]) => v && <Fact key={k} k={k} v={v} />)}
        </Section>
      )}
      <Sections sections={w.sections} />
      <DocLink url={w.url} />
      {d.tracks.length > 0 && (
        <Section title="Tracks here">
          {(allTracks || d.tracks.length <= TRACKS_SHOWN ? d.tracks : d.tracks.slice(0, TRACKS_SHOWN)).map((t) => (
            <Row key={t.id} mark="track" title={t.name} sub="DOC track" onClick={() => openHit(t)} />
          ))}
          {!allTracks && d.tracks.length > TRACKS_SHOWN && <Row title={`All ${d.tracks.length} tracks`} onClick={() => setAllTracks(true)} />}
        </Section>
      )}
      {d.nearby.length > 0 && (
        <Section title="Nearby">
          {d.nearby.map((h) => (
            <Row key={h.id} mark={h.kind as 'hut'} title={h.name} sub={sentence(h.kind)} trail={h.detail} onClick={() => openHit(h)} />
          ))}
        </Section>
      )}
      <GuideDate date={snapshot(guideDate)} />
    </div>
  );
}
