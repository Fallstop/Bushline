import { create } from 'zustand';
import { runsTopo } from '../lib/simd';
import { hasKit } from './kit';
import { addingLayers, areas, checkedAreas, forget, originalArea, readArea, type Area } from './catalog';
import { download, exclusive, type Progress, type Quote } from './download';
import { keepNetwork, keptNetwork, type Pointer } from './networkFile';

interface State {
  list?: Area[];
  network?: Pointer;
  busy?: string;
  progress?: Progress;
  error?: string;
  done?: Area;
}
export const useAreas = create<State>(() => ({}));
let abort: AbortController | undefined;

export const bytesText = (bytes: number) => bytes < 1000 ? bytes+' B' : bytes < 1000000 ?
  Math.ceil(bytes/1000)+' kB' : bytes < 1000000000 ? (bytes/1000000).toFixed(1)+' MB' : (bytes/1000000000).toFixed(2)+' GB';
export const pausedMessage = 'Download paused. You can resume it from Offline maps.';
export function errorText(error: unknown) {
  if (error instanceof DOMException && error.name === 'QuotaExceededError') return 'This browser is out of storage. Free up some space and resume.';
  if (error instanceof DOMException && error.name === 'AbortError') return pausedMessage;
  if (error instanceof TypeError || (error instanceof DOMException && error.name === 'TimeoutError'))
    return 'Couldn’t reach the map service. Check your connection and try again.';
  // Without WebAssembly at all, its very name is unknown.
  if (!runsTopo() && (error instanceof ReferenceError || error instanceof WebAssembly.CompileError))
    return 'This browser cannot draw Topo, so it cannot save it.';
  return error instanceof Error ? error.message : 'Couldn’t save offline data.';
}

let token = 0;
export async function inventory() {
  const version = ++token;
  try {
    const entries = await areas();
    // A partial eviction is a resumable map, never a promise of availability.
    const kit = entries.some((a) => a.complete) && await hasKit();
    const list = await checkedAreas(entries, kit);
    const network = await keptNetwork().catch(() => undefined);
    if (version === token) useAreas.setState({ list, network });
  } catch {
    if (version === token) useAreas.setState({ list: [], error: 'Offline storage isn’t available in this browser.' });
  }
}

async function run(id: string, job: () => Promise<Area | undefined>) {
  if (useAreas.getState().busy) return;
  useAreas.setState({ busy: id, progress: undefined, error: undefined, done: undefined });
  try {
    const result = await exclusive(job);
    useAreas.setState({ done: result });
  } catch (e) { useAreas.setState({ error: errorText(e) }); }
  finally {
    abort = undefined;
    await inventory();
    useAreas.setState({ busy: undefined, progress: undefined });
  }
}

export function saveMap(q: Quote, withNetwork: boolean) {
  return run(q.area.id, async () => {
    abort = new AbortController();
    // Another tab might already have finished the same map.
    const stored = await readArea(q.area.id);
    if (stored && stored.updated > q.area.updated && stored.complete) return stored;
    const plan = stored ? { ...q, area:addingLayers(stored,q.area) } : q;
    return download(plan,withNetwork,abort,(progress) => useAreas.setState({ progress }));
  });
}
export function pauseMap() { abort?.abort(); }
export function deleteMap(area: Area, discardAdditions = false) {
  return run(area.id,async () => {
    const current = await readArea(area.id);
    if (!current) return;
    const original = discardAdditions ? originalArea(current) : undefined;
    if (current.updated !== area.updated || (discardAdditions && !original))
      throw Error('This map changed. Reopen it to see the latest version.');
    await forget(current,original);
    return original;
  });
}
export function storeNetwork(pointer: Pointer) {
  return run('network',async () => {
    abort = new AbortController();
    useAreas.setState({ progress: { name: 'New Zealand', phase: 'Saving paths & roads', done: 0, total: pointer.bytes } });
    await keepNetwork(pointer,abort.signal);
    return undefined;
  });
}
export function removeNetwork() {
  return run('network',async () => { await keepNetwork(); return undefined; });
}
