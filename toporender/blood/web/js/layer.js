// The Topo layer a page draws through its map: `layer_exports.blood` and `Page` seen from JavaScript.

import { call, imports, instance, memory, Stopped } from './load.js';
import { ask, reply } from './reply.js';
import { Stage } from './gl.js';

const LOADING = 2, FAILED = 16;
/** What `web_layer_prepare` leaves: work it can go on with, or nothing until a tile comes. */
const WORK = 1;
/** How long to prepare for in one go, ms: short beside what a tap may wait for. */
const PREPARE_MS = 10;

/** Run `f` in a task of its own, before others that wait. */
const soon = globalThis.scheduler?.postTask ? (f) => { scheduler.postTask(f, { priority: 'user-blocking' }); } : (f) => { setTimeout(f); };

/** The layer being called. */
let on;
let tickets = 0;

Object.assign(imports.env, {
  page_now: () => performance.now(),
  page_send(side, worker, level, x, y, offset, len) {
    if (on.ordered) return;
    const crew = on.crews[side];
    crew.workers[worker].postMessage({ key: [level, x, y], url: crew.url, offset, len: len >>> 0, slot: side });
  },
  page_parcel_len: (parcel) => on.stage.parcels.get(parcel).length,
  page_parcel_front(parcel) {
    const bytes = on.stage.parcels.get(parcel);
    return bytes.length < 4 ? 0 : Math.min(new DataView(bytes.buffer, bytes.byteOffset).getUint32(0, true), bytes.length);
  },
  page_read_parcel(parcel, at, len) {
    new Uint8Array(memory(), at >>> 0, len >>> 0).set(on.stage.parcels.get(parcel).subarray(0, len >>> 0));
  },
  page_again() { on.wantsAnother = true; },
});

export class TopoLayer {
  /**
   * A layer that draws into the WebGL2 context of `canvas`, the map's. `head` is the start of a pack, at least its
   * header, `url` where the pack is, and `workers` run the tile worker and have been given the module and `head`.
   * `onTile` is called whenever another frame would show more.
   */
  static async create(canvas, head, url, workers, onTile, webgpu = false) {
    if (webgpu) throw Error('This build of the Topo renderer has no WebGPU path');
    const layer = TopoLayer.ahead(head, url, workers);
    try {
      layer.attach(canvas, onTile);
      return layer;
    } catch (err) {
      layer.free();
      throw err;
    }
  }

  /** A layer before there is a canvas. `expect` gets its first tiles on their way, and `attach` completes it. */
  static ahead(head, url, workers) { return new TopoLayer(ask('web_layer_new', head, workers.length), url, workers); }

  /** Use `create` or `ahead`. */
  constructor(handle, url, workers) {
    this.handle = handle;
    /** A trap ends the module's instance, and with it every layer in it. */
    this.home = instance();
    this.stage = new Stage();
    this.onTile = () => {};
    /** What `expect` was last asked, until a frame takes over. */
    this.expected = undefined;
    /** Whether a task is due that gets ready for it, and whether a frame waits for that. */
    this.preparing = false;
    this.awaited = false;
    this.ordered = false;
    this.crews = [];
    this.wantsAnother = false;
    this.failure = undefined;
    this.wishes = { overview: false, localLevels: false, loadAhead: true, maxUpp: 0, singleSampleUpp: 0 };
    this.#hire(url, workers);
  }

