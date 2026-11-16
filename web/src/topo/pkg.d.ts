// Types for the wasm-bindgen output of toporender/crates/topo-web (built by scripts/build-topo.sh).
declare module '*/topo/pkg/topo_web.js' {
  export default function init(options?: { module_or_path?: WebAssembly.Module | string | URL }): Promise<unknown>;
  export function worker_init(head: Uint8Array): void;
  export function worker_prepare(level: number, tx: number, ty: number, block: Uint8Array): Uint8Array;
  export class TopoLayer {
    static create(canvas: HTMLCanvasElement, head: Uint8Array, url: string, workers: Worker[], onTile: () => void, webgpu: boolean): Promise<TopoLayer>;
    render(width: number, height: number, camera: Float64Array, scale: number): number;
    extent(): Float64Array;
    backend(): string;
    tile_counts(): Uint32Array;
    free(): void;
  }
}
