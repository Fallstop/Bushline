import { create } from 'zustand';
import { indexOf, type IndexRow, type Item, type Place, type Track } from './model.ts';
import { CATALOG, LINES, database } from './libraryDb.ts';
export { CATALOG, LINES, JOURNAL, MAP_LAYERS, SHEETS, database, unpack, openItem } from './libraryDb.ts';

export const newId = () => [...crypto.getRandomValues(new Uint32Array(4))].map((n) => n.toString(16).padStart(8, '0')).join('');
const byDate = (a: IndexRow, b: IndexRow) => b.updated - a.updated;

export interface Shelf { rows: IndexRow[]; error?: string; ready: boolean; opened?: Track }
export const useLibrary = create<Shelf>(() => ({ rows: [], ready: false }));
let refresh = 0;

export async function loadIndex() {
  const token = ++refresh;
  try {
    const db = await database();
    const rows = await new Promise<IndexRow[]>((resolve, reject) => {
      const read = db.transaction(CATALOG).objectStore(CATALOG).getAll();
      read.onsuccess = () => resolve(read.result);
      read.onerror = () => reject(read.error);
    });
    if (token !== refresh) return;
    rows.sort(byDate);
    useLibrary.setState((s) => {
      // A focus event need not rebuild every pin. The revision changes for edits to
      // either the index or its separate geometry record.
      if (s.ready && !s.error && rows.length === s.rows.length &&
          rows.every((r,i) => r.id === s.rows[i].id && r.updated === s.rows[i].updated)) return s;
      const opened = s.opened;
      const current = opened && rows.some((r) => r.id === opened.id && r.updated === opened.updated);
      return { rows, ready: true, error: undefined, opened: current ? opened : undefined };
    });
  } catch {
    if (token === refresh) useLibrary.setState({ ready: true, error: 'Can’t open the Library. Check this browser’s storage settings.' });
  }
}

// Index and shape are one transaction, so an interrupted save never leaves a partial entry.
type Revision = Pick<IndexRow, 'id' | 'updated'>;
async function change(write: (catalog: IDBObjectStore, lines: IDBObjectStore) => void, expected?: Revision) {
  const db = await database();
  let stale = false;
  await new Promise<void>((resolve, reject) => {
    const tx = db.transaction([CATALOG, LINES], 'readwrite');
    tx.oncomplete = () => resolve();
    tx.onabort = () => reject(tx.error || new Error('Save interrupted'));
    const catalog = tx.objectStore(CATALOG);
    const apply = () => {
      try { write(catalog, tx.objectStore(LINES)); }
      catch (e) { tx.abort(); reject(e); }
    };
    if (!expected) return apply();
    // A different tab can edit or delete the item even while a confirmation is open.
    const read = catalog.get(expected.id);
    read.onsuccess = () => {
      if (read.result?.updated !== expected.updated) stale = true;
      else apply();
    };
  });
  await loadIndex();
  if (stale) throw new RevisionChanged();
}

export async function pack(track: Track) {
  const blob = new Blob([JSON.stringify(track)], { type: 'application/json' });
  if (blob.size < 2048 || typeof CompressionStream === 'undefined' || typeof DecompressionStream === 'undefined') return blob;
  const data = blob.stream().pipeThrough(new CompressionStream('gzip'));
  return new Response(data, { headers: { 'content-type': 'application/gzip' } }).blob();
}

export class RevisionChanged extends Error {}

export async function saveItems(items: Item[], baseUpdated?: number) {
  const shapes = new Map<string, Blob>();
  for (const item of items) if (item.type === 'route') shapes.set(item.id, await pack(item));
  const rows = items.map(indexOf);
  await change((catalog, lines) => {
    for (const item of rows) catalog.put(item);
    for (const [key, value] of shapes) lines.put(value, key);
  }, baseUpdated === undefined ? undefined : { id: rows[0].id, updated: baseUpdated });
}

export async function removeItem(row: Revision) {
  await change((catalog, lines) => { catalog.delete(row.id); lines.delete(row.id); }, row);
}

export async function editItem(row: IndexRow, name: string, note?: string) {
  const next = { ...row, name: name.trim(), updated: Math.max(row.updated + 1, Date.now()) };
  if (next.type === 'place' && note !== undefined) next.note = note.trim();
  await change((catalog) => catalog.put(next), row);
}

export function placeRow(id: string, rows = useLibrary.getState().rows): Place | undefined {
  return rows.find((r): r is Place => r.id === id && r.type === 'place');
}
