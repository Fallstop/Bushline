import type { Map as MlMap, Marker } from 'maplibre-gl';
import type { LngLat } from '../lib/geo';

/** Arrow keys move one screen pixel even on a rotated or pitched map. */
export function keyboardMoves(map: MlMap, marker: Marker, move: (position: LngLat) => void) {
  marker.getElement().addEventListener('keydown', e => {
    const delta = e.shiftKey ? 10 : 1;
    const pos = map.project(marker.getLngLat());
    if (e.key === 'ArrowUp') pos.y -= delta;
    else if (e.key === 'ArrowDown') pos.y += delta;
    else if (e.key === 'ArrowRight') pos.x += delta;
    else if (e.key === 'ArrowLeft') pos.x -= delta;
    else return;
    e.stopPropagation();
    e.preventDefault();
    move(map.unproject(pos).wrap().toArray() as LngLat);
  },true);
}
