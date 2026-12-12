// The vector Topo basemap as a MapLibre custom layer. toporender draws the
// pack (NZTM) with MapLibre's camera, in the same frame and the same WebGL2
// context, under the overlays. Where the pack has no tiles it draws nothing.
// `onStatus` says honestly what it is doing, so the page can switch to
// another basemap when it cannot draw.

import * as maplibregl from 'maplibre-gl';
import { type CustomLayerInterface, type Map as MlMap } from 'maplibre-gl';
import init, { TopoLayer, valid_index } from '../topo/pkg/topo_web.js';
import { discardIndex } from './packIndex';
import { keepOnlyPacks } from './packCache';
import { program } from './topoBlit';
import { bootTopo, MAIN_ABOVE, OVERVIEW_BELOW, OVERVIEW_MAX_UPP, stopTopoWorkers, tileWorker, watchWorker, type TopoPointer } from './topoBoot';
import { statusReporter, type TopoStatus } from './topoStatus';

export type { TopoPointer, TopoStatus };

export interface TopoInfo {
  pointer: TopoPointer;
  backend: string;
  /** West, south, east, north. */
  extent: [number, number, number, number];
}

const RENDER_DREW = 1, RENDER_TOO_WIDE = 4, RENDER_SHARED = 8;
/**
 * Ink plate resolution while the map moves, as the native viewer does: about
 * half the multisampled pixels to fill, which on a 3x phone screen is most
 * of the GPU's work, at the cost of slightly soft lines until it stops.
 */
const MOVING_PLATES = 0.7;
/**
 * On screens this dense, views closer than this many ground metres per
 * device pixel draw the plates without multisampling, which takes a third
 * or more off their GPU time. Lines are anti-aliased in the shader either
 * way; fill and type edges are unsmoothed, which at a third of a CSS pixel
 * and type a dozen pixels high does not show. Further out, small type and
 * buildings would break up, so those views keep it.
 */
const SINGLE_SAMPLE_DPR = 2.5, SINGLE_SAMPLE_UPP = 4;

/** One frame's timings (ms) and tile traffic, collected only when a benchmark asks. */
interface FrameStat {
  t: number;
  render: number;
  copy: number;
  flags: number;
  uploads: number;
  uploadMs: number;
  missing: number;
  decodes: number;
  decodeMs: number;
  updateMs: number;
  drawMs: number;
  finishMs: number;
}
/** Methods of the wasm layer that its generated typings (`../topo/pkg.d.ts`) do not list yet. */
interface Diagnostics {
  stats(): Float64Array;
  view_state(width: number, height: number, camera: Float64Array): Float64Array;
  error(): string | undefined;
  tile_counts(): Uint32Array;
  set_single_sample_upp(upp: number): void;
  hud(): Float64Array;
  add_overview(head: Uint8Array, url: string, workers: Worker[]): void;
  set_overview(on: boolean): void;
  drew_overview(): boolean;
  set_max_upp(upp: number): void;
  set_load_ahead(on: boolean): void;
  set_local_levels(on: boolean): void;
}

/** Workers of the overview pack's own: its tiles are few and large. */
const OVERVIEW_WORKERS = 2;
/** The overview pack loads this long after the layer starts, whatever the main pack's first view is doing. */
const OVERVIEW_WAIT_MS = 6000;
/** How long a view that needs the overview pack waits for it before the page is told the view is too wide. */
const OVERVIEW_PATIENCE_MS = 8000;

/**
 * MapLibre's camera as an affine map from Web Mercator world units to
 * drawing-buffer pixels. Exact without pitch, which the map never has.
 */
function cameraAffine(map: MlMap, scale: number): Float64Array {
  const c = maplibregl.MercatorCoordinate.fromLngLat(map.getCenter());
  const eps = 1024 / (512 * 2 ** map.getZoom());
  const at = (x: number, y: number) => map.project(new maplibregl.MercatorCoordinate(x, y).toLngLat());
  const p0 = at(c.x, c.y), px = at(c.x + eps, c.y), py = at(c.x, c.y + eps);
  const a0 = ((px.x - p0.x) / eps) * scale, a1 = ((py.x - p0.x) / eps) * scale;
  const a3 = ((px.y - p0.y) / eps) * scale, a4 = ((py.y - p0.y) / eps) * scale;
  return new Float64Array([a0, a1, p0.x * scale - a0 * c.x - a1 * c.y, a3, a4, p0.y * scale - a3 * c.x - a4 * c.y]);
}

