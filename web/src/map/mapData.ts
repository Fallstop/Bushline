// When the DOC layers and the place names download, relative to the basemap.

import type * as api from '../lib/api';
import { loadData, wantGuide, wantPlaces, watchLiveAlerts, whenWanted } from '../lib/data';
import { linkIsSlow } from '../lib/link';
import type { DocKind } from '../lib/types';
import { useApp } from '../state/store';
import { opensOnVector, references, useMap, type Reference } from './mapState';

let retryFailed: ((only?: Reference) => void) | undefined;

/** Retry just the missing data while retaining the current map, search and trip. */
export function retryData(only?: Reference) {
  if (!retryFailed) return false;
  retryFailed(only);
  return true;
}

/**
 * DOC and place names load in a worker while the map starts. `layer` takes each DOC layer for the
 * map; `docSettled` runs once DOC is in, has failed, or there is none. Resolves the returned
 * promise once vector Topo may fetch ahead of need: at once, except on a slow link.
 */
export function startData(release: api.Release, layer: (kind: DocKind | null) => void, docSettled: () => void): Promise<void> {
  let background: Promise<void> = Promise.resolve();
  const doc = release.datasets?.find((d) => d.id === 'doc');
  const places = release.datasets?.find((d) => d.id === 'places');
  const guide = release.datasets?.find((d) => d.id === 'doc-guide');
  if (guide) watchLiveAlerts();
  const sources = { doc, places, 'doc-guide': guide };
  const initial = { ...useMap.getState().availability };
  for (const id of references) initial[id] = sources[id] ? 'loading' : 'absent';
  useMap.setState({ availability: initial });

  let workerLost = false;
  function request(ids: readonly Reference[]) {
    loadData(
      {
        doc: ids.includes('doc') ? doc : undefined,
        places: ids.includes('places') ? places : undefined,
        guide: ids.includes('doc-guide') ? guide : undefined,
      },
      {
        layer,
        dataset: (info) => {
          useMap.setState((s) => ({
            datasets: [...s.datasets.filter((d) => d.id !== info.id), info],
            availability: { ...s.availability, [info.id]: 'ready' },
          }));
          if (info.id === 'doc') docSettled();
        },
        lost: (message) => {
          console.warn('Map data unavailable',message);
          workerLost = true;
          const availability = { ...useMap.getState().availability };
          for (const id of references) if (sources[id]) availability[id] = 'failed';
          useMap.setState({ datasets:[], availability });
          layer(null);
          docSettled();
        },
        error: (id, message) => {
          console.warn('Cannot load', id, message);
          useMap.setState(s => ({ availability: { ...s.availability, [id]: 'failed' } }));
          if (id === 'doc') docSettled();
        },
      },
    );
  }

  retryFailed = (only) => {
    const availability = { ...useMap.getState().availability };
    const ids = references.filter(id => (workerLost || !only || id === only) && availability[id] === 'failed');
    if (!ids.length) return;
    workerLost = false;
    for (const id of ids) availability[id] = 'loading';
    useMap.setState({ availability });
    request(ids);
  };
  window.addEventListener('online', () => retryFailed?.());

  let loading = false;
  const load = () => {
    if (loading) return;
    loading = true;
    request(references);
  };
  // On a slow link DOC's megabyte and a half would share it with the basemap (vector Topo's
  // renderer and first tiles, or OpenStreetMap's tiles, type and relief), so it follows the
  // basemap's first view. A search or a shared DOC page releases the hold.
  const slow = linkIsSlow();
  // For the benchmark, and anyone reading a trace.
  performance.mark(slow ? 'link-slow' : 'link-fast');
  if (slow) {
    afterBasemap(load, 15000);
    // A search cannot wait for the basemap.
    whenWanted(load);
    // And vector Topo's guesses at what comes next follow DOC.
    if (doc) background = new Promise((resolve) => {
      const stop = useMap.subscribe((s) => s.availability.doc !== 'loading' && done());
      const t = setTimeout(done, 30000);
      function done() {
        clearTimeout(t);
        stop();
        resolve();
      }
    });
  } else load();
  if (!doc) docSettled();
  // Place names (a megabyte, only for search) and the DOC guide (three, for pages and search) wait for
  // the basemap on any link; search and a DOC page ask for them at once.
  afterBasemap(wantPlaces, 20000);
  afterBasemap(wantGuide, 20000);
  return background;
}

/**
 * Run `go` once the basemap has its first view in, or after `timeout` ms. Opening on vector Topo
 * that is its first complete view (or that it cannot draw one, or is no longer the basemap);
 * opening on anything else, the map's own tiles having loaded. Without a map there is nothing to wait for.
 */
function afterBasemap(go: () => void, timeout: number) {
  const vector = opensOnVector();
  const settled = () => {
    const { topoStatus: s, topoError, ready, error } = useMap.getState();
    if (error) return true;
    if (!vector) return ready;
    return !!topoError || (s != null && s.state !== 'starting' && s.state !== 'loading') || useApp.getState().basemap !== 'topo';
  };
  if (settled()) return go();
  let ran = false;
  const done = () => {
    if (ran) return;
    ran = true;
    clearTimeout(t);
    stop.forEach((f) => f());
    go();
  };
  const stop = [useMap.subscribe(() => settled() && done()), useApp.subscribe(() => settled() && done())];
  const t = setTimeout(done, timeout);
}
