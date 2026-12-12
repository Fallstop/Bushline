import { create } from 'zustand';
import { useApp } from '../state/store';
import type { Preview } from './gpxReader';
import { indexOf, type IndexRow, type Item } from './model';

interface Transfer {
  name: string;
  preview?: Preview;
  rows?: IndexRow[];
  shown?: Item;
  error?: string;
  saving: boolean;
}
export const useTransfer = create<Transfer>(() => ({ name: '', saving: false }));

let worker: Worker | undefined;
let sequence = 0;
export function stopImport() {
  worker?.terminate();
  worker = undefined;
  useTransfer.setState({ name: '', saving: false }, true);
}

export function readFiles(files: FileList) {
  if (!files.length || useTransfer.getState().saving) return;
  stopImport();
  const name = files.length === 1 ? files[0].name : files.length + ' GPX files';
  useTransfer.setState({ name });
  const app = useApp.getState();
  app.open({ page: 'import', sequence: ++sequence }, 'half');
  function fail() {
    stopImport();
    useTransfer.setState({ name, error: 'This browser couldn’t open the selection. Try again with fewer files.' });
  }
  try {
    const current = worker = new Worker(new URL('./gpx.worker.ts', import.meta.url), { type: 'module' });
    current.onmessage = ({ data }: MessageEvent<Preview | { error: string }>) => {
      if (current !== worker) return;
      current.terminate();
      worker = undefined;
      if ('error' in data) useTransfer.setState(data);
      else useTransfer.setState({ preview: data, rows: data.items.map(indexOf), shown: data.items.find((r) => r.type === 'route') ?? data.items[0] });
    };
    current.onerror = current.onmessageerror = () => { if (current === worker) fail(); };
    current.postMessage(Array.from(files));
  } catch { fail(); }
}
