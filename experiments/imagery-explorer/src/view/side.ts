import type { Camera, Size } from './camera';
import { snap, toScreen } from './camera';
import type { Layer } from '../data/model';
import type { TileStore } from './tiles';

export interface SideStatus {
  visible: number;
  ready: number;
  loading: number;
  failed: number;
  omitted: number;
  wrongFormat: number;
  magnification: number;
}

export interface SideRenderOpts {
  camera: Camera;
  size: Size;
  /** Visible horizontal range within this side, in side-local CSS px. */
  clipX: [number, number];
  clipY: [number, number];
  grid: boolean;
  exact: boolean;
  dpr: number;
}

type Cell = { img: HTMLImageElement | null; box: HTMLDivElement; src: string | null };

/** One side's ground layer: tiles placed by ground footprint, plus its grid cells. */
export class SideView {
  readonly el: HTMLDivElement;
  private tilesEl: HTMLDivElement;
  private gridEl: HTMLDivElement;
  private sceneEl: HTMLDivElement;
  private cells = new Map<string, Cell>();
  private layerKey = '';

  constructor(readonly side: 'a' | 'b', private store: TileStore) {
    this.el = document.createElement('div');
    this.el.className = `side side-${side}`;
    this.el.dataset.side = side;
    this.sceneEl = document.createElement('div');
    this.sceneEl.className = 'scene-rect';
    this.tilesEl = document.createElement('div');
    this.tilesEl.className = 'tiles';
    this.gridEl = document.createElement('div');
    this.gridEl.className = 'grid';
    this.el.append(this.sceneEl, this.tilesEl, this.gridEl);
  }

  render(layer: Layer, o: SideRenderOpts): SideStatus {
    if (layer.key !== this.layerKey) {
      this.clear();
      this.layerKey = layer.key;
      this.el.dataset.layer = layer.key;
    }
    const { camera: c, size } = o;
    const tileM = layer.tileSize * layer.resolutionM;
    const sceneW = layer.widthPx * layer.resolutionM;
    const sceneH = layer.heightPx * layer.resolutionM;
    this.el.classList.toggle('exact', o.exact);

    const [sx0, sy0] = toScreen(c, size, 0, 0);
    const [sx1, sy1] = toScreen(c, size, sceneW, sceneH);
    place(this.sceneEl, snap(sx0), snap(sy0), snap(sx1) - snap(sx0), snap(sy1) - snap(sy0));

    // Ground range visible in this side's clip, padded by one tile.
    const g = (s: number, half: number, centre: number) => centre + (s - half) / c.scale;
    const gx0 = g(o.clipX[0], size.w / 2, c.cx), gx1 = g(o.clipX[1], size.w / 2, c.cx);
    const gy0 = g(o.clipY[0], size.h / 2, c.cy), gy1 = g(o.clipY[1], size.h / 2, c.cy);
    const x0 = Math.max(0, Math.floor(gx0 / tileM) - 1), x1 = Math.min(layer.columns - 1, Math.floor(gx1 / tileM) + 1);
    const y0 = Math.max(0, Math.floor(gy0 / tileM) - 1), y1 = Math.min(layer.rows - 1, Math.floor(gy1 / tileM) + 1);

    const want = new Map<string, number>();
    const seen = new Set<string>();
    const status: SideStatus = { visible: 0, ready: 0, loading: 0, failed: 0, omitted: 0, wrongFormat: 0, magnification: c.scale * layer.resolutionM * o.dpr };
    const showLabels = tileM * c.scale >= 72;
    const midX = (gx0 + gx1) / 2, midY = (gy0 + gy1) / 2;

    for (let y = y0; y <= y1; y++) {
      for (let x = x0; x <= x1; x++) {
        const id = `${x}-${y}`;
        seen.add(id);
        const mx0 = x * tileM, my0 = y * tileM;
        const mx1 = Math.min(sceneW, mx0 + tileM), my1 = Math.min(sceneH, my0 + tileM);
        const inView = mx1 >= gx0 && mx0 <= gx1 && my1 >= gy0 && my0 <= gy1;
        if (inView) status.visible++;
        const cell = this.cell(id);
        const [ax, ay] = toScreen(c, size, mx0, my0);
        const [bx, by] = toScreen(c, size, mx1, my1);
        const px = snap(ax), py = snap(ay), pw = snap(bx) - px, ph = snap(by) - py;
        place(cell.box, px, py, pw, ph);
        cell.box.classList.toggle('show', o.grid);
        cell.box.dataset.label = o.grid && showLabels ? `${x},${y}` : '';

        if (layer.omitted.has(id)) {
          if (inView) status.omitted++;
          cell.box.dataset.state = 'omitted';
          this.setImg(cell, null);
          continue;
        }
        const url = layer.url(x, y);
        const dist = Math.hypot((mx0 + mx1) / 2 - midX, (my0 + my1) / 2 - midY);
        want.set(url, (inView ? 0 : 1e6) + dist);
        const e = this.store.get(url);
        const state = e?.state ?? 'queued';
        cell.box.dataset.state = state === 'ready' && e && e.format !== layer.format ? 'wrong' : state;
        if (state === 'ready' && e?.objectUrl) {
          if (e.format !== layer.format) {
            if (inView) status.wrongFormat++;
            this.setImg(cell, null);
          } else {
            if (inView) status.ready++;
            this.setImg(cell, e.objectUrl, layer.format, url);
            if (cell.img) place(cell.img, px, py, pw, ph);
          }
        } else {
          if (inView) state === 'error' ? status.failed++ : status.loading++;
          if (state === 'error') cell.box.title = `Tile ${id} failed: ${e?.error ?? 'unknown error'}`;
          this.setImg(cell, null);
        }
      }
    }
    for (const [id, cell] of this.cells) if (!seen.has(id)) this.remove(id, cell);
    this.store.want(this.side, want);
    return status;
  }

  private cell(id: string): Cell {
    let c = this.cells.get(id);
    if (!c) {
      const box = document.createElement('div');
      box.className = 'cell';
      box.dataset.tile = id;
      this.gridEl.append(box);
      c = { img: null, box, src: null };
      this.cells.set(id, c);
    }
    return c;
  }

  private setImg(cell: Cell, src: string | null, format?: string, url?: string): void {
    if (src === cell.src) return;
    cell.src = src;
    cell.img?.remove();
    cell.img = null;
    if (!src) return;
    const img = document.createElement('img');
    cell.img = img;
    img.alt = '';
    img.decoding = 'async';
    img.draggable = false;
    img.dataset.tile = cell.box.dataset.tile;
    img.dataset.format = format ?? '';
    img.onerror = () => {
      if (url && cell.img === img && cell.src === src && img.isConnected) this.store.failDecode(url, src);
    };
    this.tilesEl.append(img);
    img.src = src;
  }

  private remove(id: string, cell: Cell): void {
    cell.img?.remove();
    cell.box.remove();
    this.cells.delete(id);
  }

  private clear(): void {
    for (const [id, cell] of this.cells) this.remove(id, cell);
  }
}

function place(el: HTMLElement, x: number, y: number, w: number, h: number): void {
  el.style.transform = `translate(${x}px, ${y}px)`;
  el.style.width = `${w}px`;
  el.style.height = `${h}px`;
}
