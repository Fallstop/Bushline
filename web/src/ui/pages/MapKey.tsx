import type { ReactNode } from 'react';
import { PageHeader, Section } from '../common';
import '../mapKey.css';

function SymbolRow({ title, symbol, children }: { title: string; symbol: ReactNode; children: ReactNode }) {
  return <div className="key-row">
    <svg width="34" height="34" viewBox="0 0 32 32" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="1.5">{symbol}</svg>
    <div><div className="t-label">{title}</div><div className="t-small">{children}</div></div>
  </div>;
}

const line = (ink: string, dashed = false) =>
  <path d="M3 25C12 25 19 8 29 8" stroke={ink} strokeWidth="3.6" strokeLinecap="round" strokeDasharray={dashed ? '4 6' : undefined} />;

export default function MapKey() {
  return <>
    <div data-peek><PageHeader title="Map key" meta="Bushline’s instruments and markings" /></div>
    <Section title="Reading the map">
      <SymbolRow title="Map bearing" symbol={<path d="M1 26v-7m5 7v-7m5 7v-7m5 7v-16m5 16v-7m5 7v-7m5 7v-7" />}>
        The middle tick shows which way the map faces. Ticks are 5° apart. Bearings increase clockwise from true north. Tap the arrow to return to north up.
      </SymbolRow>
      <SymbolRow title="Distance" symbol={<path d="M2 22V9h28v13M9 9v6m7-6v13m7-13v6" />}>
        The ruler shows ground distance near the map centre. From home, tap it to measure a line or close an outline to measure area.
      </SymbolRow>
    </Section>
    <Section title="Your trips">
      <SymbolRow title="Route" symbol={line('var(--route)')}>
        The solid purple line follows the planned or imported route. A line alone doesn’t tell you whether there’s a path on the ground.
      </SymbolRow>
      <SymbolRow title="Straight section" symbol={line('var(--route)',true)}>
        Purple dashes connect two points directly. Check the ground between them.
      </SymbolRow>
      <SymbolRow title="Marked closed" symbol={line('#ae4029',true)}>
        Rust-coloured dashes mark a closure in the route data. Check current access and alerts.
      </SymbolRow>
      <SymbolRow title="Recorded walk" symbol={line('#176a99')}>
        Blue shows recorded positions. A gap can mean a pause or lost signal.
      </SymbolRow>
      <SymbolRow title="Saved place" symbol={<circle cx="16" cy="16" r="6" fill="#ae4029" stroke="none" />}>
        Tap an orange dot to open the place and its notes.
      </SymbolRow>
    </Section>
    <Section title="DOC overlays">
      <SymbolRow title="Tracks" symbol={<g stroke="#d8352a" strokeWidth="2">
        <path d="M4 8h24" /><path d="M4 16h24" strokeDasharray="6 3" /><path d="M4 24h24" strokeLinecap="round" strokeDasharray=".1 3.9" />
      </g>}>
        Zoom in for red walking tracks, dashed tramping tracks and dotted routes. Select a line to check its grade.
      </SymbolRow>
      <SymbolRow title="Huts and campsites" symbol={<><circle cx="9" cy="11" r="3" fill="currentColor" />
        <path d="M20 10l7 13H13Z" /><path d="M17 23l3-5 3 5Z" fill="currentColor" /></>}>
        A dark dot marks a hut. A tent marks a campsite. Tap either for details.
      </SymbolRow>
    </Section>
    <p className="t-small">Choose which DOC markings appear in Map layers. Topo also has symbols printed into the map itself.</p>
  </>;
}
