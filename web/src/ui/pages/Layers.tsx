import { useMemo } from 'react';
import { useMap } from '../../map/controller';
import { useApp, type Basemap } from '../../state/store';
import { PageHeader, Section, Switch } from '../common';

const BASEMAPS: { id: Basemap; label: string; badge?: string }[] = [
  { id: 'topo', label: 'Topo', badge: 'Vector' },
  { id: 'scan', label: 'Topo50' },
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

export function Layers() {
  const { basemap, setBasemap, overlays, toggle } = useApp();
  const layers = useMap((s) => s.layers);
  const topoError = useMap((s) => s.topoError);
  const topoFrom = layers.get('topo50')?.minzoom ?? 8;
  // Only what the page shows, so moving the map re-renders it only when that changes.
  const zoomStep = useMap((s) => Math.round(s.zoom));
  const near = useMap((s) => `${s.centre[0].toFixed(2)},${s.centre[1].toFixed(2)}`);
  const closeIn = useMap((s) => s.zoom >= 10.5);
  const belowScan = useMap((s) => s.zoom < topoFrom);
  const inPack = useMap((s) => !!s.topo && s.centre[0] >= s.topo.extent[0] && s.centre[0] <= s.topo.extent[2] && s.centre[1] >= s.topo.extent[1] && s.centre[1] <= s.topo.extent[3]);
  const previews = useMemo(() => {
    const { centre, zoom } = useMap.getState();
    const z = Math.max(8, Math.min(13, Math.round(zoom) - 2));
    const topoTile = tileUrl(layers.get('topo50')?.tiles[0], centre, Math.max(8, Math.min(13, z)));
    const aerial = tileUrl(layers.get('aerial')?.tiles[0], centre, Math.max(layers.get('aerial')?.minzoom ?? 0, z)) ?? tileUrl(layers.get('satellite')?.tiles[0], centre, Math.min(z, layers.get('satellite')?.maxzoom ?? z));
    return { topo: topoTile && `url(${topoTile})`, scan: topoTile && `url(${topoTile})`, osm: OSM_SWATCH, aerial: aerial && `url(${aerial})` } as { [b in Basemap]?: string };
    // Previews follow the view, but only once it settles at a new tile.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [layers, zoomStep, near]);

  const note = {
    topo: topoError
      ? `The vector Topo could not start here (${topoError}); the scanned Topo50 shows instead.`
      : !closeIn
        ? 'LINZ Topo50, drawn from the vector data as you zoom in; the scanned sheets show until then.'
        : inPack
          ? 'LINZ Topo50, drawn live from the vector data: sharp at any zoom, and the same map as the printed sheets.'
          : 'The vector Topo does not cover this spot yet, so the scanned Topo50 sheets show instead.',
    scan: belowScan ? 'LINZ Topo50 maps start as you zoom in; OpenStreetMap shows until then.' : 'LINZ Topo50, the 1:50,000 maps of New Zealand, as scanned sheets.',
    osm: 'OpenStreetMap: roads, paths, buildings and place names, drawn by Bushline.',
    aerial: 'Aerial photos where Bushline has them; satellite images show elsewhere and as you zoom out.',
  }[basemap];

  return (
    <div>
      <div data-peek>
        <PageHeader title="Map layers" back={false} />
      </div>
      <div className="basemaps" role="radiogroup" aria-label="Basemap">
        {BASEMAPS.map((b) => (
          <button key={b.id} className="basemap" role="radio" aria-checked={basemap === b.id} aria-pressed={basemap === b.id} onClick={() => setBasemap(b.id)}>
            <span className="preview" style={{ backgroundImage: previews[b.id] }}>
              {b.badge && <span className="badge">{b.badge}</span>}
            </span>
            {b.label}
          </button>
        ))}
      </div>
      <p className="t-small" style={{ margin: '8px 0 0' }}>{note}</p>
      <Section title="On the map">
        <Switch label="DOC tracks" on={overlays.tracks} onChange={() => toggle('tracks')} />
        <Switch label="Huts" on={overlays.huts} onChange={() => toggle('huts')} />
        <Switch label="Campsites" on={overlays.campsites} onChange={() => toggle('campsites')} />
        <Switch
          label="Hill shading"
          detail={basemap === 'aerial' ? 'Not drawn over aerial photos, which have their own light and shade' : basemap === 'topo' ? 'Shading that shows the shape of the land; the vector Topo carries LINZ’s own' : 'Shading that shows the shape of the land'}
          on={overlays.hillshade}
          onChange={() => toggle('hillshade')}
        />
      </Section>
    </div>
  );
}
