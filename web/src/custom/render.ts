import { addProtocol, Marker, type ImageSource, type Map as MlMap } from 'maplibre-gl';
import type { LngLat } from '../lib/geo';
import { keyboardMoves } from '../map/handle';
import { useApp } from '../state/store';
import { loadSheet, problem, updateSheet, usePersonal } from './catalog';
import { bounds, corners, issue, tileURL, validCorners, type Layer, type Quad, type Sheet, type Tiles } from './model';

const scheme = 'bushline-xyz', prefix = 'personal-';
const services = new Map<string, Tiles>();
let registered = false;

function register() {
  if (registered) return;
  registered = true;
  addProtocol(scheme, async (params, controller) => {
    const [id,z,x,y] = params.url.slice(scheme.length+3).split('/');
    const service = services.get(id);
    if (!service || controller.signal.aborted) throw new DOMException('Cancelled','AbortError');
    try {
      const response = await fetch(tileURL(service.url,+z,+x,+y), {
        signal:controller.signal, credentials:'omit', referrerPolicy:'no-referrer',
      });
      if (response.status === 204 || response.status === 404) return {data:await blank()};
      if (!response.ok) throw new Error('Tile unavailable');
      const blob = await response.blob();
      if (!blob.size || blob.size > 8_000_000 || !/^image\/(png|jpeg|avif|webp)$/i.test(blob.type)) throw new Error('Unknown image');
      const data = await createImageBitmap(blob);
      if (services.get(id) === service) problem(id);
      return { data };
    } catch (e) {
      if (controller.signal.aborted) throw e;
      if (services.get(id) === service) problem(id, 'Tiles couldn’t load. Check the connection, URL and provider’s browser access.');
      return { data:await blank() };
    }
  });
}

const blank = () => createImageBitmap(new ImageData(1,1));

/** Image clips are edited in screen space but stored in the original geographic
 * coordinates. Reject a drag which folds the map across its opposite side. */
function handles(map: MlMap, sheet: Sheet) {
  return corners.map((name,index) => {
    const el = document.createElement('button');
    el.className = 'image-pin';
    el.textContent = String(index + 1);
    el.title = name + ' · drag or use the arrow keys';
    el.setAttribute('aria-label', 'Move ' + name.toLowerCase() + ' corner');
    const marker = new Marker({element:el, draggable:true, subpixelPositioning:true})
      .setLngLat(sheet.corners[index]).addTo(map);
    const move = (position: LngLat) => {
      const draft = usePersonal.getState().draft;
      if (!draft || draft.layer.id !== sheet.id) return;
      const next = draft.layer.corners.slice() as Quad;
      next[index] = position;
      if (validCorners(next)) {
        marker.setLngLat(position);
        updateSheet({ corners:next });
      } else marker.setLngLat(draft.layer.corners[index]);
    };
    marker.on('drag', () => move(marker.getLngLat().wrap().toArray() as LngLat));
    keyboardMoves(map,marker,move);
    return marker;
  });
}

interface Active {
  layer: Layer;
  loaded?: string;
  failed?: boolean;
}
function visible(map: MlMap, layer: Layer) {
  if (layer.kind === 'tiles') return true;
  const [w,s,e,n] = bounds(layer.corners);
  const view = map.getBounds();
  return view.getWest() <= e && view.getEast() >= w && view.getSouth() <= n && view.getNorth() >= s;
}

