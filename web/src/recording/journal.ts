import { CATALOG, database, JOURNAL, LINES, loadIndex, pack, RevisionChanged } from '../planner/library.ts';
import { indexOf } from '../planner/model.ts';
import { asTrack, pageIndex, type Head } from './trail.ts';

const META = 'head';
export async function readJournal(lines = false) {
  const db = await database();
  const tx = db.transaction(JOURNAL);
  const store = tx.objectStore(JOURNAL);
  const meta = store.get(META);
  const pages = lines ? store.getAll(IDBKeyRange.bound(0, Number.MAX_SAFE_INTEGER)) : undefined;
  await new Promise<void>((resolve, reject) => { tx.oncomplete = () => resolve(); tx.onabort = () => reject(tx.error); });
  return { head: meta.result as Head | undefined, pages: (pages?.result ?? []) as Float64Array[] };
}

// Always re-check in the same read/write transaction. A stale/recovered tab can't
// erase a newer walk, append an old tail or save the same walk a second time.
async function mutate(expected: Head | undefined, write: (journal: IDBObjectStore) => void, finish = false) {
  const db = await database();
  await new Promise<void>((resolve, reject) => {
    const tx = db.transaction(finish ? [JOURNAL, CATALOG, LINES] : JOURNAL, 'readwrite');
    tx.oncomplete = () => resolve();
    tx.onabort = () => reject(tx.error ?? new Error('Interrupted walk update'));
    const journal = tx.objectStore(JOURNAL);
    const check = journal.get(META);
    check.onsuccess = () => {
      const before: Head | undefined = check.result;
      if (before?.id !== expected?.id || before?.revision !== expected?.revision) {
        reject(new RevisionChanged());
        return;
      }
      try { write(journal); }
      catch (e) { tx.abort(); reject(e); }
    };
  });
}

export function commit(expected: Head | undefined, head: Head, page?: Float64Array) {
  return mutate(expected, (store) => {
    store.put(head, META);
    if (page) store.put(page, pageIndex(head.fixes));
  });
}

export function discard(head: Head) {
  return mutate(head, (store) => store.clear());
}

export async function finish(head: Head, name: string) {
  const saved = await readJournal(true);
  if (head.id !== saved.head?.id || head.revision !== saved.head.revision) throw new RevisionChanged();
  const track = asTrack(head, saved.pages, name, Date.now());
  const row = indexOf(track);
  const shape = await pack(track);
  await mutate(head, (store) => {
    store.transaction.objectStore(CATALOG).add(row);
    store.transaction.objectStore(LINES).add(shape, track.id);
    store.clear();
  }, true);
  await loadIndex();
  return row;
}
