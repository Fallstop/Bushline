// Types for the wasm-bindgen output of toporender/crates/topo-web (built by scripts/build-topo.sh).
declare module '*/topo/pkg/topo_web.js' {
  export default function init(options?: { module_or_path?: WebAssembly.Module | string | URL }): Promise<unknown>;
  export function trip_outline(coordinates: Float64Array): Float64Array;
  export function tiles_under(head: Uint8Array, outline: Float64Array): Float64Array;
  export function tiles_in(head: Uint8Array, west: number, south: number, east: number, north: number): Float64Array;
  export function valid_index(head: Uint8Array): boolean;
  export function worker_init(head: Uint8Array): void;
  export function worker_check(block: Uint8Array): boolean;
  export function worker_prepare(level: number, tx: number, ty: number, block: Uint8Array): Uint8Array;
  export class TopoLayer {
    static create(canvas: HTMLCanvasElement, head: Uint8Array, url: string, workers: Worker[], onTile: () => void, webgpu: boolean): Promise<TopoLayer>;
    render(width: number, height: number, camera: Float64Array, scale: number): number;
    extent(): Float64Array;
    backend(): string;
    tile_counts(): Uint32Array;
    retry_failed(): void;
    free(): void;
  }
}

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
