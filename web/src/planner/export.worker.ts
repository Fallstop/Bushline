/// <reference lib="webworker" />
import { exportArchive } from './gpxArchive';
import { openItem } from './libraryDb';
import type { IndexRow } from './model';

export type ExportUpdate = { saved: number } | { archive: Blob } | { error: string };

const ctx = self as unknown as DedicatedWorkerGlobalScope;
ctx.onmessage = async ({ data: rows }: MessageEvent<IndexRow[]>) => {
  try {
    const archive = await exportArchive(rows,openItem,saved => ctx.postMessage({ saved }));
    ctx.postMessage({ archive });
  } catch (e) {
    ctx.postMessage({ error: e instanceof RangeError ? e.message : 'Couldn’t read every item. Reopen the Library and try again.' });
  }
};
