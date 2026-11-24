// The vector Topo basemap as a MapLibre custom layer. toporender draws the
// pack (NZTM) with MapLibre's camera, in the same frame and the same WebGL2
// context, under the overlays. Where the pack has no tiles it draws nothing.
// `onStatus` says honestly what it is doing, so the page can switch to
// another basemap when it cannot draw.

import * as maplibregl from 'maplibre-gl';
import { type CustomLayerInterface, type Map as MlMap } from 'maplibre-gl';
import init, { TopoLayer } from '../topo/pkg/topo_web.js';
import wasmUrl from '../topo/pkg/topo_web_bg.wasm?url';
import { keepOnlyPacks, packRange } from './packCache';

export interface TopoPointer {
  url: string;
  bytes: number;
  /** Length of the pack's header, when its publisher says: the first request then asks for exactly that. */
  headBytes?: number;
  sheets?: number;
  built?: string;
  note?: string;
  minUpp?: number;
  maxUpp?: number;
}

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
}

/**
 * Topo250 serves the zoomed-out scales and Topo50 the rest, switched by the
 * map's zoom (so the switch falls at the same place on every screen), with a
 * little hysteresis so a pinch at the boundary does not flip back and forth.
 */
const OVERVIEW_BELOW = 11.1, MAIN_ABOVE = 11.4;
/**
 * The widest view vector Topo draws, ground metres per device pixel (Topo250
 * level 4). Levels 5 and 6 print a band of sea tint across Canterbury along a
 * tile edge; wider views show OpenStreetMap until the pack is fixed.
 */
const OVERVIEW_MAX_UPP = 640;
/** Workers of the overview pack's own: its tiles are few and large. */
const OVERVIEW_WORKERS = 2;

/** Bytes asked for in a pack's first request when its pointer does not say how long its header is: more than a national pack's. */
const HEAD_GUESS = 256 << 10;

/** The pack's header, read with one range request, or two if the pointer gave no length and the guess was short. */
async function packHead(pointer: TopoPointer): Promise<Uint8Array> {
  const first = (await packRange(pointer.url, 0, pointer.headBytes ?? HEAD_GUESS)).bytes;
  if (first.length < 12 || new TextDecoder().decode(first.subarray(0, 8)) !== 'TOPOPACK') throw new Error('not a topo pack');
  const headLen = new DataView(first.buffer, first.byteOffset).getUint32(8, true);
  return headLen <= first.length ? first.slice(0, headLen) : (await packRange(pointer.url, 0, headLen)).bytes;
}

/** Vertex shader for one full-screen triangle; the texture is the toporender canvas. */
const VS = `#version 300 es
out vec2 uv;
void main() {
  vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
  uv = vec2(p.x, 1.0 - p.y);
  gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}`;
const FS = `#version 300 es
precision mediump float;
in vec2 uv;
uniform sampler2D tex;
out vec4 colour;
void main() { colour = texture(tex, uv); }`;

function program(gl: WebGL2RenderingContext) {
  const shader = (type: number, src: string) => {
    const s = gl.createShader(type)!;
    gl.shaderSource(s, src);
    gl.compileShader(s);
    if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(s) ?? 'shader');
    return s;
  };
  const p = gl.createProgram()!;
  gl.attachShader(p, shader(gl.VERTEX_SHADER, VS));
  gl.attachShader(p, shader(gl.FRAGMENT_SHADER, FS));
  gl.linkProgram(p);
  if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(gl.getProgramInfoLog(p) ?? 'program');
  return p;
}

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