export function mountLayers(map: MlMap) {
  register();
  const active = new Map<string, Active>();
  let editing: string | undefined;
  let pins: Marker[] = [];
  const remove = (id: string) => {
    const key = prefix+id;
    const entry = active.get(id);
    active.delete(id);
    services.delete(id);
    if (map.getLayer(key)) map.removeLayer(key);
    if (map.getSource(key)) map.removeSource(key);
    if (entry?.loaded) URL.revokeObjectURL(entry.loaded);
  };

  function add(entry: Active, url?: string) {
    const l = entry.layer;
    const key = prefix+l.id;
    if (l.kind === 'tiles') {
      services.set(l.id,l);
      map.addSource(key, { type:'raster', tileSize:256, minzoom:l.min, maxzoom:l.max,
        tiles:[scheme+'://'+l.id+'/{z}/{x}/{y}'] });
    } else if (url) map.addSource(key, { type:'image', url, coordinates:l.corners });
    // Keep creation order regardless of slow file reads, below all DOC content,
    // saved trips and the live position.
    const rows = usePersonal.getState().rows;
    const index = rows.findIndex(r => r.id === l.id);
    const above = index > 0 ? rows.slice(0,index).reverse().find(r => map.getLayer(prefix+r.id)) : undefined;
    const before = above ? prefix+above.id : ['doc-track-halo','doc-track-overview','section-casing','position-accuracy'].find(k=>map.getLayer(k));
    map.addLayer({id:key,type:'raster',source:key,paint:{
      'raster-opacity':l.opacity, 'raster-fade-duration':0, 'raster-opacity-transition':{duration:0,delay:0},
    }},before);
  }

  async function addImage(entry: Active, blob?: Blob) {
    const id = entry.layer.id;
    try {
      const photo = blob ?? await loadSheet(id);
      if (active.get(id) !== entry || !map.getLayer('background')) return;
      add(entry, entry.loaded = URL.createObjectURL(photo));
    } catch {
      if (active.get(id) === entry) {
        entry.failed = true;
        problem(id,'Can’t open this image. Try adding the map again.');
      }
    }
  }

  function sync() {
    // A lost WebGL context temporarily detaches the whole style.
    if (!map.getLayer('background')) return;
    const {rows,draft} = usePersonal.getState();
    const top = useApp.getState().stack.at(-1);
    const selected = top?.page === 'align' && draft?.layer.id === top.id ? draft.layer : undefined;
    const desired = new Map<string,Layer>();
    if (selected) desired.set(selected.id,selected);
    for (const row of rows) {
      if (row.visible && row.id !== selected?.id && visible(map,row) && !issue(row)) desired.set(row.id,row);
    }
    for (const [id,entry] of active) {
      const next = desired.get(id);
      const old = entry.layer;
      if (!next || (next.kind === 'tiles' && (old.kind !== 'tiles' || next.url !== old.url ||
          next.min !== old.min || next.max !== old.max)) ||
          ((entry.failed || usePersonal.getState().problems[id]) && old.updated !== next.updated)) remove(id);
    }
    for (const [id,layer] of desired) {
      const entry = active.get(id);
      const key = prefix+id;
      if (!entry) {
        const current: Active = {layer};
        active.set(id,current);
        problem(id);
        if (layer.kind === 'tiles') add(current);
        else void addImage(current, selected === layer ? draft?.blob : undefined);
      } else if (entry.layer !== layer) {
        const old = entry.layer;
        entry.layer = layer;
        if (old.opacity !== layer.opacity && map.getLayer(key)) map.setPaintProperty(key,'raster-opacity',layer.opacity);
        if (layer.kind === 'image' && old.kind === 'image' && old.corners !== layer.corners)
          map.getSource<ImageSource>(key)?.setCoordinates(layer.corners);
      }
    }
    if (editing !== selected?.id) {
      pins.forEach(p => p.remove());
      editing = selected?.id;
      pins = selected ? handles(map,selected) : [];
    } else if (selected) pins.forEach((p,i) => p.setLngLat(selected.corners[i]));
  }

  sync();
  const off = usePersonal.subscribe((next, old) => { if (next.rows !== old.rows || next.draft !== old.draft) sync(); });
  const pages = useApp.subscribe((next,old) => { if (next.stack !== old.stack) sync(); });
  map.on('moveend',sync);
  return () => {
    off();
    pages();
    map.off('moveend',sync);
    for (const id of active.keys()) remove(id);
    pins.forEach(p => p.remove());
  };
}
