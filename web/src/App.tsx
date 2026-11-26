import { useEffect, useRef } from 'react';
import { locate, start, useMap, zoomBy } from './map/controller';
import { useCredits } from './map/credits';
import { currentPage, useApp } from './state/store';
import { Icon } from './ui/icons';
import { Sheet, useWide } from './ui/Sheet';
import { TopBar } from './ui/TopBar';
import { Hud, TopoNotice } from './ui/TopoState';
import { About } from './ui/pages/About';
import { Doc } from './ui/pages/Doc';
import { Home } from './ui/pages/Home';
import { Layers } from './ui/pages/Layers';
import { Place } from './ui/pages/Place';
import { Walk } from './ui/pages/Walk';
import { PageBoundary } from './ui/PageBoundary';

function Page() {
  const page = useApp(currentPage);
  switch (page.page) {
    case 'layers':
      return <Layers />;
    case 'about':
      return <About />;
    case 'doc':
      // Keyed: another hut or walk is a new page, not this one's state carried over.
      return page.id.startsWith('doc-walk:') ? <Walk key={page.id} id={page.id} /> : <Doc key={page.id} id={page.id} />;
    case 'place':
      return <Place hit={page.hit} />;
    default:
      return <Home />;
  }
}

function Edge() {
  const credits = useCredits();
  const position = useMap((s) => s.position);
  const locating = useMap((s) => s.locating);
  const open = useApp((s) => s.open);
  return (
    <>
      <button className="credit" onClick={() => open({ page: 'about' }, 'full')} title="About Bushline and its map data">
        {credits}
      </button>
      <button className={`island fix${position ? ' centred' : ''}`} onClick={locate} aria-label="Show my location" title="Show my location">
        <Icon name="locate" style={{ opacity: locating && !position ? 0.55 : 1 }} />
      </button>
    </>
  );
}

function Status() {
  const error = useMap((s) => s.error);
  if (!error) return null;
  return (
    <div className="status-slip" role="status">
      <Icon name="noSignal" size={16} />
      Can’t reach the map server: {error}
    </div>
  );
}

export function App() {
  const mapEl = useRef<HTMLDivElement>(null);
  const wide = useWide();
  const stack = useApp((s) => s.stack);
  const prevDepth = useRef(stack.length);
  const back = stack.length < prevDepth.current;
  useEffect(() => {
    prevDepth.current = stack.length;
  }, [stack.length]);

  useEffect(() => {
    if (mapEl.current) void start(mapEl.current);
    // A shared DOC link opens that page.
    const doc = new URLSearchParams(location.search).get('doc');
    if (doc) useApp.getState().open({ page: 'doc', id: doc }, 'half');
  }, []);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && useApp.getState().stack.length > 1) useApp.getState().back();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  const key = `${stack.length}:${JSON.stringify(stack[stack.length - 1])}`;
  return (
    <div className={wide ? 'wide' : undefined}>
      <div ref={mapEl} className="map" role="application" aria-label="Map" />
      <TopBar />
      <div className="slips">
        <Status />
        <TopoNotice />
        <Hud />
      </div>
      <div className="zoom-buttons">
        <button className="island" onClick={() => zoomBy(1)} aria-label="Zoom in">
          <Icon name="plus" />
        </button>
        <button className="island" onClick={() => zoomBy(-1)} aria-label="Zoom out">
          <Icon name="minus" />
        </button>
      </div>
      <Sheet edge={<Edge />} pageKey={key}>
        <div key={key} className={`page${back ? ' back' : ''}`}>
          <PageBoundary>
            <Page />
          </PageBoundary>
        </div>
      </Sheet>
    </div>
  );
}