/** What the vector layer is doing, for the page to show. */
export interface TopoStatus {
  /**
   * `starting` until the first frame; `drawing` with every visible tile in;
   * `loading` while some are missing; `too-wide` zoomed out past the coarsest
   * level (a camera test, known before any tile loads); `outside` no tile of
   * the pack in view; `failed` the layer cannot draw (see `reason`).
   */
  state: 'starting' | 'drawing' | 'loading' | 'too-wide' | 'outside' | 'failed';
  /** Why it failed, or what it fell back from. */
  reason?: string;
  backend?: string;
  tiles: { shown: number; loading: number; failed: number };
  /** Main-thread milliseconds of the last frame, the part spent uploading tiles, and frames per second over the last second. */
  frame?: { cpuMs: number; uploadMs: number; fps: number };
  /** Ground metres per device pixel now, and the most the layer draws at: zoom in past `widestUpp` to see it. */
  upp?: number;
  widestUpp?: number;
  /** Tile downloads this session. */
  net?: {
    /** Tile ranges fetched (completed). */
    tiles: number;
    /** Compressed bytes received for them. */
    bytes: number;
    /** Size of the most recent tile fetched. */
    lastBytes: number;
    /** Ranges in flight now. */
    inflight: number;
    /** Of `tiles`, those a cache (service worker or HTTP) served, judged by nothing crossing the network. */
    cachedTiles?: number;
  };
  /** The pack drawn: Topo250 zoomed out, Topo50 closer in. */
  pack?: 'Topo50' | 'Topo250';
  /** What is loaded and drawn. */
  area?: {
    /** Pack level being drawn, and its tile edge in km. */
    level: number;
    tileKm: number;
    /** Area of the tiles drawn this frame, and of every tile held on the GPU (all levels), km². */
    shownKm2: number;
    loadedKm2: number;
    /** GPU memory those tiles hold, MB (10⁶ bytes). */
    gpuMB: number;
    /** Ground area of the view itself, km². */
    viewKm2: number;
  };
}

/** Reports a new state at once and the same state at most this often while frames draw. */
const STATUS_MS = 250;
/** While the layer cannot draw (off the map, or zoomed out too far), its camera test runs at most this often during a move. */
const IDLE_LOOK_MS = 200;
/** Frames after start whose GL errors are checked, then one frame in this many. */
const GL_CHECK_FIRST = 3, GL_CHECK_EVERY = 600;

/** The page-facing status, sent through `onStatus` on change and while drawing. */
function statusReporter(onStatus: (s: TopoStatus) => void) {
  let last: TopoStatus | null = null, sent = 0;
  return (status: TopoStatus) => {
    const next = { ...status, tiles: { ...status.tiles } };
    const now = performance.now();
    const changed = !last || last.state !== next.state || last.reason !== next.reason || last.backend !== next.backend;
    last = next;
    if (!changed && now - sent < STATUS_MS) return;
    sent = now;
    try {
      onStatus(next);
      (globalThis as { __topoStatus?: TopoStatus[] }).__topoStatus?.push(next);
    } catch (e) {
      console.error('vector Topo status callback:', e);
    }
  };
}