  /** Draw into `canvas`, and begin what that takes. The page may do so as soon as it has one, and give `onTile` later. */
  attach(canvas, onTile) {
    if (onTile) this.onTile = onTile;
    if (this.stage.gl || !this.home) return;
    this.stage.open(canvas);
    if (!this.#here()) return;
    call('web_layer_start', this.handle);
    this.#prepare();
  }

  /**
   * Order the tiles of a view, given as to `render`, before it can be drawn. With `ordered`, another layer has sent
   * those orders to the same workers, and this one only counts on the answers.
   */
  expect(width, height, camera, ordered = false) {
    if (!this.#here()) return;
    this.expected = [width, height, camera];
    this.ordered = ordered;
    call('web_layer_expect', this.handle, ...this.expected);
    this.ordered = false;
    this.#prepare();
  }

  /**
   * A second pack, drawn when `set_overview` asks. `workers` are its own, or the main pack's, which then serve both:
   * each has been given this header in slot 1.
   */
  add_overview(head, url, workers) {
    if (this.crews.length > 1) throw Error('The Topo layer already has an overview');
    if (!this.#here()) return;
    const shared = workers === this.crews[0].workers;
    ask('web_layer_add_overview', this.handle, head, shared ? 0 : workers.length);
    this.#hire(url, workers);
  }

  set_overview(on) { this.#wish({ overview: !!on }); }
  /** Whether to show another level of a pack where the right one cannot be had. */
  set_local_levels(on) { this.#wish({ localLevels: !!on }); }
  /** Whether to load tiles before they are needed. */
  set_load_ahead(on) { this.#wish({ loadAhead: !!on }); }
  /** Draw nothing wider than `upp` ground metres a pixel; 0 for no limit. */
  set_max_upp(upp) { this.#wish({ maxUpp: upp }); }
  /** Draw views at or closer than `upp` with one sample a pixel. */
  set_single_sample_upp(upp) { this.#wish({ singleSampleUpp: upp }); }

  drew_overview() { return this.#here() && !!call('web_layer_drew_overview', this.handle); }

  /** `draw`, then `show`. */
  render(width, height, camera, scale) {
    const bits = this.draw(width, height, camera, scale);
    if (bits & 1) this.show();
    return this.failure === undefined ? bits : FAILED;
  }

  /**
   * Draw a frame, to be shown by `show`. It binds framebuffers of its own, so it is best done before the map's.
   * `camera` maps Web Mercator world units to pixels: x = c0 mx + c1 my + c2, y = c3 mx + c4 my + c5. `scale` is the
   * plates' resolution, less than 1 while the map moves. The result is bits: 1 drew, 2 tiles still loading, 4 too wide
   * to draw, 8 for `show` to put in place, 16 failed (see `error`).
   */
  draw(width, height, camera, scale) {
    if (this.expected && this.preparing) {
      // Nothing has been drawn yet, and tasks between frames get to that sooner than frames would.
      this.expected = [width, height, camera];
      this.awaited = true;
      return LOADING;
    }
    this.wantsAnother = false;
    this.expected = undefined;
    const bits = this.#onStage('web_layer_draw', width, height, camera, scale);
    if (this.wantsAnother) this.onTile();
    return bits;
  }

  /** Put the frame drawn last into the framebuffer the map has bound. */
  show() { this.#onStage('web_layer_show'); }

  /** Longitudes and latitudes round the main pack: west, south, east, north. */
  extent() { return this.#doubles('web_layer_extent', 4); }

  backend() { return `Gl on ${this.stage.name}`; }

  /**
   * Look at what `draw` does not wait to hear of: a shader that did not link. For once the first picture is up. The
   * next frame is drawn in full, so that errors of its own can be told.
   */
  check() {
    if (!this.#here() || this.stage.gl.isContextLost()) return;
    call('web_layer_redraw', this.handle);
    const why = this.stage.unlinked();
    if (why) this.#fail(`GPU error: shader: ${why}`);
  }

  /** The last frame, as `TopoLayer.stats` in `layer_facts.blood` lists it. */
  stats() { return this.#doubles('web_layer_stats', 8); }

  /** For an overlay, as `TopoLayer.overlay` lists it. */
  hud() { return this.#doubles('web_layer_overlay', 11); }

  /** As `TopoLayer.counts` lists them. */
  tile_counts() { return Uint32Array.from(this.#doubles('web_layer_counts', 6)); }

  /** Ask again for tiles given up on. */
  retry_failed() { if (this.#here()) call('web_layer_retry', this.handle); }

  /** Whether a view can be drawn (0), is too wide (1) or off the pack (2), its metres a pixel, and the most allowed. */
  view_state(width, height, camera) { return this.#doubles('web_layer_check_view', 3, width, height, camera); }

  /** Why the layer stopped, once it has. */
  error() { return this.failure; }

  free() {
    if (this.#here()) call('web_layer_drop', this.handle);
    this.home = undefined;
    for (const { workers } of this.crews) for (const w of workers) w.onmessage = null;
    this.stage.close();
  }

  #fail(why) { this.failure ??= why; }

  /** Call the module where it may use the canvas's context. */
  #onStage(name, ...args) {
    if (this.failure !== undefined || !this.#here()) return FAILED;
    // The map throws the layer away when it hears that its context is gone. That is no fault to report meanwhile.
    if (this.stage.gl.isContextLost()) return LOADING;
    this.stage.begin();
    try {
      return ask(name, this.handle, ...args);
    } catch (err) {
      // It may go in the middle of a frame too.
      if (this.stage.gl.isContextLost() && !(err instanceof Stopped)) return LOADING;
      this.#fail(err.message);
      return FAILED;
    } finally {
      this.stage.end();
    }
  }

  /** Get ready for the view expected, between the map's frames, a little at a time. */
  #prepare() {
    if (!this.expected || !this.stage.gl || this.preparing) return;
    this.preparing = true;
    soon(() => this.#prepareNow());
  }

  #prepareNow() {
    this.preparing = false;
    if (!this.expected || !this.stage.gl || !this.home) return;
    const began = performance.now(), restore = this.stage.borrow();
    const rest = this.#onStage('web_layer_prepare', ...this.expected, PREPARE_MS);
    restore();
    if (rest !== WORK) {
      if (this.awaited) this.onTile();
      this.awaited = false;
      return;
    }
    // Little done: the browser is still at the programs.
    if (performance.now() - began >= 1) return this.#prepare();
    this.preparing = true;
    setTimeout(() => this.#prepareNow(), 4);
  }

  /** Whether the layer is still in the module, and if so make it the one being called. */
  #here() {
    if (!this.home) return false;
    if (this.home !== instance()) {
      this.home = undefined;
      this.#fail('The Topo module stopped, and this layer with it');
      return false;
    }
    on = this;
    this.stage.enter();
    return true;
  }

  #doubles(name, count, ...args) {
    if (!this.#here()) return new Float64Array(count);
    ask(name, this.handle, ...args);
    return new Float64Array(reply().buffer);
  }

  #wish(change) {
    const w = this.wishes;
    if (Object.entries(change).every(([key, value]) => w[key] === value)) return;
    Object.assign(w, change);
    if (this.#here()) call('web_layer_configure', this.handle, w.overview, w.localLevels, w.loadAhead, w.maxUpp, w.singleSampleUpp);
  }

  #hire(url, workers) {
    const side = this.crews.length;
    this.crews.push({ url, workers });
    // Workers of both packs say whose tile it is.
    workers.forEach((w, i) => { w.onmessage = ({ data }) => this.#receive(data.slot ?? side, i, data); });
  }

  #receive(side, worker, { key, data, error, net }) {
    // Whoever orders ahead for a view may do so for a second pack that this layer has given up on, or not got yet.
    if (!this.crews[side] || !this.#here()) return;
    try {
      if (typeof net?.bytes === 'number') call('web_layer_downloaded', this.handle, side, net.bytes, !!net.cached);
      let ticket = 0;
      if (data instanceof Uint8Array) this.stage.hold(ticket = ++tickets, data, this.crews[side].workers[worker]);
      else console.warn(`tile ${key.join('/')}: ${error}`);
      call('web_layer_receive', this.handle, side, worker, ...key, ticket);
      if (this.expected) {
        call('web_layer_expect', this.handle, ...this.expected);
        this.#prepare();
      }
    } catch (err) {
      this.#fail(err.message);
    }
    // After a failure too: the frame that follows tells the page of it.
    this.onTile();
  }
}
