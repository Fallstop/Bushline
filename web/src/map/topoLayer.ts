// The vector Topo basemap as a MapLibre custom layer. toporender draws the
// pack (NZTM) with MapLibre's camera, in the same frame and the same WebGL2
// context, between the scanned Topo50 fallback below and the overlays above.
// Where the pack has no tiles it draws nothing and the scanned sheets show
// through.

import * as maplibregl from 'maplibre-gl';
import { type CustomLayerInterface, type Map as MlMap } from 'maplibre-gl';
import init, { TopoLayer } from '../topo/pkg/topo_web.js';
import wasmUrl from '../topo/pkg/topo_web_bg.wasm?url';

export interface TopoPointer { url: string; bytes: number; sheets?: number; built?: string; note?: string }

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
interface Diagnostics { stats(): Float64Array }

async function range(url: string, start: number, end: number): Promise<Uint8Array> {
  const res = await fetch(url, { headers: { Range: `bytes=${start}-${end - 1}` } });
  if (!res.ok) throw new Error(`${url}: HTTP ${res.status}`);
  const bytes = new Uint8Array(await res.arrayBuffer());
  return res.status === 200 ? bytes.subarray(start, end) : bytes;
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

export async function createTopoLayer(map: MlMap, id: string, onInfo: (info: TopoInfo) => void): Promise<CustomLayerInterface> {
  performance.mark('topo-start');
  const pointer: TopoPointer = await fetch('/topo/current.json', { cache: 'no-cache' }).then((r) => {
    if (!r.ok) throw new Error(`vector Topo pointer: HTTP ${r.status}`);
    return r.json();
  });
  const [module, prefix] = await Promise.all([WebAssembly.compileStreaming(fetch(wasmUrl)), range(pointer.url, 0, 12)]);
  if (new TextDecoder().decode(prefix.subarray(0, 8)) !== 'TOPOPACK') throw new Error('not a topo pack');
  const headLen = new DataView(prefix.buffer, prefix.byteOffset).getUint32(8, true);
  performance.mark('topo-compiled');
  const [head] = await Promise.all([range(pointer.url, 0, headLen), init({ module_or_path: module })]);
  const count = Math.max(2, Math.min(4, (navigator.hardwareConcurrency || 4) - 1));
  const workers = Array.from({ length: count }, () => {
    const w = new Worker(new URL('./topo.worker.ts', import.meta.url), { type: 'module' });
    w.addEventListener('error', (e) => console.error('vector Topo worker:', e.message || e));
    w.addEventListener('messageerror', (e) => console.error('vector Topo worker message:', e));
    w.postMessage({ type: 'init', module, head });
    return w;
  });
  // toporender draws inside MapLibre's WebGL2 context; only the opt-in WebGPU
  // path draws onto a canvas of its own, which `render` then copies in.
  const webgpu = new URLSearchParams(location.search).get('gpu') === 'webgpu';
  const canvas = webgpu ? document.createElement('canvas') : map.getCanvas();
  const topo = await TopoLayer.create(canvas, head, pointer.url, workers, () => map.triggerRepaint(), webgpu);
  performance.mark('topo-ready');
  onInfo({ pointer, backend: topo.backend(), extent: Array.from(topo.extent()) as TopoInfo['extent'] });

  // A benchmark sets `__topoStats` to an array before load to collect per-frame timings.
  const stats = (globalThis as { __topoStats?: FrameStat[] }).__topoStats;
  if (stats) (globalThis as { __topoMap?: MlMap }).__topoMap = map;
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
      const g = gl as WebGL2RenderingContext;
      const w = g.drawingBufferWidth, h = g.drawingBufferHeight;
      const scale = w / map.getCanvas().clientWidth;
      const t0 = stats ? performance.now() : 0;
      const plates = map.isMoving() ? MOVING_PLATES : 1;
      const flags = topo.render(w, h, cameraAffine(map, scale), plates);
      const t1 = stats ? performance.now() : 0;
      (globalThis as { __topo?: unknown }).__topo = { flags, tiles: Array.from(topo.tile_counts()), w, h };
      if (stats) {
        const [uploads, uploadMs, missing, decodes, decodeMs, updateMs, drawMs, finishMs] = (topo as unknown as Diagnostics).stats();
        stats.push({ t: t0, render: t1 - t0, copy: 0, flags, uploads, uploadMs, missing, decodes, decodeMs, updateMs, drawMs, finishMs });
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
