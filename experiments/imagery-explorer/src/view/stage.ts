import type { Camera, Scene, Size } from './camera';
import { clampCamera, dpr, fitScale, zoomAt } from './camera';
import { attachInput } from './input';
import { SideView, type SideStatus } from './side';
import type { TileStore } from './tiles';
import type { Layer } from '../data/model';
import type { Layout, Side } from '../state';
import { portrait } from '../ui/dom';

export interface StageView { x: number; y: number; zoom: number | null }

export interface StageCallbacks {
  view(v: StageView): void;
  wipe(w: number): void;
  key(e: KeyboardEvent): boolean;
}

export interface StageFrame {
  scene: Scene;
  layers: Record<Side, Layer>;
  layout: Layout;
  wipe: number;
  view: StageView;
  grid: boolean;
  exact: boolean;
}

/** The comparison surface: two ground-registered sides, wipe or split. */
export class Stage {
  readonly el: HTMLElement;
  readonly sides: Record<Side, SideView>;
  private wipeEl: HTMLDivElement;
  private ping: HTMLDivElement;
  private frame: StageFrame | null = null;
  status: Record<Side, SideStatus> | null = null;

  constructor(host: HTMLElement, store: TileStore, private cb: StageCallbacks) {
    this.el = host;
    this.sides = { a: new SideView('a', store), b: new SideView('b', store) };
    this.wipeEl = document.createElement('div');
    this.wipeEl.className = 'wipe';
    this.wipeEl.dataset.noPan = '';
    this.wipeEl.innerHTML = '<div class="wipe-line"></div><div class="wipe-grip" role="slider" tabindex="0" aria-valuemin="0" aria-valuemax="100"><span class="wipe-a">A</span><span class="wipe-b">B</span></div>';
    this.ping = document.createElement('div');
    this.ping.className = 'ping';
    this.ping.hidden = true;
    host.append(this.sides.a.el, this.sides.b.el, this.wipeEl, this.ping);
    this.bindWipe();
    attachInput(host, {
      pan: (dx, dy) => this.pan(dx, dy),
      zoom: (f, sx, sy) => this.zoom(f, sx, sy),
      key: (e) => cb.key(e),
    });
  }

  /** Matches the CSS layout rule, so strips, split panes and wipe axis agree. */
  get stacked(): boolean {
    return portrait();
  }

  /** Pane size for one side: the full stage in wipe mode, half in split. */
  paneSize(layout: Layout = this.frame?.layout ?? 'wipe'): Size {
    const w = this.el.clientWidth, h = this.el.clientHeight;
    if (layout === 'wipe') return { w, h };
    return this.stacked ? { w, h: Math.floor(h / 2) } : { w: Math.floor(w / 2), h };
  }

  camera(f: StageFrame = this.frame!): Camera {
    const size = this.paneSize(f.layout);
    const scale = f.view.zoom ?? fitScale(f.scene, size);
    return clampCamera({ cx: f.view.x * f.scene.widthM, cy: f.view.y * f.scene.heightM, scale }, f.scene, size);
  }

