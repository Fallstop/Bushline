import { loadWalk } from './recording/store';
import { Recording, WalkNotice } from './ui/pages/Recording';
import { lazy, Suspense, useEffect, useRef, useState } from 'react';
import { frame, locate, openMapLink, retryMap, start, useMap, zoomBy } from './map/controller';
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
import { Library, Saved, SavePlace, ImportPage } from './ui/pages/Library';
import { DownloadNotice, Keep, Offline } from './ui/pages/Offline';
import { Plan } from './ui/pages/Plan';
import { Follow } from './ui/pages/Follow';
import { loadIndex } from './planner/library';
import { editPlan, retryLegs } from './planner/plan';
import { goBack, observeTrips } from './planner/navigation';
import { readFiles } from './planner/transfer';
import { PageBoundary } from './ui/PageBoundary';
import { loadLayers } from './custom/catalog';

const MapKey = lazy(() => import('./ui/pages/MapKey'));
const ExportGpx = lazy(() => import('./ui/pages/ExportGpx'));
const Draw = lazy(() => import('./ui/pages/Draw'));
const Personal = lazy(() => import('./ui/pages/Personal'));

function Page() {
  const page = useApp(currentPage);
  switch (page.page) {
    case 'key':
      return <Suspense fallback={<p className="loading-dots">Opening map key</p>}><MapKey /></Suspense>;
    case 'layers':
      return <Layers />;
    case 'personal':
    case 'align':
      return <Suspense fallback={<p className="loading-dots">Opening layers</p>}><Personal page={page} /></Suspense>;
    case 'about':
      return <About />;
    case 'doc':
      // Keyed: another hut or walk is a new page, not this one's state carried over.
      return page.id.startsWith('doc-walk:') ? <Walk key={page.id} id={page.id} /> : <Doc key={page.id} id={page.id} />;
    case 'draw':
      return <Suspense fallback={<p className="loading-dots">Opening drawing tools</p>}><Draw draft={page.draft} /></Suspense>;
    case 'offline':
      return <Offline />;
    case 'keep':
      return <Keep target={page} />;
    case 'record':
      return <Recording />;
    case 'plan':
      return <Plan />;
    case 'choose':
      return <Home picking to={page.to} />;
    case 'export':
      return <Suspense fallback={<p className="loading-dots">Opening export</p>}><ExportGpx /></Suspense>;
    case 'library':
      return <Library />;
    case 'saved':
      return <Saved id={page.id} />;
    case 'follow':
      return <Follow id={page.id} />;
    case 'save-place':
      return <SavePlace point={page.point} />;
    case 'import':
      return <ImportPage />;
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
  const following = useMap((s) => s.following);
  const label = following ? 'Stop showing my location' : position ? 'Re-centre on my location' : 'Show my location';
  const open = useApp((s) => s.open);
  return (
    <>
      <button className="credit" onClick={() => open({ page: 'about' }, 'full')} title="About Bushline and its map data">
        {credits}
      </button>
      <button className={`island fix${following ? ' centred' : ''}`} onClick={locate} aria-pressed={following} aria-label={label} title={label}>
        <Icon name="locate" style={{ opacity: locating && !position ? 0.55 : 1 }} />
      </button>
    </>
  );
}

function Connection() {
  const [offline, setOffline] = useState(!navigator.onLine);
  const active = useApp(currentPage).page;
  useEffect(() => {
    const on = () => setOffline(!navigator.onLine);
    window.addEventListener('online', on);
    window.addEventListener('offline', on);
    return () => { window.removeEventListener('online', on); window.removeEventListener('offline', on); };
  }, []);
  if (!offline) return <AreaNotice />;
  if (active === 'offline' || active === 'keep' || active === 'draw') return null;
  return <TopoNotice offline />;
}

function AreaNotice() {
  const outside = useMap((s) => s.centre[0] < 163 || s.centre[1] < -49 || s.centre[1] > -32);
  if (!outside) return <TopoNotice />;
  return <div className="status-slip quiet" role="status">
    <Icon name="info" size={16} /> Outside New Zealand map coverage
    <button className="slip-action" onClick={() => {
      useApp.getState().setDetent('peek');
      frame([166.4,-47.3,178.6,-34.4]);
    }}>Show NZ</button>
  </div>;
}

function Status() {
  const error = useMap((s) => s.error);
  const problem = useMap((s) => s.locationError);
  if (error) return <div className="status-slip" role="alert">
    <Icon name="noSignal" size={16} /> Can’t load the map. Your Library is still available.
    <button className="slip-action" onClick={retryMap}>Retry</button>
  </div>;
  if (problem) return <div className="status-slip" role="status">
    <Icon name="locate" size={16} /> {problem}
    <button className="slip-action" onClick={() => useMap.setState({ locationError: null })}>Dismiss</button>
  </div>;
  return null;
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
    openMapLink();
    window.addEventListener('hashchange', openMapLink);
    if (mapEl.current) void start(mapEl.current);
    void loadIndex();
    void loadLayers();
    void loadWalk();
    window.addEventListener('focus', loadIndex);
    window.addEventListener('focus', loadLayers);
    const off = observeTrips();
    window.addEventListener('online', retryLegs);
    return () => {
      window.removeEventListener('hashchange', openMapLink);
      off();
      window.removeEventListener('focus', loadIndex);
      window.removeEventListener('focus', loadLayers);
      window.removeEventListener('online', retryLegs);
    };
  }, []);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.defaultPrevented || e.isComposing) return;
      if (e.key === 'Escape') { goBack(); return; }
      if (currentPage(useApp.getState()).page !== 'plan' || /^(INPUT|TEXTAREA)$/.test(document.activeElement?.tagName ?? '')) return;
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'z') {
        e.preventDefault();
        editPlan({ op: e.shiftKey ? 'redo' : 'undo' });
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  const current = stack[stack.length - 1];
  const key = current.page === 'draw' ? `${stack.length}:draw` : current.page === 'keep'
    ? `${stack.length}:keep:${current.id ?? current.bounds.join(',')}`
    : `${stack.length}:${JSON.stringify(current)}`;
  return (
    <div className={wide ? 'wide' : undefined}
      onDragOver={(e) => { if (e.dataTransfer.types.includes('Files')) e.preventDefault(); }}
      onDrop={(e) => {
        if (!e.dataTransfer.files.length) return;
        e.preventDefault();
        readFiles(e.dataTransfer.files);
      }}>
      <div ref={mapEl} className="map" role="application" aria-label="Map" />
      <TopBar />
      <div className="slips">
        <Status />
        <WalkNotice />
        <DownloadNotice />
        <Connection />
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