export async function createTopoLayer(
  map: MlMap,
  id: string,
  onInfo: (info: TopoInfo) => void,
  onStatus: (status: TopoStatus) => void = () => {},
): Promise<CustomLayerInterface> {
  const report = statusReporter(onStatus);
  const tiles = { shown: 0, loading: 0, failed: 0 };
  report({ state: 'starting', tiles });
  performance.mark('topo-start');
  // toporender draws inside MapLibre's WebGL2 context; only the opt-in WebGPU
  // path draws onto a canvas of its own, which `render` then copies in.
  let webgpu = new URLSearchParams(location.search).get('gpu') === 'webgpu';
  let fallback: string | undefined;
  let topo: TopoLayer & Diagnostics, canvas: HTMLCanvasElement, pointer: TopoPointer;
  let overviewHead: Promise<{ pointer: TopoPointer; head: Uint8Array } | null> = Promise.resolve(null);
  let compiled: WebAssembly.Module | undefined;
  // Workers start now, so their scripts load while the page is still free.
  const count = Math.max(2, Math.min(4, (navigator.hardwareConcurrency || 4) - 1));
  const workers = Array.from({ length: count }, () => {
    const w = new Worker(new URL('./topo.worker.ts', import.meta.url), { type: 'module' });
    w.addEventListener('error', (e) => console.error('vector Topo worker:', e.message || e));
    w.addEventListener('messageerror', (e) => console.error('vector Topo worker message:', e));
    return w;
  });
  try {
    // The module compiles while the pointer and the pack's header download.
    const compiling = WebAssembly.compileStreaming(fetch(wasmUrl));
    compiling.catch(() => {});
    // The overview pack is optional: without it the main pack's own overview levels serve.
    overviewHead = fetch('/topo/topo250.json', { cache: 'no-cache' })
      .then((r) => (r.ok ? (r.json() as Promise<TopoPointer>) : null))
      .then(async (p) => (p ? { pointer: p, head: await packHead(p) } : null))
      .catch((e) => {
        console.warn('vector Topo250 unavailable:', e);
        return null;
      });
    pointer = await fetch('/topo/current.json', { cache: 'no-cache' }).then((r) => {
      if (!r.ok) throw new Error(`vector Topo pointer: HTTP ${r.status}`);
      return r.json();
    });
    const [module, head] = await Promise.all([compiling, packHead(pointer)]);
    compiled = module;
    performance.mark('topo-compiled');
    // Workers set up their own instances meanwhile.
    for (const w of workers) w.postMessage({ type: 'init', module, head });
    await init({ module_or_path: module });
    const create = async (c: HTMLCanvasElement, gpu: boolean) =>
      (await TopoLayer.create(c, head, pointer.url, workers, () => map.triggerRepaint(), gpu)) as unknown as TopoLayer & Diagnostics;
    canvas = webgpu ? document.createElement('canvas') : map.getCanvas();
    try {
      topo = await create(canvas, webgpu);
    } catch (e) {
      if (!webgpu) throw e;
      fallback = `WebGPU unavailable (${(e as Error)?.message ?? e}); drawing with WebGL2`;
      console.warn(`vector Topo: ${fallback}`);
      webgpu = false;
      canvas = map.getCanvas();
      topo = await create(canvas, false);
    }
  } catch (e) {
    for (const w of workers) w.terminate();
    report({ state: 'failed', reason: String((e as Error)?.message ?? e), tiles });
    throw e;
  }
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
  void overviewHead.then((o) => {
    // With both pointers known, the ranges kept of packs since replaced can go.
    if (o) void keepOnlyPacks([pointer.url, o.pointer.url]);
    if (!o || !compiled) return;
    const own = Array.from({ length: OVERVIEW_WORKERS }, () => {
      const w = new Worker(new URL('./topo.worker.ts', import.meta.url), { type: 'module' });
      w.addEventListener('error', (e) => console.error('vector Topo250 worker:', e.message || e));
      w.postMessage({ type: 'init', module: compiled, head: o.head });
      return w;
    });
    try {
      topo.add_overview(o.head, o.pointer.url, own);
      // The pack says how far out its style is designed for, less the levels still being fixed.
      topo.set_max_upp(Math.min(o.pointer.maxUpp ?? Infinity, OVERVIEW_MAX_UPP));
      overview = o.pointer;
      choosePack();
      map.triggerRepaint();
    } catch (e) {
      console.warn('vector Topo250 unavailable:', e);
      own.forEach((w) => w.terminate());
    }
  });
  performance.mark('topo-ready');
  const backend = topo.backend();
  onInfo({ pointer, backend, extent: Array.from(topo.extent()) as TopoInfo['extent'] });

  // A benchmark sets `__topoStats` to an array before load to collect per-frame timings.
  const stats = (globalThis as { __topoStats?: FrameStat[] }).__topoStats;
  if (stats) (globalThis as { __topoMap?: MlMap }).__topoMap = map;

  let failure: string | undefined, drawn = false, frames = 0;
  const frameTimes: number[] = [];
  const fail = (reason: string) => {
    failure ??= reason;
    console.error(`vector Topo: ${failure}`);
    report({ state: 'failed', reason: failure, backend, tiles });
  };
  const counts = () => {
    const [, failed, shown, missing] = topo.tile_counts();
    Object.assign(tiles, { shown, loading: missing, failed });
  };
  /** The camera test, which needs no GPU: run on every move, drawn or not. */
  const look = (): TopoStatus | null => {
    choosePack();
    const c = map.getCanvas();
    const [code, upp, widestUpp] = topo.view_state(c.width, c.height, cameraAffine(map, c.width / c.clientWidth));
    if (code === 0) return null;
    return { state: code === 1 ? 'too-wide' : 'outside', reason: fallback, backend, tiles, upp, widestUpp };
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
    if (failure) return;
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
  map.on('move', onMove);
  map.on('moveend', onMove);
  map.on('resize', onMove);
  map.getCanvas().addEventListener('webglcontextlost', () => fail('the WebGL context was lost'));
  onMove();

  // Moving frames draw at reduced plate resolution; the frame after the map
  // stops draws at full resolution again.
  const sharpen = () => map.triggerRepaint();
  let prog: WebGLProgram | null = null;
  let tex: WebGLTexture | null = null;
  let vao: WebGLVertexArrayObject | null = null;
  return {
    id,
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
      if (failure) return;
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
