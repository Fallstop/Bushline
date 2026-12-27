import type { EN } from './geo.ts';
import { headLength, NetworkFile, type Tile } from './networkFile.ts';
import { CLOSED, KIND, search, type Run, type Walk } from './networkSearch.ts';
import type { Read } from './pack.ts';
import { MARK, type Mark } from './route.ts';
import fzstd from './vendor/fzstd.js';

export { CLOSED, KIND, type Run, type Walk } from './networkSearch.ts';

const HEAD_GUESS = 8192;
const TILES_KEPT = 48;

/** Finds walks over every LINZ and DOC track and road, reading only the tiles it needs. */
export class Network {
  private readonly file: NetworkFile;
  private readonly read: Read;
  private readonly url: string;
  private readonly tiles = new Map<number, Tile>();
  private readonly loading = new Map<number, Promise<void>>();

  private constructor(file: NetworkFile, read: Read, url: string) {
    this.file = file;
    this.read = read;
    this.url = url;
  }

  /** `url` is the file `/topo/network.json` names. */
  static async open(read: Read, url: string): Promise<Network> {
    const start = await read(url, 0, HEAD_GUESS - 1), length = headLength(start);
    const head = length > HEAD_GUESS ? await read(url, 0, length - 1) : start.subarray(0, length);
    return new Network(new NetworkFile(head), read, url);
  }

  /**
   * The best walk between two NZTM points. `followed` is false when there is none on the network
   * under eight times the straight line, and the walk is then that line.
   */
  async routeBetween(from: EN, to: EN): Promise<Walk> {
    if (this.tiles.size > TILES_KEPT) this.tiles.clear();
    const steps = search(this.file, this.tiles, from, to);
    for (;;) {
      const step = steps.next();
      if (step.done) return step.value;
      await Promise.all(step.value.map((tile) => this.load(tile)));
    }
  }

  private load(index: number): Promise<void> {
    let work = this.loading.get(index);
    if (!work) {
      const settled = () => { this.loading.delete(index); };
      work = this.read(this.url, ...this.file.range(index)).then((frame) => {
        this.tiles.set(index, this.file.decode(index, fzstd.decompress(frame)));
      });
      this.loading.set(index, work);
      work.then(settled, settled);
    }
    return work;
  }
}

/** A walk over the network as a route's line, with marks for what is closed or has no track. */
export function lineOf(runs: Run[]): { points: EN[]; marks: Mark[] } {
  const points: EN[] = [], marks: Mark[] = [];
  let along = 0;
  for (const run of runs) {
    for (const point of run.points) {
      const last = points[points.length - 1];
      if (!last || last[0] !== point[0] || last[1] !== point[1]) points.push(point);
    }
    const kind = run.flags & CLOSED ? MARK.closed : run.kind === KIND.offNetwork ? MARK.noTrack : 0;
    if (kind) marks.push({ from: along, to: along + run.metres, kind });
    along += run.metres;
  }
  return { points, marks };
}
