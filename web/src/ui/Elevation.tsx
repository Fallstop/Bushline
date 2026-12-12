import { readableTerrain } from '../offline/elevation';
import { useEffect, useMemo, useRef, useState } from 'react';
import { Marker } from 'maplibre-gl';
import type { LngLat } from '../lib/geo';
import { useMap, getMap, revealProfilePoint } from '../map/controller';
import { cellsOf } from '../map/credits';
import type { LayerJson } from '../lib/api';
import { lengthText, type Leg } from '../planner/model';
import { parts, recorded, surveyOf, totals, walkingTime, type Profile } from '../planner/terrain';
import { Switch } from './common';
import { Icon } from './icons';

type Result = { profile: Profile; missing: number; tiles: string[] };

function TerrainSources({ tiles, layer }: { tiles: string[]; layer: LayerJson }) {
  const [ids, setIds] = useState<Set<string>>();
  useEffect(() => {
    let live = true;
    void cellsOf('elevation', layer).then((index) => {
      if (!index || !live) return;
      const shift = layer.maxzoom - index.cellZoom;
      const keys = new Set(tiles.map((tile) => {
        const [x,y] = tile.split('/').map(Number);
        return (x >> shift) + '/' + (y >> shift);
      }));
      setIds(new Set(index.cells.filter((c) => keys.has(c.x + '/' + c.y)).flatMap(c => c.sourceIds)));
    });
    return () => { live = false; };
  }, [layer,tiles]);
  const sources = layer.bushline.sources.filter((s) => ids?.has(s.id));
  return <>
    <p>Map positions are treated as NZGD2000 without a datum shift. Heights are approximate.</p>
    {sources.length ? sources.map((s) => <p key={s.id}>{s.title} · {s.licensors.join(', ')} · <a href={s.licenceUrl}>{s.licence}</a></p>) : <p>{layer.attribution}</p>}
  </>;
}

function Chart({ p, walk, layer, tiles }: { p: Profile; walk: boolean; layer?: LayerJson; tiles?: string[] }) {
  const canvas = useRef<HTMLCanvasElement>(null);
  const pin = useRef<Marker | undefined>(undefined);
  const [pick, setPick] = useState<number>();
  const stats = useMemo(() => totals(p), [p]);
  const timed = useMemo(() => walk && stats.complete && p.start.indexOf(1,1) < 0, [p, stats, walk]);
  const { length, low, high, covered, complete, ascent, descent, verified } = stats;
  const evidence = useMemo(() => {
    if (!layer || !tiles) return <p>Heights come from the GPX file. Empty samples and track breaks are kept separate.</p>;
    const note = !p.verified ? 'Survey information unavailable.' :
      verified === covered ? 'Heights above sea level (NZVD2016).' :
      verified === 0 ? 'The surveys don’t confirm a common height datum.' :
      `${lengthText(verified)} of ${lengthText(covered)} uses NZVD2016. Other heights have an unconfirmed datum.`;
    return <><p>{note}</p><TerrainSources layer={layer} tiles={tiles} /></>;
  }, [p, layer, verified, covered, tiles]);
  const gap = Math.max(10, high-low);
  useEffect(() => {
    const c = canvas.current;
    if (!c || !length || !covered) return;
    const ctx = c.getContext('2d');
    if (!ctx) return;
    function draw(g: CanvasRenderingContext2D, el: HTMLCanvasElement) {
      const w = el.clientWidth, h = el.clientHeight;
      if (!w || !h) return;
      const ratio = Math.min(3,window.devicePixelRatio || 1);
      el.width = Math.round(w*ratio); el.height = Math.round(h*ratio);
      g.scale(ratio,ratio);
      g.strokeStyle = '#e6e2de';
      for (const y of [6,h/2,h-6]) { g.beginPath(); g.moveTo(0,y); g.lineTo(w,y); g.stroke(); }
      g.strokeStyle = '#70299c'; g.lineJoin = 'round'; g.lineWidth = 1.8;
      g.fillStyle = '#70299c20';
      let start = -1, last = 0;
      const finish = () => {
        if (start >= 0 && last > start) {
          g.stroke();
          g.lineTo(last,h); g.lineTo(start,h); g.closePath(); g.fill();
        }
        start = -1;
      };
      for (let i = 0; i < p.height.length; i++) {
        const height = p.height[i];
        if (p.start[i] || !Number.isFinite(height)) finish();
        if (!Number.isFinite(height)) continue;
        const x = w*p.metres[i]/length, y = h-6-(height-low)*(h-12)/gap;
        if (start < 0) { g.beginPath(); g.moveTo(x,y); start = x; }
        else g.lineTo(x,y);
        last = x;
      }
      finish();
    }
    draw(ctx,c);
    const observer = new ResizeObserver(() => draw(ctx,c));
    observer.observe(c);
    return () => observer.disconnect();
  }, [p, length, low, covered, gap]);
  useEffect(() => {
    const map = getMap();
    if (pick == null || !map) { pin.current?.remove(); pin.current = undefined; return; }
    const at: LngLat = [p.longitude[pick],p.latitude[pick]];
    if (!pin.current) {
      const element = document.createElement('div');
      element.className = 'height-pin';
      pin.current = new Marker({ element }).setLngLat(at).addTo(map);
    } else pin.current.setLngLat(at);
    return revealProfilePoint(at);
  }, [pick,p]);
  useEffect(() => () => { pin.current?.remove(); }, []);
  if (!covered) return <p className="note">No elevation samples cover this section.</p>;
  const value = pick == null ? '' : lengthText(p.metres[pick]) + ' · ' + (Number.isFinite(p.height[pick]) ? Math.round(p.height[pick]) + ' m elevation' : 'No height');
  return <>
    <div className="profile-values">
      <div><span>Ascent</span>↑ {Math.round(ascent)} m</div>
      <div><span>Descent</span>↓ {Math.round(descent)} m</div>
      {timed && <div><span>Est. walk</span>≈ {walkingTime(stats)}</div>}
    </div>
    <div className="height-label">{pick == null ? `${Math.round(low)} – ${Math.round(high)} m` : value}</div>
    <div className="height-chart">
      <canvas ref={canvas} aria-hidden />
      {pick != null && <i style={{ left: `${100*p.metres[pick]/length}%` }} />}
      <input type="range" aria-label="Explore elevation along route" aria-valuetext={value || 'Start of route'} min={0} max={Math.ceil(length)} value={pick == null ? 0 : Math.round(p.metres[pick])}
        onChange={(e) => {
          const d = e.target.valueAsNumber;
          let l = 0, r = p.metres.length-1;
          while (l < r) { const mid = (l+r) >> 1; if (p.metres[mid] < d) l = mid+1; else r = mid; }
          setPick(l);
        }}
        onKeyDown={(e) => {
          if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') {
            e.preventDefault();
            setPick(Math.min(p.metres.length-1, Math.max(0,(pick ?? 0)+(e.key === 'ArrowRight' ? 1 : -1))));
          }
        }} onBlur={() => setPick(undefined)} />
    </div>
    <div className="height-axis"><span>0 m</span><span>{lengthText(length)}</span></div>
    {!complete && <p className="note">Heights cover {lengthText(covered)} of {lengthText(length)}. Totals exclude the gaps.</p>}
    <details className="profile-info">
      <summary>{layer ? 'Terrain data' : 'GPX heights'}{timed ? ' and time estimate' : ''}</summary>
      {evidence}
      <p>Climbs and descents count changes over 4 m.</p>
      {timed && <p>Allow 4 km/h on level ground and an hour per 300 m up or 500 m down. Add half the shorter time to the longer. The estimate excludes stops, terrain difficulty and conditions.</p>}
    </details>
  </>;
}