  render(f: StageFrame): Record<Side, SideStatus> {
    this.frame = f;
    const W = this.el.clientWidth, H = this.el.clientHeight;
    const stacked = this.stacked;
    const size = this.paneSize(f.layout);
    const cam = this.camera(f);
    this.el.dataset.layout = f.layout;
    this.el.classList.toggle('stacked', stacked);
    const d = dpr();
    const out = {} as Record<Side, SideStatus>;
    const wipePx = Math.round((stacked ? H : W) * f.wipe);
    for (const s of ['a', 'b'] as const) {
      const v = this.sides[s];
      let clipX: [number, number] = [0, size.w], clipY: [number, number] = [0, size.h];
      if (f.layout === 'wipe') {
        v.el.style.inset = '0';
        v.el.style.width = v.el.style.height = '';
        const [lo, hi] = s === 'a' ? [0, wipePx] : [wipePx, stacked ? H : W];
        if (stacked) clipY = [lo, hi]; else clipX = [lo, hi];
        v.el.style.clipPath = stacked
          ? `inset(${lo}px 0 ${H - hi}px 0)`
          : `inset(0 ${W - hi}px 0 ${lo}px)`;
      } else {
        v.el.style.clipPath = '';
        const off = s === 'a' ? 0 : stacked ? H - size.h : W - size.w;
        v.el.style.inset = stacked ? `${off}px 0 auto 0` : `0 auto 0 ${off}px`;
        v.el.style.width = `${size.w}px`;
        v.el.style.height = `${size.h}px`;
      }
      out[s] = v.render(f.layers[s], { camera: cam, size, clipX, clipY, grid: f.grid, exact: f.exact, dpr: d });
    }
    this.wipeEl.hidden = f.layout !== 'wipe';
    this.wipeEl.classList.toggle('horizontal', stacked);
    this.wipeEl.style.transform = stacked ? `translateY(${wipePx}px)` : `translateX(${wipePx}px)`;
    const grip = this.wipeEl.querySelector<HTMLElement>('.wipe-grip')!;
    grip.setAttribute('aria-valuenow', String(Math.round(f.wipe * 100)));
    grip.setAttribute('aria-label', stacked ? 'Wipe edge: A above, B below' : 'Wipe edge: A left, B right');
    this.status = out;
    return out;
  }

  private commit(c: Camera): void {
    const f = this.frame;
    if (!f) return;
    const cc = clampCamera(c, f.scene, this.paneSize());
    const view = { x: cc.cx / f.scene.widthM, y: cc.cy / f.scene.heightM, zoom: cc.scale };
    // Several pointer events can arrive before the next render; chain them from this view.
    this.frame = { ...f, view };
    this.cb.view(view);
  }

  pan(dx: number, dy: number): void {
    if (!this.frame) return;
    const c = this.camera();
    this.commit({ ...c, cx: c.cx - dx / c.scale, cy: c.cy - dy / c.scale });
  }

  /** Stage-local point; in split mode it is converted into its pane's coordinates. */
  zoom(factor: number, sx: number, sy: number): void {
    if (!this.frame) return;
    const size = this.paneSize();
    let px = sx, py = sy;
    if (this.frame.layout === 'split') {
      if (this.stacked && sy >= this.el.clientHeight - size.h) py = sy - (this.el.clientHeight - size.h);
      else if (!this.stacked && sx >= this.el.clientWidth - size.w) px = sx - (this.el.clientWidth - size.w);
    }
    this.commit(zoomAt(this.camera(), size, factor, px, py));
  }

  pingCentre(): void {
    this.ping.hidden = false;
    this.ping.classList.remove('on');
    void this.ping.offsetWidth;
    this.ping.classList.add('on');
    window.setTimeout(() => (this.ping.hidden = true), 1400);
  }

  private bindWipe(): void {
    const grip = this.wipeEl.querySelector<HTMLElement>('.wipe-grip')!;
    let dragging = false;
    const move = (e: PointerEvent) => {
      const r = this.el.getBoundingClientRect();
      const t = this.stacked ? (e.clientY - r.top) / r.height : (e.clientX - r.left) / r.width;
      this.cb.wipe(Math.min(1, Math.max(0, t)));
    };
    this.wipeEl.addEventListener('pointerdown', (e) => {
      dragging = true;
      this.wipeEl.setPointerCapture(e.pointerId);
      move(e);
      e.stopPropagation();
    });
    this.wipeEl.addEventListener('pointermove', (e) => dragging && move(e));
    const stop = () => (dragging = false);
    this.wipeEl.addEventListener('pointerup', stop);
    this.wipeEl.addEventListener('pointercancel', stop);
    grip.addEventListener('keydown', (e) => {
      const w = this.frame?.wipe ?? 0.5;
      const step = e.shiftKey ? 0.1 : 0.02;
      const map: Record<string, number> = {
        ArrowLeft: w - step, ArrowUp: w - step, ArrowRight: w + step, ArrowDown: w + step,
        Home: 0, End: 1, PageUp: w - 0.1, PageDown: w + 0.1,
      };
      if (e.key in map) {
        this.cb.wipe(Math.min(1, Math.max(0, map[e.key])));
        e.preventDefault();
        e.stopPropagation();
      }
    });
  }
}
