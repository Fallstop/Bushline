import type { IndexRow, Track } from './model.ts';

/** A small index drives the shelf, search and pins. Never read every track just to draw the map. */
export const CATALOG = 'entries', LINES = 'lines', JOURNAL = 'walk';
export const MAP_LAYERS = 'layers', SHEETS = 'images';
let pending: Promise<IDBDatabase> | undefined;
export function database() {
  if (pending) return pending;
  pending = new Promise<IDBDatabase>((resolve, reject) => {
    const open = indexedDB.open('bushline-library', 3);
    open.onupgradeneeded = ({ oldVersion }) => {
      if (oldVersion < 1) {
        open.result.createObjectStore(CATALOG, { keyPath: 'id' });
        open.result.createObjectStore(LINES);
      }
      if (oldVersion < 2) open.result.createObjectStore(JOURNAL);
      if (oldVersion < 3) {
        open.result.createObjectStore(MAP_LAYERS, { keyPath:'id' });
        open.result.createObjectStore(SHEETS);
      }
    };
    open.onerror = () => reject(open.error);
    open.onblocked = () => reject(new Error('Another Bushline tab is using this Library'));
    open.onsuccess = () => {
      const db = open.result;
      db.onversionchange = () => { db.close(); pending = undefined; };
      db.onclose = () => { pending = undefined; };
      resolve(db);
    };
  }).catch((e) => { pending = undefined; throw e; });
  return pending;
}

export async function unpack(blob: Blob): Promise<Track> {
  const file = blob.type === 'application/gzip' ? new Response(blob.stream().pipeThrough(new DecompressionStream('gzip'))) : blob;
  const track = JSON.parse(await file.text()) as Track;
  if (track.type !== 'route' || !track.legs?.length || !track.points?.length) throw new Error('Unreadable route');
  return track;
}

/** Open only a selected shape. Its name and edit date are authoritative in the index. */
export async function openItem(id: string): Promise<Track> {
  const db = await database();
  const tx = db.transaction([CATALOG, LINES]);
  const meta = tx.objectStore(CATALOG).get(id);
  const shape = tx.objectStore(LINES).get(id);
  await new Promise<void>((resolve, reject) => { tx.oncomplete = () => resolve(); tx.onabort = () => reject(tx.error); });
  const entry = meta.result as IndexRow | undefined;
  if (!shape.result || entry?.type !== 'route') throw new Error('Route is missing');
  const track = await unpack(shape.result);
  if (track.id !== id) throw new Error('Wrong route');
  return { ...track, name: entry.name, updated: entry.updated };
}
