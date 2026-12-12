import type { Map as MlMap } from 'maplibre-gl';
import { useApp } from '../state/store';
import { create } from 'zustand';
import { database, MAP_LAYERS, SHEETS, RevisionChanged } from '../planner/library';
import { issue, type Layer, type Sheet } from './model';

export interface Placement { layer: Sheet; blob?: Blob }
interface Layers {
  rows: Layer[];
  ready: boolean;
  error?: string;
  draft?: Placement;
  problems: Record<string, string>;
}

export const usePersonal = create<Layers>(() => ({ rows: [], ready:false, problems:{} }));

export function problem(id: string, reason?: string) {
  const { problems } = usePersonal.getState();
  if (problems[id] === reason) return;
  const next = { ...problems };
  if (reason) next[id] = reason;
  else delete next[id];
  usePersonal.setState({ problems: next });
}

let generation = 0;
export async function loadLayers() {
  const token = ++generation;
  try {
    const db = await database();
    const rows = await new Promise<Layer[]>((resolve, reject) => {
      const read = db.transaction(MAP_LAYERS).objectStore(MAP_LAYERS).getAll();
      read.onsuccess = () => resolve(read.result);
      read.onerror = () => reject(read.error);
    });
    if (generation !== token) return;
    rows.sort((a,b) => b.created - a.created || a.id.localeCompare(b.id));
    usePersonal.setState(s => s.ready && !s.error && rows.length === s.rows.length &&
      rows.every((r,i) => r.id === s.rows[i].id && r.updated === s.rows[i].updated) ? s :
      { rows, ready:true, error:undefined });
  } catch {
    if (generation === token) usePersonal.setState({ error:'Couldn’t read your layers. Check browser storage.' });
  }
}

export async function loadSheet(id: string) {
  const db = await database();
  return new Promise<Blob>((resolve, reject) => {
    const read = db.transaction(SHEETS).objectStore(SHEETS).get(id);
    read.onsuccess = () => read.result instanceof Blob ? resolve(read.result) : reject(new Error('Missing image'));
    read.onerror = () => reject(read.error);
  });
}

/** The first image and its corners become visible atomically. Re-aligning the
 * original or toggling its visibility touches only the small metadata record. */
export async function writeLayer(layer: Layer, options: { blob?: Blob; remove?: boolean } = {}) {
  const { blob, remove } = options;
  const invalid = issue(layer);
  if (!remove && (invalid || (layer.kind === 'image' && !layer.updated && !blob)))
    throw new Error(invalid || 'Choose a map image.');
  const db = await database();
  let stale = false;
  await new Promise<void>((resolve,reject) => {
    const tx = db.transaction(blob || remove ? [MAP_LAYERS,SHEETS] : MAP_LAYERS, 'readwrite');
    tx.oncomplete = () => resolve();
    tx.onabort = () => reject(tx.error || new Error('Layer update interrupted'));
    const store = tx.objectStore(MAP_LAYERS);
    const read = store.get(layer.id);
    read.onsuccess = () => {
      if ((read.result?.updated ?? 0) !== layer.updated) { stale = true; return; }
      if (remove) {
        store.delete(layer.id);
        tx.objectStore(SHEETS).delete(layer.id);
      } else {
        store.put({ ...layer, name:layer.name.trim(), updated:Math.max(Date.now(),layer.updated+1) });
        if (blob) tx.objectStore(SHEETS).put(blob, layer.id);
      }
    };
  });
  await loadLayers();
  if (stale) throw new RevisionChanged();
  if (remove || !layer.visible) problem(layer.id);
}

export function updateSheet(change: Partial<Sheet>) {
  usePersonal.setState(s => !s.draft ? s : { draft: { ...s.draft, layer: { ...s.draft.layer, ...change } } });
}

/** Keep custom rendering out of the startup path for a map with no extra layers. */
export function attachLayers(map: MlMap) {
  let mounted: (() => void) | undefined;
  let pending = false, closed = false;
  async function check() {
    const { rows, draft } = usePersonal.getState();
    if (pending || mounted || closed || (!draft && !rows.some(r => r.visible))) return;
    pending = true;
    try {
      const { mountLayers } = await import('./render');
      if (!closed) mounted = mountLayers(map);
    } catch {
      if (!closed) usePersonal.setState({ error:'Couldn’t start your map layers. Reopen Bushline to retry.' });
    } finally { pending = false; }
  }
  void check();
  const off = usePersonal.subscribe(check);
  const pages = useApp.subscribe(({stack},old) => {
    if (stack !== old.stack && usePersonal.getState().draft && !stack.some(p => p.page === 'align'))
      usePersonal.setState({draft:undefined});
  });
  return () => { closed = true; off(); pages(); mounted?.(); };
}
