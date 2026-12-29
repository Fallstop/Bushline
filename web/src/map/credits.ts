import { usePersonal } from '../custom/catalog';
import { provider } from '../custom/model';
// The credit line (shell/Credit.kt): the licensors of the sources drawn in
// view, basemap first, then DOC, then elevation; "© A, B, C and N more".

import { useEffect, useState } from 'react';
import * as api from '../lib/api';
import { useApp } from '../state/store';
import { offlineCredits } from './localTiles';
import { useMap, vectorDraws, visibleBounds } from './controller';

const cellIndex = new Map<string, Promise<{ cellZoom: number; cells: api.Cell[] } | null>>();

export function cellsOf(id: string, l: api.LayerJson) {
  const key = id + '/' + (l.bushline.cells?.sha256 ?? '');
  if (!cellIndex.has(key)) cellIndex.set(key, (api.cells(l) ?? Promise.resolve(null)).catch(() => {
    cellIndex.delete(key);
    return null;
  }));
  return cellIndex.get(key)!;
}

const tileLon = (x: number, z: number) => (x / 2 ** z) * 360 - 180;
const tileLat = (y: number, z: number) => (Math.atan(Math.sinh(Math.PI * (1 - (2 * y) / 2 ** z))) * 180) / Math.PI;

function shorten(name: string) {
  if (name === 'Toitū Te Whenua Land Information New Zealand' || name === 'Toitū Te Whenua LINZ') return 'LINZ';
  if (name === 'OpenStreetMap contributors') return 'OpenStreetMap';
  return name;
}

async function licensors(id: string, l: api.LayerJson, zoom: number): Promise<string[]> {
  if (l.bushline.kind === 'raster' && Math.round(zoom) < l.minzoom) return [];
  const b = visibleBounds();
  // The index of cells tells who is in view. OpenStreetMap's is 72 kB, and all of it says OpenStreetMap.
  const several = new Set(l.bushline.sources.flatMap((s) => s.licensors)).size > 1;
  const index = several && navigator.onLine ? await cellsOf(id, l) : undefined;
  if (!index && b) {
    const saved = offlineCredits(id,b);
    if (saved.length) return saved.map(shorten);
  }
  let sources = l.bushline.sources;
  // Cells name their sources at every zoom; the overview below cellZoom is made from them.
  if (index && b) {
    const z = index.cellZoom;
    const ids = new Set<string>();
    for (const c of index.cells) {
      const [w, e, n, s] = [tileLon(c.x, z), tileLon(c.x + 1, z), tileLat(c.y, z), tileLat(c.y + 1, z)];
      if (e >= b[0] && w <= b[2] && n >= b[1] && s <= b[3]) c.sourceIds.forEach((x) => ids.add(x));
    }
    sources = sources.filter((s) => ids.has(s.id));
  }
  return sources.flatMap((s) => s.licensors).map(shorten);
}

export function useCredits(): string {
  const basemap = useApp((s) => s.basemap);
  const overlays = useApp((s) => s.overlays);
  const layers = useMap((s) => s.layers);
  const datasets = useMap((s) => s.datasets);
  const personal = usePersonal(s => s.rows);
  const [text, setText] = useState('Map data');
  useEffect(() => {
    let live = true;
    let t: ReturnType<typeof setTimeout> | undefined;
    let latest = 0;
    // Recounted 250 ms after the view stops changing; moving the map re-renders nothing.
    const schedule = () => {
      clearTimeout(t);
      t = setTimeout(update, 250);
    };
    const update = async () => {
      const run = ++latest;
      const { zoom } = useMap.getState();
      const vector = basemap === 'topo' && vectorDraws();
      const base = basemap === 'osm' || (basemap === 'topo' && (!vector || useMap.getState().topoStatus?.tiles.unavailable)) ? ['osm'] : basemap === 'aerial' ? ['aerial', 'satellite', 'osm'] : basemap === 'scan' ? ['topo50', 'osm'] : [];
      // Vector Topo is drawn from LINZ's Topo50 vector data.
      const names: string[] = vector ? ['LINZ'] : [];
      for (const id of base) {
        const l = layers.get(id);
        if (l) names.push(...(await licensors(id, l, zoom)));
      }
      if (datasets.some((d) => d.id === 'doc') && (overlays.tracks || overlays.huts || overlays.campsites)) names.push('DOC');
      for (const layer of personal) if (layer.visible && layer.kind === 'tiles')
        names.push(layer.credit || provider(layer.url) || layer.name);
      const dem = layers.get('elevation');
      if (dem && overlays.hillshade && basemap !== 'aerial' && !vector) names.push(...(await licensors('elevation', dem, zoom)));
      const unique = [...new Set(names)];
      const line = unique.length === 0 ? 'Map data' : unique.length > 3 ? `© ${unique.slice(0, 3).join(', ')} and ${unique.length - 3} more` : `© ${unique.join(', ')}`;
      if (live && run === latest) setText(line);
    };
    schedule();
    const unsubscribe = useMap.subscribe((s, prev) => {
      if (s.zoom !== prev.zoom || s.centre !== prev.centre || s.topoStatus?.state !== prev.topoStatus?.state || !!s.topoStatus?.tiles.unavailable !== !!prev.topoStatus?.tiles.unavailable) schedule();
    });
    return () => {
      live = false;
      clearTimeout(t);
      unsubscribe();
    };
  }, [basemap, overlays, layers, datasets, personal]);
  return text;
}
