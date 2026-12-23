// What the first tile worker does for the others before the page has a layer: it compiles the
// renderer, fetches the packs' headers, and orders the tiles of the view the map opens at.

import init, { TopoLayer } from '../topo/pkg/topo_web.js';
import { packHead } from './packHead';
import type { TopoPointer } from './topoBoot';
import type { FirstView } from './topoCrew';

/** `page` brings pointers of packs to open, `{ slot, pointer }`, and takes a `LeadReport` for each thing done. */
interface LeadOrder { wasm: string; page: MessagePort; crew: MessagePort[]; view?: FirstView }

export type LeadReport =
  | { module: WebAssembly.Module }
  | { slot: number; head: Uint8Array<ArrayBuffer> }
  | { ordered: boolean }
  /** Without a slot it is the module that failed. */
  | { slot?: number; error: string };

const why = (e: unknown) => String((e as Error)?.message ?? e);

/** `work` is this worker's own part, as the messages to the others are theirs. */
export function lead({ wasm, page, crew, view }: LeadOrder, work: (message: unknown) => void) {
  const tell = [work, ...crew.map((port) => (message: unknown) => port.postMessage(message))];
  const report = (r: LeadReport) => page.postMessage(r);
  const module = WebAssembly.compileStreaming(fetch(wasm));
  module.then((m) => {
    for (const t of tell) t({ type: 'module', module: m });
    report({ module: m });
  }, (e) => report({ error: why(e) }));

  const packs: ({ url: string; head: Uint8Array<ArrayBuffer> } | undefined)[] = [];
  page.onmessage = async ({ data: { slot, pointer } }: MessageEvent<{ slot: 0 | 1; pointer: TopoPointer }>) => {
    let head: Uint8Array<ArrayBuffer>;
    try {
      head = await packHead(pointer);
    } catch (e) {
      return report({ slot, error: why(e) });
    }
    // A module whose workers serve one pack each gets others for the overview.
    if (slot === 0 || TopoLayer.ahead) for (const t of tell) t({ type: 'pack', slot, head });
    report({ slot, head });
    packs[slot] = { url: pointer.url, head };
    if (view && packs[0] && (!view.overview || packs[1])) {
      const first = view;
      view = undefined;
      report({ ordered: await module.then((m) => order(m, first)).catch(() => false) });
    }
  };

  /** Order as a layer on the page will by itself, so that it can tell what has been. */
  async function order(m: WebAssembly.Module, view: FirstView) {
    if (!TopoLayer.ahead) return false;
    await init({ module_or_path: m });
    const hands = tell.map((postMessage) => ({ postMessage })) as unknown as Worker[];
    const layer = TopoLayer.ahead(packs[0]!.head, packs[0]!.url, hands);
    if (view.overview) {
      layer.add_overview(packs[1]!.head, packs[1]!.url, hands);
      layer.set_overview(true);
    }
    layer.expect!(view.width, view.height, firstCamera(view));
    layer.free();
    return true;
  }
}

/** `cameraAffine` of topoCamera.ts for a map that is yet to be made. */
export function firstCamera({ zoom, center: [lng, lat], bearing, width, height, scale }: FirstView) {
  const x = (lng + 180) / 360, y = 0.5 - Math.log(Math.tan(Math.PI / 4 + (lat * Math.PI) / 360)) / (2 * Math.PI);
  const world = 512 * 2 ** zoom * scale, turn = (-bearing * Math.PI) / 180;
  const c = world * Math.cos(turn), s = world * Math.sin(turn);
  return new Float64Array([c, -s, width / 2 - c * x + s * y, s, c, height / 2 - s * x - c * y]);
}
