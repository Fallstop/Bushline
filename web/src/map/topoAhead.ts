// Starts vector Topo before there is a map: its lead worker has the first view's tiles prepared while
// the page starts, and here a layer is made to take them. A renderer module that needs a canvas first
// (the Rust one) has no `TopoLayer.ahead`; then only the module and the packs' headers come early.

import init, { TopoLayer } from '../topo/pkg/topo_web.js';
import { startCamera } from './camera';
import { bootTopo, OVERVIEW_BELOW, type TopoAhead, type TopoBoot } from './topoBoot';
import { firstCamera } from './topoLead';

/** Start (once) what vector Topo needs for the view the map opens at. */
export function openTopo() {
  const boot = bootTopo((startCamera()?.zoom ?? 0) < OVERVIEW_BELOW);
  if (TopoLayer.ahead && boot.crew.view) boot.ahead ??= layerAhead(boot).catch((e) => void console.warn('vector Topo ahead of the map:', e));
}

async function layerAhead(boot: TopoBoot): Promise<TopoAhead | undefined> {
  const { workers, early } = boot.crew, view = boot.crew.view!;
  // Optional: createTopoLayer deals with a pack that is not to be had, or not soon.
  const overview = view.overview ? Promise.race([boot.overview().catch(() => null), boot.overviewLate.then(() => null)]) : null;
  const first = Promise.resolve(overview).then((over) => (over || !view.overview) && boot.ordered);
  const [module, main, over, ordered] = await Promise.all([boot.module, boot.main, overview, first]);
  await init({ module_or_path: module });
  const layer = TopoLayer.ahead!(main.head, main.pointer.url, workers);
  if (over) {
    layer.add_overview(over.head, over.pointer.url, workers);
    layer.set_overview(true);
  }
  layer.expect!(view.width, view.height, firstCamera(view), ordered);
  for (const { worker, event } of early.splice(0)) worker.onmessage!(event);
  performance.mark('topo-ahead');
  return { layer, overview: !!over };
}
