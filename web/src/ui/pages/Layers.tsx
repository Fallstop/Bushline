import { PersonalLink } from '../PersonalLink';
import { OfflineLink } from './Offline';
import { useEffect, useState } from 'react';
import { savedPhoto } from '../../map/localTiles';
import { useMap } from '../../map/controller';
import { useApp, type Basemap } from '../../state/store';
import { Action, PageHeader, Section, Switch } from '../common';
import { useVectorProblem } from '../TopoState';

const BASEMAPS: { id: Basemap; label: string; badge?: string }[] = [
  { id: 'topo', label: 'Topo', badge: 'Vector' },
  { id: 'scan', label: 'Topo50', badge: 'Scan' },
  { id: 'osm', label: 'OSM' },
  { id: 'aerial', label: 'Aerial' },
];

/** The tile at `zoom` under the centre, as a preview of a raster layer here. */
function tileUrl(template: string | undefined, [lon, lat]: [number, number], zoom: number) {
  if (!template) return undefined;
  const n = 2 ** zoom;
  const x = Math.floor(((lon + 180) / 360) * n);
  const y = Math.floor(((1 - Math.log(Math.tan(Math.PI / 4 + (lat * Math.PI) / 360)) / Math.PI) / 2) * n);
  return template.replace('{z}', String(zoom)).replace('{x}', String(x)).replace('{y}', String(y));
}

/** OpenStreetMap as drawn here: earth, wood, water, a road and a path, in the style's colours. */
const OSM_SWATCH = `url("data:image/svg+xml,${encodeURIComponent(
  '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 112 72"><rect width="112" height="72" fill="#f1f3ee"/><path d="M0 44c20-6 34 4 52-2s30-16 60-10v40H0z" fill="#cfe0c2"/><path d="M70 0c-4 14 8 22 4 36s-18 20-16 36h-8c-2-18 12-24 15-36S58 12 62 0z" fill="#a9cfe1"/><path d="M0 22c30 4 60-6 112 6" stroke="#b9c3bf" stroke-width="6" fill="none"/><path d="M0 22c30 4 60-6 112 6" stroke="#f2c98a" stroke-width="3.5" fill="none"/><path d="M14 72c6-14 16-20 30-26" stroke="#7a5a46" stroke-width="1.4" stroke-dasharray="3 2" fill="none"/></svg>',
)}")`;

// Topo has a vector swatch like the Android card. Only the scan and photo
// cards use network tiles, and both have a local illustration under the image.
const swatch = (body: string) => `url("data:image/svg+xml,${encodeURIComponent(
  '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 112 72">' + body + '</svg>')}")`;
const TOPO = swatch('<path fill="white" d="M0 0h112v72H0z"/><path fill="#e1ebc3" d="M0 32Q37 21 53 54L72 72H0Z"/>' +
  '<g fill="none" stroke="#f19100" stroke-width=".8"><path d="M64 26q4-12 12-8 14 6-1 12t-11-4Zm-10 1Q62 1 75 9t15 20Q81 43 68 40T54 27Zm-9 3Q53-6 80 2t17 33Q87 52 68 50 38 50 45 30ZM41 0Q21 46 51 55t61-24"/><path stroke-width="1.4" d="M30 0Q8 47 48 65t64-21"/></g>' +
  '<path stroke="#26201b" stroke-dasharray="3 2" d="M0 69C42 47 45 19 112 4" fill="none"/>');
const SATELLITE = swatch('<rect width="112" height="72" fill="#507a6c"/><path fill="#315653" d="M-5 17Q55-7 70 29T124 68V78H-5Z"/>' +
  '<path fill="none" stroke="#b4c8c1" stroke-width="1.8" d="M0 56Q73 46 55 30T89 0"/>');
const swatches = { topo:TOPO, scan:TOPO, aerial:SATELLITE, osm:OSM_SWATCH };

function cameraTiles() {
  const { zoom, centre, layers } = useMap.getState();
  const z = Math.max(8, Math.min(13, Math.round(zoom) - 2));
  function tile(layer: string) {
    const source = layers.get(layer);
    return source && tileUrl(source.tiles[0],centre,Math.max(source.minzoom, Math.min(z,source.maxzoom)));
  }
  return { scan:tile('topo50'), aerial:tile('aerial'), satellite:tile('satellite'), online:navigator.onLine };
}

