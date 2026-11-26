// When the DOC layers and the place names download, relative to the basemap.

import type * as api from '../lib/api';
import { loadData, wantGuide, wantPlaces, watchLiveAlerts, whenWanted } from '../lib/data';
import { linkIsSlow } from '../lib/link';
import type { DocKind } from '../lib/types';
import { useApp } from '../state/store';
import { opensOnVector, useMap } from './mapState';

/**
 * DOC and place names load in a worker while the map starts. `layer` takes each DOC layer for the
 * map; `docSettled` runs once DOC is in, has failed, or there is none. Resolves the returned
 * promise once vector Topo may fetch ahead of need: at once, except on a slow link.
 */
export function startData(release: api.Release, layer: (kind: DocKind, data: Blob) => void, docSettled: () => void): Promise<void> {
  let background: Promise<void> = Promise.resolve();
  const doc = release.datasets?.find((d) => d.id === 'doc');
  const places = release.datasets?.find((d) => d.id === 'places');
  const guide = release.datasets?.find((d) => d.id === 'doc-guide');
  if (guide) watchLiveAlerts();
  let loading = false;
  const load = () => {
    if (loading) return;
    loading = true;
    loadData(
        { doc, places, guide },
        {
          layer,
          dataset: (info) => {
            useMap.setState((s) => ({ datasets: [...s.datasets.filter((d) => d.id !== info.id), info] }));
            if (info.id === 'doc') docSettled();
          },
          error: (message) => {
            console.error('data', message);
            useMap.setState({ dataDone: true });
            docSettled();
          },
          loaded: () => {
            console.info('DOC data, guide and place names loaded');
            useMap.setState({ dataDone: true });
          },
        },
    );
  };
  // On a slow link DOC's megabyte and a half would share it with the basemap (vector Topo's
  // renderer and first tiles, or OpenStreetMap's tiles, type and relief), so it follows the
  // basemap's first view, unless the visit is for a DOC page (a shared ?doc= link).
  const slow = linkIsSlow();
  // For the benchmark, and anyone reading a trace.
  performance.mark(slow ? 'link-slow' : 'link-fast');
  const basemapFirst = slow && !new URLSearchParams(location.search).has('doc');
  if (basemapFirst) {
    afterBasemap(load, 15000);
    // A search cannot wait for the basemap.
    whenWanted(load);
    // And vector Topo's guesses at what comes next follow DOC.
    background = new Promise((resolve) => {
      const stop = useMap.subscribe((s) => (s.dataDone || s.datasets.some((d) => d.id === 'doc')) && done());
      const t = setTimeout(done, 30000);
      function done() {
        clearTimeout(t);
        stop();
        resolve();
      }
    });
  } else load();
  if (!doc) docSettled();
  // Place names (a megabyte, only for search) and the DOC guide (two, for pages and search) wait for
  // the basemap on any link; search and a DOC page ask for them at once.
  if (opensOnVector()) {
    afterBasemap(wantPlaces, 20000);
    afterBasemap(wantGuide, 20000);
  } else {
    wantPlaces();
    wantGuide();
  }
  return background;
}

/**
 * Run `go` once the basemap has its first view in, or after `timeout` ms. Opening on vector Topo
 * that is its first complete view (or that it cannot draw one, or is no longer the basemap);
 * opening on anything else, the map's own tiles having loaded.
 */
function afterBasemap(go: () => void, timeout: number) {
  const vector = opensOnVector();
  const settled = () => {
    const { topoStatus: s, topoError, ready } = useMap.getState();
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
