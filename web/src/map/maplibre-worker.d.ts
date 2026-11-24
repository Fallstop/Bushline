declare module 'maplibre-gl/dist/maplibre-gl-worker.mjs' {
  /** MapLibre's worker-side class; the module makes one as `self.worker` when it loads in a worker. */
  const Worker: new (self: unknown) => object;
  export default Worker;
}
