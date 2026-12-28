// Types for the wasm-bindgen output of toporender/crates/topo-web (built by scripts/build-topo.sh).
declare module '*/topo/pkg/topo_web.js' {
  export default function init(options?: { module_or_path?: WebAssembly.Module | string | URL }): Promise<unknown>;
  export function trip_outline(coordinates: Float64Array): Float64Array;
  export function tiles_under(head: Uint8Array, outline: Float64Array): Float64Array;
  export function tiles_in(head: Uint8Array, west: number, south: number, east: number, north: number): Float64Array;
  export function valid_index(head: Uint8Array): boolean;
  export function worker_init(head: Uint8Array, slot?: number): void;
  export function worker_check(block: Uint8Array): boolean;
  export function worker_prepare(level: number, tx: number, ty: number, block: Uint8Array, slot?: number): Uint8Array;
  export class TopoLayer {
    static create(canvas: HTMLCanvasElement, head: Uint8Array, url: string, workers: Worker[], onTile: () => void, webgpu: boolean): Promise<TopoLayer>;
    render(width: number, height: number, camera: Float64Array, scale: number): number;
    extent(): Float64Array;
    backend(): string;
    tile_counts(): Uint32Array;
    retry_failed(): void;
    stats(): Float64Array;
    view_state(width: number, height: number, camera: Float64Array): Float64Array;
    error(): string | undefined;
    set_single_sample_upp(upp: number): void;
    hud(): Float64Array;
    add_overview(head: Uint8Array, url: string, workers: Worker[]): void;
    set_overview(on: boolean): void;
    drew_overview(): boolean;
    set_max_upp(upp: number): void;
    set_load_ahead(on: boolean): void;
    set_local_levels(on: boolean): void;
    free(): void;

    // Only in the Blood module (../toporender/blood).
    /** A layer without a canvas yet: it is told which view to expect, and nothing is drawn before `attach`. */
    static ahead?(head: Uint8Array, url: string, workers: Worker[]): TopoLayer;
    expect?(width: number, height: number, camera: Float64Array, ordered?: boolean): void;
    attach?(canvas: HTMLCanvasElement, onTile?: () => void): void;
    /** `render` in two steps: all but the last before the map's own framebuffer is bound. */
    draw?(width: number, height: number, camera: Float64Array, scale: number): number;
    show?(): void;
    /** Looks at what drawing does not wait to hear of; `error` then says. */
    check?(): void;
  }
}

// Routing: ../toporender/blood/net/web, built by the same script.
declare module '*/topo/pkg/topo_net_web.js' {
  export default function init(options?: { module_or_path?: WebAssembly.Module | string | URL }): Promise<unknown>;
  export class WalkSession {
    constructor(header: Uint8Array);
    snap(lon: number, lat: number, radius: number): Uint8Array;
    begin(fromLon: number, fromLat: number, toLon: number, toLat: number): void;
    insert(tile: number, block: Uint8Array): void;
    step(): Uint8Array | undefined;
    free(): void;
  }
}