function usePreviews() {
  const [tiles, setTiles] = useState(cameraTiles);
  const [photo,setPhoto] = useState<string>();
  useEffect(() => {
    let timer: number | undefined;
    const update = () => setTiles(cameraTiles());
    const unsubscribe = useMap.subscribe((now,before) => {
      if (now.centre === before.centre && now.zoom === before.zoom && now.layers === before.layers) return;
      clearTimeout(timer);
      timer = window.setTimeout(update,160);
    });
    window.addEventListener('online',update);
    window.addEventListener('offline',update);
    return () => {
      clearTimeout(timer);
      unsubscribe();
      window.removeEventListener('online',update);
      window.removeEventListener('offline',update);
    };
  },[]);
  const { aerial, satellite, scan, online } = tiles;
  useEffect(() => {
    let active = true, object: string | undefined;
    async function load() {
      let live: string | undefined;
      for (const url of [aerial,satellite]) {
        if (!url) continue;
        const saved = await savedPhoto(url).catch(() => undefined);
        if (!active) return;
        if (saved) {
          object = URL.createObjectURL(saved);
          setPhoto(object);
          return;
        }
        if (saved !== null && online) live ??= url;
      }
      setPhoto(live);
    }
    void load();
    return () => { active = false; if (object) URL.revokeObjectURL(object); };
  },[aerial,satellite,online]);
  return { online, images:{ topo:undefined, scan:online ? scan : undefined, aerial:photo, osm:undefined } };
}

export function Layers() {
  const { basemap, setBasemap, overlays, toggle } = useApp();
  const layers = useMap((s) => s.layers);
  const problem = useVectorProblem();
  const topoFrom = layers.get('topo50')?.minzoom ?? 8;
  const belowScan = useMap((s) => s.zoom < topoFrom);
  const {online, images} = usePreviews();

  const note = {
    topo: problem?.text ?? 'LINZ Topo50, drawn live in your browser from the vector data: sharp at any zoom, and the same map as the printed sheets.',
    scan: !online ? 'Scanned sheets need a connection. Choose Topo for your saved vector maps.' : belowScan ? 'LINZ Topo50 maps start as you zoom in; OpenStreetMap shows until then.' : 'LINZ Topo50, the 1:50,000 maps of New Zealand, as scanned sheets.',
    osm: 'OpenStreetMap: roads, paths, buildings and place names, drawn by Bushline.',
    aerial: 'Aerial photos where Bushline has them; satellite images show elsewhere and as you zoom out.',
  }[basemap];

  return (
    <div>
      <div data-peek>
        <PageHeader title="Map layers" back={false} action={
          <Action icon="map" onClick={() => useApp.getState().open({ page:'key' })}>Map key</Action>
        } />
      </div>
      <div className="basemaps" role="radiogroup" aria-label="Basemap">
        {BASEMAPS.map((b) => (
          <button key={b.id} className="basemap" role="radio" aria-checked={basemap === b.id} aria-pressed={basemap === b.id} onClick={() => setBasemap(b.id)}>
            <span className="preview" style={{ backgroundImage: swatches[b.id] }}>
              {images[b.id] && <img key={images[b.id]} src={images[b.id]} alt="" decoding="async" onError={e => { e.currentTarget.hidden = true; }} />}
              {b.badge && <span className="badge">{b.id === 'scan' && !online ? 'Online only' : b.badge}</span>}
            </span>
            {b.label}
          </button>
        ))}
      </div>
      <p className="t-small" style={{ margin: '8px 0 0' }}>{note}</p>
      <OfflineLink />
      <Section title="On the map">
        <Switch label="DOC tracks" on={overlays.tracks} onChange={() => toggle('tracks')} />
        <Switch label="Huts" on={overlays.huts} onChange={() => toggle('huts')} />
        <Switch label="Campsites" on={overlays.campsites} onChange={() => toggle('campsites')} />
        <Switch
          label="Hill shading"
          detail={basemap === 'aerial' ? 'Not drawn over aerial photos, which have their own light and shade' : basemap === 'topo' ? 'Vector Topo carries LINZ’s own relief shading; this adds shading only where OpenStreetMap shows' : 'Shading that shows the shape of the land'}
          on={overlays.hillshade}
          onChange={() => toggle('hillshade')}
        />
      </Section>
      <PersonalLink controls />
    </div>
  );
}
