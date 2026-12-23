import { useEffect, useRef, useState } from 'react';
import { toNztm } from '../lib/geo';
import { runsTopo } from '../lib/simd';
import { getMap, retryTopo, useMap, vectorDraws, zoomVisibleTo } from '../map/controller';
import type { TopoStatus } from '../map/topoLayer';
import { useApp } from '../state/store';
import { Icon } from './icons';

/** Why vector Topo is not what the map shows, in words, or null when it is. */
export function useVectorProblem(): { kind: 'zoom' | 'outside' | 'failed' | 'unable' | 'partial' | 'reduced'; text: string; zoomTo?: number } | null {
  const basemap = useApp((s) => s.basemap);
  const status = useMap((s) => s.topoStatus);
  const error = useMap((s) => s.topoError);
  // Re-evaluated as the zoom changes, before the layer has reported.
  const coarse = useMap((s) => Math.round(Math.log2(s.mpp) * 4));
  void coarse;
  if (basemap !== 'topo') return null;
  if ((error || status?.state === 'failed') && !runsTopo()) return { kind:'unable', text:'This browser cannot draw Topo. Showing OpenStreetMap.' };
  if (error || status?.state === 'failed') return { kind:'failed', text:'Topo unavailable. Showing OpenStreetMap.' };
  if (status?.tiles.unavailable && (status.state === 'drawing' || status.state === 'loading')) {
    return { kind: 'partial', text: status.tiles.shown ? 'Part of this Topo map is missing.' : 'Topo tiles missing. Showing OpenStreetMap.' };
  }
  if (status?.tiles.reduced && (status.state === 'drawing' || status.state === 'loading')) {
    return {kind:'reduced', text:'Reduced Topo detail'};
  }
  if (status?.state === 'outside') return { kind: 'outside', text: 'No vector Topo here. Showing OpenStreetMap.' };
  if (!vectorDraws()) {
    const map = getMap();
    const dpr = window.devicePixelRatio || 1;
    const upp = status?.upp ?? useMap.getState().mpp / dpr;
    const widest = status?.widestUpp ?? 80;
    const zoomTo = map ? map.getZoom() + Math.log2(upp / widest) + 0.1 : undefined;
    return { kind: 'zoom', text: 'OpenStreetMap overview', zoomTo };
  }
  return null;
}

/** A slip under the top bar whenever vector Topo is chosen but something else is drawn. */
export function TopoNotice({ offline = false }: { offline?: boolean }) {
  const problem = useVectorProblem();
  const open = useApp((s) => s.open);
  if (offline) {
    const gap = problem?.kind === 'partial';
    const wider = () => {
      const z = getMap()?.getZoom() ?? 14;
      zoomVisibleTo(z >= 11.1 ? 10.7 : z >= 8.8 ? 8.3 : 5);
    };
    const detail = gap ? ' · Topo detail missing' : problem?.kind === 'reduced' ? ' · Reduced Topo detail'
      : problem?.kind === 'failed' || problem?.kind === 'unable' ? ' · Topo unavailable' : '';
    return <div className="status-slip quiet" role="status">
      <Icon name="noSignal" size={16} /><span>Offline{detail}</span>
      {gap ? <button className="slip-action" onClick={wider}>Wider map</button>
        : <button className="slip-action" onClick={() => open({page:'offline'},'half')}>Saved maps</button>}
    </div>;
  }
  if (!problem) return null;
  const retry = problem.kind === 'failed' || problem.kind === 'partial';
  const zoomIn = problem.zoomTo != null ? () => zoomVisibleTo(problem.zoomTo!) : undefined;
  return (
    <div className={`status-slip${retry ? '' : ' quiet'}`} role="status">
      <Icon name={retry ? 'noSignal' : 'info'} size={16} />
      <span>{problem.text}</span>
      {retry && <button className="slip-action" onClick={retryTopo}>Retry Topo</button>}
      {zoomIn && (
        <button className="slip-action" onClick={zoomIn}>
          Zoom to Topo
        </button>
      )}
    </div>
  );
}

