/**
 * Ground-metre camera. Ground origin is the scene's top-left (north-west)
 * corner, x east, y south, matching tile row/column order.
 */
export interface Camera {
  cx: number;
  cy: number;
  /** CSS pixels per ground metre. */
  scale: number;
}

export interface Size { w: number; h: number }

export interface Scene {
  widthM: number;
  heightM: number;
  nativeResolutionM: number;
}

export const dpr = (): number => window.devicePixelRatio || 1;

export function fitScale(scene: Scene, size: Size): number {
  return Math.min(size.w / scene.widthM, size.h / scene.heightM) * 0.94;
}

/** One native image pixel per device pixel. */
export const nativeScale = (scene: Scene): number => 1 / (scene.nativeResolutionM * dpr());

export function scaleLimits(scene: Scene, size: Size): [number, number] {
  const fit = fitScale(scene, size);
  return [Math.min(fit * 0.5, nativeScale(scene)), Math.max(nativeScale(scene) * 32, fit)];
}

export function clampCamera(c: Camera, scene: Scene, size: Size): Camera {
  const [lo, hi] = scaleLimits(scene, size);
  const scale = Math.min(hi, Math.max(lo, c.scale));
  return {
    scale,
    cx: Math.min(scene.widthM, Math.max(0, c.cx)),
    cy: Math.min(scene.heightM, Math.max(0, c.cy)),
  };
}

export function toScreen(c: Camera, size: Size, gx: number, gy: number): [number, number] {
  return [size.w / 2 + (gx - c.cx) * c.scale, size.h / 2 + (gy - c.cy) * c.scale];
}

export function toGround(c: Camera, size: Size, sx: number, sy: number): [number, number] {
  return [c.cx + (sx - size.w / 2) / c.scale, c.cy + (sy - size.h / 2) / c.scale];
}

/** Zoom by factor while keeping the ground point under (sx, sy) fixed. */
export function zoomAt(c: Camera, size: Size, factor: number, sx: number, sy: number): Camera {
  const [gx, gy] = toGround(c, size, sx, sy);
  const scale = c.scale * factor;
  return { scale, cx: gx - (sx - size.w / 2) / scale, cy: gy - (sy - size.h / 2) / scale };
}

/** Snap to device pixels so adjacent tiles share edges exactly. */
export function snap(v: number): number {
  const d = dpr();
  return Math.round(v * d) / d;
}

/** Ground length for a ruler that renders roughly `targetPx` wide. */
export function niceLength(scale: number, targetPx: number): number {
  const raw = targetPx / scale;
  const p = 10 ** Math.floor(Math.log10(raw));
  const n = raw / p;
  const step = n >= 5 ? 5 : n >= 2 ? 2 : 1;
  return step * p;
}
