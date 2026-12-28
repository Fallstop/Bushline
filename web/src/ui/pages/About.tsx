import { useMap } from '../../map/controller';
import { usePersonal } from '../../custom/catalog';
import { provider } from '../../custom/model';
import { useApp } from '../../state/store';
import { Fact, PageHeader, Section, Switch } from '../common';

export function About() {
  const release = useMap((s) => s.release);
  const layers = useMap((s) => s.layers);
  const personal = usePersonal(s => s.rows).filter(l => l.visible && l.kind === 'tiles');
  const datasets = useMap((s) => s.datasets);
  const topo = useMap((s) => s.topo);
  const status = useMap((s) => s.topoStatus);
  const hud = useApp((s) => s.hud);
  const setHud = useApp((s) => s.setHud);
  return (
    <div>
      <div data-peek>
        <PageHeader eyebrow="Bushline on the web" title="About Bushline" meta={release ? `Map release ${release.release}` : undefined} />
      </div>
      <p className="t-body">
        Explore Aotearoa New Zealand on LINZ Topo50, OpenStreetMap and aerial photos, with DOC tracks, huts and campsites. Routes and saved places are stored in this browser. GPX files let you move them between devices.
      </p>
      <p className="note warn">Not field-tested. Don’t rely on Bushline as your only means of navigation, and check DOC for closures and alerts before you go.</p>
      <p className="t-body"><a href="/download">Get the Android app</a> · <a href="/privacy">Privacy</a></p>
      {!!personal.length && <Section title="Your tile providers">
        {personal.map(l => l.kind === 'tiles' && <Fact key={l.id} k={l.name} v={l.credit || provider(l.url)} />)}
      </Section>}
      <Section title="Vector Topo">
        {topo ? (
          <>
            <Fact k="Pack" v={`${(topo.pointer.bytes / 1e6).toFixed(0)} MB${topo.pointer.sheets ? `, ${topo.pointer.sheets} sheets` : ''}`} />
            {topo.pointer.note && <Fact k="Coverage" v={topo.pointer.note} />}
            <Fact k="Drawn with" v={topo.backend} />
            {status && <Fact k="Now" v={`${status.state}${status.reason ? `: ${status.reason}` : ''}`} />}
          </>
        ) : (
          <p className="t-small">Starts when the Topo basemap is shown.</p>
        )}
        <p className="t-small">Drawn in your browser from LINZ’s vector Topo50 data by Bushline’s renderer, matched to the printed 1:50,000 sheets.</p>
        <Switch label="Show frame times" detail="Frame rate, the vector layer’s cost per frame, and its tiles" on={hud} onChange={() => setHud(!hud)} />
      </Section>
      <Section title="Map data">
        {[...layers.entries()].map(([id, l]) => (
          <Fact key={id} k={l.name} v={l.attribution} />
        ))}
        {datasets.map((d) => (
          <Fact key={d.id} k={d.name} v={d.attribution} />
        ))}
        {/* Live alerts come with their own credit line; it applies only while they are shown. */}
        {datasets.map((d) => d.alertsAttribution && <Fact key={`${d.id}-alerts`} k="DOC alerts" v={d.alertsAttribution} />)}
      </Section>
      <Section title="Open source">
        <p className="t-small">
          Map rendering by MapLibre GL JS (BSD-3-Clause). Map labels use Noto Sans and the interface uses the Roboto family. Both use the SIL Open Font License. See the <a href="/licences/bundled.txt">font and library notices</a>. The Topo renderer is written in Blood (MIT).
          GPX import uses <a href="/licences/saxes.txt">saxes (ISC)</a> and <a href="/licences/xmlchars.txt">xmlchars (MIT)</a>.
        </p>
        <p className="t-small">
          The names on the Topo map are set in Nimbus Sans, © 2014, 2015 (URW)++ Design & Development, used under the{' '}
          <a href="/licences/nimbus-sans-ofl.txt">SIL Open Font License 1.1</a>.
        </p>
      </Section>
    </div>
  );
}