/** While the layer cannot draw (off the map, or zoomed out too far), its camera test runs at most this often during a move. */
const IDLE_LOOK_MS = 200;
/** Frames after start whose GL errors are checked, then one frame in this many. */
const GL_CHECK_FIRST = 3, GL_CHECK_EVERY = 600;

export interface VectorLayer extends CustomLayerInterface {
  retry: () => void;
}

export async function createTopoLayer(
  map: MlMap,
  id: string,
  signal: AbortSignal,
  onInfo: (info: TopoInfo) => void,
  onStatus: (status: TopoStatus) => void = () => {},
  /** Resolves once guesses at what comes next (the overview pack, tiles ahead) may use the link. */
  background: Promise<void> = Promise.resolve(),
): Promise<VectorLayer> {
  const report = statusReporter(onStatus);
  const tiles = { shown: 0, loading: 0, failed: 0, unavailable: 0, reduced: false };
  report({ state: 'starting', tiles });
  performance.mark('topo-start');
  // toporender draws inside MapLibre's WebGL2 context; only the opt-in WebGPU
  // path draws onto a canvas of its own, which `render` then copies in.
  let webgpu = new URLSearchParams(location.search).get('gpu') === 'webgpu';
  let fallback: string | undefined;
  let topo: TopoLayer & Diagnostics, canvas: HTMLCanvasElement, pointer: TopoPointer;
  let compiled: WebAssembly.Module;
  // Usually started already, by the page (controller.ts), while the map was still being made.
  const boot = bootTopo(map.getZoom() < OVERVIEW_BELOW);
  const workers = boot.workers();
  try {
    const [module, main] = await Promise.all([boot.module, boot.main]);
    signal.throwIfAborted();
    const head = main.head;
    pointer = main.pointer;
    compiled = module;
    performance.mark('topo-compiled');
    await init({ module_or_path: module });
    signal.throwIfAborted();
    const create = async (c: HTMLCanvasElement, gpu: boolean) =>
      (await TopoLayer.create(c, head, pointer.url, workers, () => map.triggerRepaint(), gpu)) as unknown as TopoLayer & Diagnostics;
    canvas = webgpu ? document.createElement('canvas') : map.getCanvas();
    try {
      topo = await create(canvas, webgpu);
    } catch (e) {
      if (!valid_index(head)) {
        await discardIndex(pointer,head);
        throw e;
      }
      if (!webgpu) throw e;
      fallback = `WebGPU unavailable (${(e as Error)?.message ?? e}); drawing with WebGL2`;
      console.warn(`vector Topo: ${fallback}`);
      webgpu = false;
      canvas = map.getCanvas();
      topo = await create(canvas, false);
    }
  } catch (e) {
    signal.throwIfAborted();
    stopTopoWorkers();
    report({ state: 'failed', reason: String((e as Error)?.message ?? e), tiles });
    throw e;
  }
  if (signal.aborted) {
    topo.free();
    throw signal.reason;
  }
  // Controllers keep the layer while basemaps change, but discard its GPU
  // resources on graphics context loss or a deliberate full renderer retry.
  let overviewWorkers: Worker[] = [];
  signal.addEventListener('abort', () => {
    for (const w of [...workers, ...overviewWorkers]) {
      w.onmessage = null;
      w.terminate();
    }
    topo.free();
  }, {once:true});
  let failure: string | undefined, drawn = false, frames = 0;
  const backend = topo.backend();
  const fail = (reason: string) => {
    if (failure || signal.aborted) return;
    failure = reason;
    console.warn(`vector Topo: ${failure}`);
    report({ state: 'failed', reason: failure, backend, tiles });
  };
  const watch = (w: Worker) => watchWorker(w, () => fail('A Topo tile worker stopped'), signal);
  workers.forEach(watch);
  topo.set_single_sample_upp(devicePixelRatio >= SINGLE_SAMPLE_DPR ? SINGLE_SAMPLE_UPP : 0);
  let overview: TopoPointer | null = null;
  let overviewOn = false;
  /** Which pack the zoom asks for, with hysteresis; set before each camera test and frame. */
  const choosePack = () => {
    if (!overview) return;
    const z = map.getZoom();
    overviewOn = overviewOn ? z < MAIN_ABOVE : z < OVERVIEW_BELOW;
    topo.set_overview(overviewOn);
  };
  // Until then the layer fetches only what is on screen.
  let readyAhead = false;
  const configure = () => {
    topo.set_local_levels(!navigator.onLine);
    topo.set_load_ahead(readyAhead && navigator.onLine);
  };
  configure();
  const connection = () => {
    configure();
    map.triggerRepaint();
  };
  window.addEventListener('offline', connection, { signal });
  window.addEventListener('online', connection, { signal });
  void background.then(() => {
    if (signal.aborted) return;
    readyAhead = true;
    connection();
  });
  let overviewLoading: Promise<void> | undefined;
  /**
   * Whether the overview pack may yet attach: until it has, has failed, or has taken too long, a
   * view only it can draw is still loading, not too wide.
   */
  let overviewDue = true;
  /** Set once the camera test below exists: tells the page again what this view is. */
  let retest = () => {};
  const overviewOverdue = () => {
    if (signal.aborted) return;
    overviewDue = false;
    retest();
    // On the map it is the layer's own frame that reports, and nothing else may be asking for one.
    map.triggerRepaint();
  };
  /** Bring in the overview pack, once. */
  const loadOverview = () => {
    if (signal.aborted) return Promise.resolve();
    if (!overviewLoading) setTimeout(overviewOverdue, OVERVIEW_PATIENCE_MS);
    return (overviewLoading ??= boot
      .overview()
      .then((o) => {
        if (signal.aborted) return;
        // With both pointers known, the ranges kept of packs since replaced can go.
        void keepOnlyPacks(o ? [pointer.url, o.pointer.url] : [pointer.url]);
        if (!o) return;
        const own = Array.from({ length: OVERVIEW_WORKERS }, () => {
          const w = tileWorker();
          watch(w);
          w.postMessage({ type: 'init', module: compiled, head: o.head });
          return w;
        });
        try {
          overviewWorkers = own;
          topo.add_overview(o.head, o.pointer.url, own);
          // The pack says how far out its style is designed for, less the levels still being fixed.
          topo.set_max_upp(Math.min(o.pointer.maxUpp ?? Infinity, OVERVIEW_MAX_UPP));
          overview = o.pointer;
          choosePack();
          map.triggerRepaint();
        } catch (e) {
          if (!valid_index(o.head)) void discardIndex(o.pointer,o.head);
          console.warn('vector Topo250 unavailable:', e);
          own.forEach((w) => w.terminate());
        }
      }, (e) => console.warn('vector Topo250 unavailable:', e))
      .then(overviewOverdue));
  };
  let overviewAsked = false;
  /**
   * The overview pack is a guess at what comes next unless the view is on it: it loads once the
   * main pack's first view is in (or cannot be, or a few seconds have passed) and `background`
   * allows, and at once when the map reaches the zooms it serves.
   */
  const wantOverview = () => {
    if (overviewAsked) return;
    overviewAsked = true;
    void background.then(loadOverview);
  };
  // A view that opens on the overview pack waits for it: the main pack alone would call the view
  // too wide, and the page would show (and fetch) OpenStreetMap for the moment in between.
  // (Not for ever: it is optional, and without it the page falls back as it would have.)
  if (map.getZoom() < OVERVIEW_BELOW) await Promise.race([loadOverview(), new Promise((r) => setTimeout(r, OVERVIEW_PATIENCE_MS))]);
  else setTimeout(wantOverview, OVERVIEW_WAIT_MS);
  signal.throwIfAborted();
  performance.mark('topo-ready');
  onInfo({ pointer, backend, extent: Array.from(topo.extent()) as TopoInfo['extent'] });

  // A benchmark sets `__topoStats` to an array before load to collect per-frame timings.
  const stats = (globalThis as { __topoStats?: FrameStat[] }).__topoStats;
  if (stats) (globalThis as { __topoMap?: MlMap }).__topoMap = map;

  const frameTimes: number[] = [];
  const counts = () => {
    const [, failed, shown, missing, unavailable, detail] = topo.tile_counts();
    // topo_view::Detail::Reduced is a complete map at a coarser level.
    Object.assign(tiles, { shown, loading: missing, failed, unavailable, reduced: detail === 3 });
  };
  /** The camera test, which needs no GPU: run on every move, drawn or not. */
  const look = (): TopoStatus | null => {
    choosePack();
    const c = map.getCanvas();
    const [code, upp, widestUpp] = topo.view_state(c.width, c.height, cameraAffine(map, c.width / c.clientWidth));
    if (code === 0) return null;
    // Too wide for the main pack alone, but not for the overview pack on its way.
    const coming = code === 1 && !overview && overviewDue && map.getZoom() < OVERVIEW_BELOW && upp <= OVERVIEW_MAX_UPP;
    if (coming) void loadOverview();
    return { state: coming ? 'loading' : code === 1 ? 'too-wide' : 'outside', reason: fallback, backend, tiles, upp, widestUpp };
  };
  let lastLook = -Infinity, tooWide = false;
  /** Whether a camera test is due now: always once the map stops, a few times a second while it moves. */
  const lookDue = (moving: boolean) => {
    const now = performance.now();
    if (moving && now - lastLook < IDLE_LOOK_MS) return false;
    lastLook = now;
    return true;
  };
  const onMove = (e?: { type: string }) => {
    if (failure || signal.aborted) return;
    // On the map, the layer's own frame reports, and that frame follows every
    // move; it may not follow the last one when it was too wide to draw.
    if (map.getLayer(id) && !(tooWide && e?.type === 'moveend')) return;
    if (!lookDue(e?.type === 'move')) return;
    const view = look();
    if (view) report(view);
    // Off the map (the page shows another basemap when this one cannot draw):
    // say it would load once it is back.
    else report({ state: drawn ? 'loading' : 'starting', reason: fallback, backend, tiles });
  };
  retest = onMove;
  map.on('move', onMove);
  map.on('moveend', onMove);
  map.on('resize', onMove);
  signal.addEventListener('abort', () => {
    map.off('move', onMove);
    map.off('moveend', onMove);
    map.off('resize', onMove);
    map.off('moveend', sharpen);
  }, {once:true});
  onMove();

  // Moving frames draw at reduced plate resolution; the frame after the map
  // stops draws at full resolution again.
  const sharpen = () => map.triggerRepaint();
  let prog: WebGLProgram | null = null;
  let tex: WebGLTexture | null = null;
  let vao: WebGLVertexArrayObject | null = null;
  return {
    id,
    retry() {
      if (failure || signal.aborted) return;
      topo.retry_failed();
      map.triggerRepaint();
    },
    type: 'custom',
    renderingMode: '2d',
    onAdd(_map, gl) {
      map.on('moveend', sharpen);
      if (!webgpu) return;
      const g = gl as WebGL2RenderingContext;
      prog = program(g);
      tex = g.createTexture();
      vao = g.createVertexArray();
      g.bindTexture(g.TEXTURE_2D, tex);
      g.texParameteri(g.TEXTURE_2D, g.TEXTURE_MIN_FILTER, g.NEAREST);
      g.texParameteri(g.TEXTURE_2D, g.TEXTURE_MAG_FILTER, g.NEAREST);
      g.texParameteri(g.TEXTURE_2D, g.TEXTURE_WRAP_S, g.CLAMP_TO_EDGE);
      g.texParameteri(g.TEXTURE_2D, g.TEXTURE_WRAP_T, g.CLAMP_TO_EDGE);
    },
    onRemove(_map, gl) {
      map.off('moveend', sharpen);
      const g = gl as WebGL2RenderingContext;
      g.deleteProgram(prog);
      g.deleteTexture(tex);
      g.deleteVertexArray(vao);
    },
    render(gl) {
      if (failure || signal.aborted) return;
      const g = gl as WebGL2RenderingContext;
      const w = g.drawingBufferWidth, h = g.drawingBufferHeight;
      const scale = w / map.getCanvas().clientWidth;
      // GL errors are checked on a few frames: before drawing to set aside the
      // map's own, after to catch toporender's. Each check waits on the GPU process.
      const check = frames < GL_CHECK_FIRST || frames % GL_CHECK_EVERY === 0;
      if (check) while (g.getError() !== g.NO_ERROR);
      frames++;
      const t0 = performance.now();
      let flags: number;
      choosePack();
      try {
        flags = topo.render(w, h, cameraAffine(map, scale), map.isMoving() ? MOVING_PLATES : 1);
      } catch (e) {
        return fail(`drawing failed: ${(e as Error)?.message ?? e}`);
      }
      const t1 = performance.now();
      const glError = check ? g.getError() : g.NO_ERROR;
      const error = topo.error();
      if (error) return fail(error);
      if (glError !== g.NO_ERROR) return fail(`WebGL error 0x${glError.toString(16)} while drawing`);
      const [uploads, uploadMs, missing, decodes, decodeMs, updateMs, drawMs, finishMs] = topo.stats();
      if (stats) stats.push({ t: t0, render: t1 - t0, copy: 0, flags, uploads, uploadMs, missing, decodes, decodeMs, updateMs, drawMs, finishMs });
      counts();
      while (frameTimes.length && frameTimes[0] < t0 - 1000) frameTimes.shift();
      frameTimes.push(t0);
      const [nTiles, bytes, lastBytes, inflight, cachedTiles, level, tileKm, shownKm2, loadedKm2, gpuMB, viewKm2] = topo.hud();
      const net = { tiles: nTiles, bytes, lastBytes, inflight, cachedTiles };
      const area = { level, tileKm, shownKm2, loadedKm2, gpuMB, viewKm2 };
      tooWide = !!(flags & RENDER_TOO_WIDE);
      const view = tooWide && lookDue(map.isMoving()) ? look() : null;
      if (!overviewLoading && map.getZoom() < OVERVIEW_BELOW) void loadOverview();
      else if (!overviewAsked && (tooWide || (flags & RENDER_DREW && missing === 0))) wantOverview();
      if (view) report({ ...view, net, area });
      else if (flags & RENDER_DREW) {
        drawn = true;
        // Only a view showing no tile can be outside the pack.
        const state = missing > 0 ? 'loading' : tiles.shown > 0 ? 'drawing' : (look()?.state ?? 'drawing');
        const pack = overview && topo.drew_overview() ? 'Topo250' : 'Topo50';
        report({ state, reason: fallback, backend, tiles, frame: { cpuMs: t1 - t0, uploadMs, fps: frameTimes.length }, net, area, pack });
      }
      if (flags & (RENDER_TOO_WIDE | RENDER_SHARED) || !(flags & RENDER_DREW)) return;
      g.useProgram(prog);
      g.bindVertexArray(vao);
      g.activeTexture(g.TEXTURE0);
      g.bindTexture(g.TEXTURE_2D, tex);
      g.pixelStorei(g.UNPACK_PREMULTIPLY_ALPHA_WEBGL, true);
      g.pixelStorei(g.UNPACK_FLIP_Y_WEBGL, false);
      g.texImage2D(g.TEXTURE_2D, 0, g.RGBA, g.RGBA, g.UNSIGNED_BYTE, canvas);
      g.pixelStorei(g.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
      if (stats) stats[stats.length - 1].copy = performance.now() - t1;
      g.uniform1i(g.getUniformLocation(prog!, 'tex'), 0);
      g.enable(g.BLEND);
      g.blendFunc(g.ONE, g.ONE_MINUS_SRC_ALPHA);
      g.disable(g.DEPTH_TEST);
      g.disable(g.STENCIL_TEST);
      g.drawArrays(g.TRIANGLES, 0, 3);
      g.bindVertexArray(null);
    },
  };
}
