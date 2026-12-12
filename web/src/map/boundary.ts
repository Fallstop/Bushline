import { Marker, type ExpressionSpecification, type GeoJSONSource, type Map as MlMap, type MapMouseEvent } from 'maplibre-gl';
import type { LngLat } from '../lib/geo';
import { edit, inspect, type Drawing } from '../offline/boundary';
import { currentPage, useApp } from '../state/store';
import { keyboardMoves } from './handle';

function draft() {
  const page = currentPage(useApp.getState());
  return page.page === 'draw' ? page.draft : undefined;
}

export function change(action: Parameters<typeof edit>[1]) {
  const drawing = draft();
  if (!drawing) return;
  const next = edit(drawing, action);
  if (next !== drawing) useApp.getState().open({ page: 'draw', draft: next }, 'peek');
}

const source = 'drawn-area';
const layers = [source + '-fill', source + '-halo', source + '-edge'];

/** The source and the drag listeners live only while the editor is visible.
 * Saved areas and their estimates have no live markers. */
export function drawBoundary(map: MlMap) {
  const markers: Marker[] = [];
  let pending: LngLat[] | undefined;
  let scheduled = 0;
  map.addSource(source, { type: 'geojson', data: { type: 'FeatureCollection', features: [] } });
  const colour: ExpressionSpecification = ['case', ['get','invalid'], '#ac3a22', '#086654'];
  map.addLayer({ id: layers[0], type: 'fill', source, filter: ['==',['geometry-type'],'Polygon'],
    paint: { 'fill-color': colour, 'fill-opacity': 0.13 } });
  map.addLayer({ id: layers[1], type: 'line', source, paint: { 'line-color': '#fff', 'line-width': 6 } });
  map.addLayer({ id: layers[2], type: 'line', source, paint: { 'line-color': colour, 'line-width': 3 } });

  function render(points: LngLat[]) {
    const features: GeoJSON.Feature[] = [];
    if (points.length > 1) {
      const closed = points.length >= 3;
      features.push({ type: 'Feature', properties: { invalid: closed && !!inspect(points).problem },
        geometry: closed ? { type: 'Polygon', coordinates: [[...points,points[0]]] }
          : { type: 'LineString', coordinates: points } });
    }
    map.getSource<GeoJSONSource>(source)?.setData({ type: 'FeatureCollection', features });
  }

  function handle(at: LngLat, index: number) {
    const el = document.createElement('button');
    el.className = 'image-pin';
    el.textContent = String(index+1);
    el.title = 'Corner ' + (index+1) + ' · drag or use the arrow keys';
    el.setAttribute('aria-label','Corner ' + (index+1));
    const marker = new Marker({ element: el, draggable: true, subpixelPositioning: true }).setLngLat(at).addTo(map);
    const commit = (at: LngLat) => change({ op: 'drag', index, at });
    const point = () => marker.getLngLat().wrap().toArray() as LngLat;
    marker.on('drag', () => {
      const current = draft();
      if (!current) return;
      pending ??= current.points.slice();
      pending[index] = point();
      if (!scheduled) scheduled = requestAnimationFrame(() => {
        scheduled = 0;
        if (pending) render(pending);
      });
    });
    marker.on('dragend', () => { pending = undefined; commit(point()); });
    el.addEventListener('click', e => { e.stopPropagation(); change({op:'select', index}); });
    keyboardMoves(map, marker, commit);
    return marker;
  }

  function sync(d: Drawing) {
    pending = undefined;
    while (markers.length > d.points.length) markers.pop()!.remove();
    d.points.forEach((at,i) => {
      const marker = markers[i] ??= handle(at,i);
      marker.setLngLat(at);
      marker.getElement().setAttribute('aria-pressed',String(d.selected === i));
    });
    render(d.points);
  }

  function tap(e: MapMouseEvent) {
    change({ op: 'tap', at: e.lngLat.wrap().toArray() as LngLat });
  }
  function shortcut(e: KeyboardEvent) {
    if (e.defaultPrevented || e.isComposing || !(e.metaKey || e.ctrlKey) || e.key.toLowerCase() !== 'z') return;
    e.preventDefault();
    change({ op: e.shiftKey ? 'redo' : 'undo' });
  }
  const initial = draft();
  if (initial) sync(initial);
  const off = useApp.subscribe((s, prev) => {
    const page = currentPage(s);
    if (page.page === 'draw' && page !== currentPage(prev)) sync(page.draft);
  });
  window.addEventListener('keydown', shortcut);
  map.on('click',tap);
  return () => {
    off();
    cancelAnimationFrame(scheduled);
    window.removeEventListener('keydown', shortcut);
    map.off('click',tap);
    for (const marker of markers) marker.remove();
    for (const id of layers) if (map.getLayer(id)) map.removeLayer(id);
    if (map.getSource(source)) map.removeSource(source);
  };
}
