// Where the map opens. Apart from the store, for what starts before the app does (index.html, topoLead.ts).

import type { LngLat } from '../lib/geo';

export const CAMERA_KEY = 'bushline-camera';

export function savedCamera(): { center: LngLat; zoom: number; bearing: number } | null {
  try {
    const c = JSON.parse(localStorage.getItem(CAMERA_KEY) ?? 'null');
    return c && Array.isArray(c.center) && c.center.length === 2 && c.center.every(Number.isFinite) &&
      Math.abs(c.center[0]) <= 180 && Math.abs(c.center[1]) <= 85.06 && Number.isFinite(c.zoom) && Number.isFinite(c.bearing) ? c : null;
  } catch {
    return null;
  }
}

/** The camera the map opens at: from the link, else the saved one, else none (the whole country). */
export function startCamera(): { zoom: number; center: LngLat; bearing: number } | null {
  const hash = location.hash.match(/map=([\d.]+)\/(-?[\d.]+)\/(-?[\d.]+)(?:\/(-?[\d.]+))?/);
  return hash && Number.isFinite(+hash[1]) && Math.abs(+hash[2]) <= 85.06 && Math.abs(+hash[3]) <= 180 ? { zoom: +hash[1], center: [+hash[3], +hash[2]], bearing: Number(hash[4]) || 0 } : savedCamera();
}