/** No DEM or profile worker on the browse path. Opening a profile opts into sampling. */
export function Elevation({ legs, lines, walk = true }: { legs?: Leg[]; lines?: LngLat[][]; walk?: boolean }) {
  const layer = useMap((s) => s.layers.get('elevation'));
  const [request, setRequest] = useState(0);
  const [terrain, setTerrain] = useState(false);
  const [result, setResult] = useState<Result>();
  const [message, setMessage] = useState('');
  const [error, setError] = useState('');
  const original = useMemo(() => request && legs ? recorded(legs) : undefined, [request, legs]);
  const useFile = !!original && !terrain;
  useEffect(() => {
    setError(''); setResult(undefined); setMessage('');
    if (!request || useFile) return;
    if (!layer || !readableTerrain(layer)) {
      setError('Terrain data isn’t available for this map release.');
      return;
    }
    let worker: Worker;
    try { worker = new Worker(new URL('../planner/terrain.worker.ts', import.meta.url), { type: 'module' }); }
    catch { setError('Couldn’t start the terrain reader.'); return; }
    let live = true;
    const finish = () => { live = false; worker.terminate(); };
    worker.onmessage = ({ data }) => {
      if (!live) return;
      if (data.done) { setMessage(`Reading terrain · ${data.done} of ${data.total}`); return; }
      if (data.error) setError(data.error);
      else setResult(data);
      finish();
    };
    worker.onerror = worker.onmessageerror = () => { if (live) setError('Couldn’t read the terrain data.'); finish(); };
    void cellsOf('elevation', layer).then(index => {
      if (!live) return;
      const survey = index ? surveyOf(index, layer.bushline.sources) : undefined;
      worker.postMessage({ lines: lines ?? parts(legs!), zoom: layer.maxzoom,
        size: layer.bushline.tileSize, url: layer.tiles[0], survey });
    }).catch(() => {
      if (live) setError('Couldn’t read the elevation survey.');
      finish();
    });
    return finish;
  }, [request, layer, legs, lines, useFile]);
  return <section className="elevation">
    <button className="elevation-open" aria-expanded={!!request} onClick={() => setRequest(request ? 0 : 1)}>
      <span>{request ? 'Elevation' : 'Show elevation'}</span>
      <Icon name="chevron" size={17} style={{ transform: request ? 'none' : 'rotate(180deg)' }} />
    </button>
    {request > 0 && <>
      {original && readableTerrain(layer) && <Switch label="Use terrain heights" detail={terrain ? 'Map survey' : 'GPX file'}
        on={terrain} onChange={() => setTerrain(!terrain)} />}
      {useFile ? <Chart key="file" p={original} walk={walk} /> : result ? <Chart key="map" p={result.profile} layer={layer} tiles={result.tiles} walk={walk} /> :
        !error && <p className="t-small loading-dots" role="status">{message || 'Reading terrain'}</p>}
      {!useFile && (error || !!result?.missing) && <p className="note warn" role="alert">{error || 'Some terrain tiles couldn’t load.'} <button onClick={() => setRequest(request+1)}>Retry</button></p>}
    </>}
  </section>;
}
