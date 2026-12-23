// The vector Topo tile workers. index.html carries a copy of this (vite.config.ts puts it there) and
// starts them before the app's code has come, so this file imports nothing.

/** The view the map opens at. */
export interface FirstView {
  zoom: number;
  /** Longitude, latitude. */
  center: [number, number];
  bearing: number;
  /** The drawing buffer's size, and its pixels to a CSS pixel. */
  width: number;
  height: number;
  scale: number;
  /** Whether it is the overview pack's. */
  overview: boolean;
}

export interface Crew {
  workers: Worker[];
  /**
   * To the first worker, which compiles the module, fetches the packs' headers and hands both to the
   * others and to the page (topoLead.ts): the page's own thread is busy starting the app, and each
   * step taken there waits for its turn.
   */
  lead: MessagePort;
  view?: FirstView;
  /** Tiles that came before there was a layer to take them. */
  early: { worker: Worker; event: MessageEvent }[];
  /** Slots whose pack the lead worker has been told of. */
  told: boolean[];
  /** Whether one of them has stopped. */
  failed: boolean;
}

export function startCrew(script: string, wasm: string, view?: FirstView): Crew {
  const count = Math.max(2, Math.min(4, (navigator.hardwareConcurrency || 4) - 1));
  const workers = Array.from({ length: count }, () => new Worker(script, { type: 'module' }));
  const { port1: lead, port2: page } = new MessageChannel();
  const crew: Crew = { workers, lead, view, early: [], told: [], failed: false };
  for (const worker of workers) {
    worker.onmessage = (event) => crew.early.push({ worker, event });
    const failed = (event: Event) => {
      event.preventDefault();
      crew.failed = true;
    };
    worker.addEventListener('error', failed);
    worker.addEventListener('messageerror', failed);
  }
  const ports = workers.slice(1).map((worker) => {
    const { port1, port2 } = new MessageChannel();
    worker.postMessage({ type: 'crew', port: port2 }, [port2]);
    return port1;
  });
  workers[0].postMessage({ type: 'lead', wasm: new URL(wasm, location.href).href, page, crew: ports, view }, [page, ...ports]);
  return crew;
}