/** Frame times: the page's own frame rate from rAF, and what the vector layer reports. */
export function Hud() {
  const hud = useApp((s) => s.hud);
  const setHud = useApp((s) => s.setHud);
  const basemap = useApp((s) => s.basemap);
  const status = useMap((s) => s.topoStatus);
  const zoom = useMap((s) => Math.round(s.zoom * 10) / 10);
  const [page, setPage] = useState<{ fps: number; p95: number; worst: number } | null>(null);
  const gaps = useRef<number[]>([]);
  useEffect(() => {
    if (!hud) return;
    let raf = 0, last = performance.now();
    const tick = (t: number) => {
      gaps.current.push(t - last);
      last = t;
      raf = requestAnimationFrame(tick);
    };
    raf = requestAnimationFrame(tick);
    const every = setInterval(() => {
      const g = gaps.current.splice(0).sort((a, b) => a - b);
      if (g.length === 0) return;
      const mean = g.reduce((a, b) => a + b, 0) / g.length;
      setPage({ fps: 1000 / mean, p95: g[Math.floor(g.length * 0.95)], worst: g[g.length - 1] });
    }, 1000);
    return () => {
      cancelAnimationFrame(raf);
      clearInterval(every);
    };
  }, [hud]);
  if (!hud) return null;
  const st = status as (TopoStatus & HudExtra) | null;
  const f = st?.frame, net = st?.net, area = st?.area;
  const lines = [
    basemap !== 'topo' ? `topo   off (${basemap})` : `topo   ${st?.pack ? `${st.pack} · ` : ''}${st?.state ?? 'not started'}${st?.reason ? `: ${st.reason}` : ''}`,
    area
      ? `area   view ${km2(area.viewKm2)} · shown ${km2(area.shownKm2)} · held ${km2(area.loadedKm2)}`
      : `area   view ${km2(viewArea())}`,
    area ? `       level ${area.level} · ${area.tileKm} km tiles · ${area.gpuMB.toFixed(0)} MB on GPU` : null,
    net
      ? `net    ${net.tiles} tiles · ${bytes(net.bytes)}${net.cachedTiles ? ` (${net.cachedTiles} cached)` : ''} · avg ${bytes(net.tiles ? net.bytes / net.tiles : 0)}`
      : null,
    net ? `       last ${bytes(net.lastBytes)} · ${net.inflight} in flight` : null,
    st ? `tiles  ${st.tiles.shown} shown · ${st.tiles.loading} loading · ${st.tiles.failed} failed` : null,
    f ? `frame  ${f.cpuMs.toFixed(1)} ms cpu · ${f.uploadMs.toFixed(1)} ms upload` : null,
    page ? `page   ${page.fps.toFixed(0)} fps · p95 ${page.p95.toFixed(1)} ms · worst ${page.worst.toFixed(0)} ms` : null,
    st?.upp != null ? `scale  ${st.upp.toFixed(1)} m/px (vector to ${st.widestUpp?.toFixed(0) ?? '–'}) · z${zoom}` : `zoom   ${zoom}`,
    st?.backend ? `gpu    ${st.backend.replace(/^Gl on ANGLE \((.*)\)$/, '$1').slice(0, 48)}` : null,
  ].filter(Boolean);
  return (
    <button className="hud" onClick={() => setHud(false)} title="Hide (About → Show frame times brings it back)">
      {lines.join('\n')}
    </button>
  );
}

/** Download and area figures the vector layer reports (see `TopoStatus`). */
interface HudExtra {
  net?: { tiles: number; bytes: number; lastBytes: number; inflight: number; cachedTiles?: number };
  area?: { level: number; tileKm: number; shownKm2: number; loadedKm2: number; gpuMB: number; viewKm2: number };
}

/** Ground area of the map view, from its corners in NZTM. */
function viewArea(): number {
  const b = getMap()?.getBounds();
  if (!b) return 0;
  const [w, s, e, n] = [b.getWest(), b.getSouth(), b.getEast(), b.getNorth()];
  const c = [toNztm([w, n]), toNztm([e, n]), toNztm([e, s]), toNztm([w, s])];
  let a = 0;
  for (let i = 0; i < 4; i++) a += c[i][0] * c[(i + 1) % 4][1] - c[(i + 1) % 4][0] * c[i][1];
  return Math.abs(a) / 2 / 1e6;
}

const bytes = (b: number) => (b >= 1e6 ? `${(b / 1e6).toFixed(1)} MB` : `${Math.round(b / 1e3)} kB`);
const km2 = (a: number) => `${a >= 1000 ? Math.round(a).toLocaleString('en-NZ') : a.toFixed(a >= 10 ? 0 : 1)} km²`;
