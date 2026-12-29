// Types for the browser modules of ../toporender/blood, which scripts/build-topo.sh builds.
// The renderer: blood/web.
declare module '*/topo/pkg/topo_web.js' {
  export default function init(options?: { module_or_path?: WebAssembly.Module | string | URL }): Promise<void>;
  export function trip_outline(coordinates: Float64Array): Float64Array;
  export function tiles_under(head: Uint8Array, outline: Float64Array): Float64Array;
  export function tiles_in(head: Uint8Array, west: number, south: number, east: number, north: number): Float64Array;
  export function valid_index(head: Uint8Array): boolean;
  /** `slot` is 0, the default, for the main pack and 1 for the overview. */
  export function worker_init(head: Uint8Array, slot?: number): void;
  export function worker_check(block: Uint8Array): boolean;
  export function worker_prepare(level: number, tx: number, ty: number, block: Uint8Array, slot?: number): Uint8Array;
  export class TopoLayer {
    /** A layer without a canvas yet: it can be told which view to expect, and nothing is drawn before `attach`. */
    constructor(head: Uint8Array, url: string, workers: Worker[]);
    expect(width: number, height: number, camera: Float64Array, ordered?: boolean): void;
    attach(canvas: HTMLCanvasElement, onTile?: () => void): void;
    /** All of a frame but its last step, `show`. It comes before the map's own framebuffer is bound. */
    draw(width: number, height: number, camera: Float64Array, scale: number): number;
    show(): void;
    extent(): Float64Array;
    backend(): string;
    tile_counts(): Uint32Array;
    retry_failed(): void;
    stats(): Float64Array;
    view_state(width: number, height: number, camera: Float64Array): Float64Array;
    /** Looks at what drawing does not wait to hear of; `error` then says. */
    check(): void;
    error(): string | undefined;
    set_single_sample_upp(upp: number): void;
    hud(): Float64Array;
    add_overview(head: Uint8Array, url: string): void;
    set_overview(on: boolean): void;
    drew_overview(): boolean;
    set_max_upp(upp: number): void;
    set_load_ahead(on: boolean): void;
    set_local_levels(on: boolean): void;
    free(): void;
  }
}

// Routing: blood/net/web.
declare module '*/topo/pkg/topo_net_web.js' {
  export default function init(options?: { module_or_path?: WebAssembly.Module | string | URL }): Promise<void>;
  export class WalkSession {
    constructor(header: Uint8Array);
    snap(lon: number, lat: number, radius: number): Uint8Array;
    begin(fromLon: number, fromLat: number, toLon: number, toLat: number): void;
    insert(tile: number, block: Uint8Array): void;
    step(): Uint8Array | undefined;
    free(): void;
  }
}

// The zstd decoder: blood/web/unpack.
declare module '*/topo/pkg/topo_unpack.js' {
  /** Fetch the module ahead of need, or take it as bytes. */
  export function load(given?: URL | Uint8Array<ArrayBuffer>): Promise<WebAssembly.Module>;
  /** The file in a zstd frame, which must have `size` bytes. */
  export function unpack(frame: Uint8Array, size: number): Promise<ArrayBuffer>;
}
