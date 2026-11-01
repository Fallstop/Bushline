import type { App } from '../app';
import { sourceTitle } from '../data/format';
import type { DecodeRun } from './method';

const median = (xs: number[]) => {
  const s = [...xs].sort((a, b) => a - b);
  const m = s.length >> 1;
  return s.length % 2 ? s[m] : (s[m - 1] + s[m]) / 2;
};

/** Time createImageBitmap on already-fetched tiles. Device-specific; never stored. */
export async function measureDecode(app: App): Promise<DecodeRun[]> {
  const out: DecodeRun[] = [];
  if (typeof createImageBitmap !== 'function') {
    return [{ label: 'Unavailable:', text: 'this browser has no createImageBitmap.' }];
  }
  for (const side of ['a', 'b'] as const) {
    const label = `${side.toUpperCase()} · ${sourceTitle(app.source(side))}:`;
    const tiles = app.store.readyBlobs(side, 6);
    if (!tiles.length) {
      out.push({ label, text: 'no loaded tiles yet. Wait for the imagery on this side to finish loading.' });
      continue;
    }
    const perTile: number[] = [], perMp: number[] = [];
    let dims = '';
    try {
      for (const t of tiles) {
        for (let i = 0; i < 3; i++) {
          const t0 = performance.now();
          const bmp = await createImageBitmap(t.blob!);
          const ms = performance.now() - t0;
          perTile.push(ms);
          perMp.push(ms / ((bmp.width * bmp.height) / 1e6));
          dims = `${bmp.width}×${bmp.height}`;
          bmp.close();
        }
      }
      out.push({ label, text: `median ${median(perTile).toFixed(1)} ms per ${dims} tile, ${median(perMp).toFixed(1)} ms per megapixel (${tiles.length} tiles × 3 runs).` });
    } catch (e) {
      out.push({ label, text: `this browser could not decode these tiles (${e instanceof Error ? e.message : String(e)}).` });
    }
  }
  return out;
}
