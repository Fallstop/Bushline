// What the vector Topo layer tells the page about itself.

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
  tiles: { shown: number; loading: number; failed: number; unavailable: number; reduced: boolean };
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

/** Run `f` in a task of its own, before others that wait where the browser can. */
const soon = (f: () => void) => {
  const { scheduler } = globalThis as { scheduler?: { postTask(f: () => void, o: { priority: string }): Promise<void> } };
  if (scheduler?.postTask) void scheduler.postTask(f, { priority: 'user-blocking' });
  else setTimeout(f);
};

/** Reports a new state at once and the same state at most this often while frames draw. */
const STATUS_MS = 250;
/**
 * The page-facing status, sent through `onStatus` on change and while drawing. The page answers the first picture
 * with a good deal of work, so up to then one from inside a frame waits until the frame is done.
 */
export function statusReporter(onStatus: (s: TopoStatus) => void, signal: AbortSignal) {
  let last: TopoStatus | null = null, sent = 0, waiting: TopoStatus | null = null, opened = false;
  const tell = (status: TopoStatus) => {
    try {
      onStatus(status);
      (globalThis as { __topoStatus?: TopoStatus[] }).__topoStatus?.push(status);
    } catch (e) {
      console.error('vector Topo status callback:', e);
    }
  };
  const later = () => {
    const status = waiting;
    waiting = null;
    if (status?.state === 'drawing') opened = true;
    if (status && !signal.aborted) tell(status);
  };
  return (status: TopoStatus, inFrame = false) => {
    const now = performance.now();
    // A last frame that reaches idle may never be followed by another one.
    // Always report changes in usable coverage, pack, and completion. Only
    // sample the frame-rate counters on the slower interval.
    const changed = !last || last.state !== status.state || last.reason !== status.reason || last.backend !== status.backend ||
      last.pack !== status.pack || last.area?.level !== status.area?.level ||
      last.tiles.unavailable !== status.tiles.unavailable || last.tiles.reduced !== status.tiles.reduced ||
      !!last.tiles.shown !== !!status.tiles.shown || (!!last.net?.inflight && !status.net?.inflight);
    if (!changed && now - sent < STATUS_MS) return;
    const next = { ...status, tiles: { ...status.tiles } };
    last = next;
    sent = now;
    if (inFrame && !opened) {
      if (!waiting) soon(later);
      waiting = next;
    } else {
      waiting = null;
      tell(next);
    }
  };
}
