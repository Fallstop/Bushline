import type { Benchmark, Section, SideSource } from './data/types';
import { REFERENCE_ID } from './data/types';
import { defaultModeId, layerFor, sourceFor } from './data/model';
import { COLUMN_KEYS } from './data/columns';
import { initialState, readUrl, writeUrl, type AppState, type Side } from './state';
import { Stage } from './view/stage';
import { TileStore } from './view/tiles';
import { dpr, fitScale, nativeScale, niceLength } from './view/camera';
import { renderStrip } from './ui/strip';
import { renderPicker } from './ui/picker';
import { renderLedger } from './ui/ledger';
import { bindControls, renderControls } from './ui/controls';
import { measureDecode } from './ui/decode';
import type { DecodeRun } from './ui/method';
import { reducedMotion } from './ui/dom';

const $ = <T extends HTMLElement>(sel: string) => document.querySelector<T>(sel)!;

export class App {
  st: AppState;
  readonly store: TileStore;
  readonly stage: Stage;
  private frameReq = 0;
  private urlTimer = 0;
  private ledgerSig = '';
  private pickerSig = '';
  private anim = 0;
  decode: DecodeRun[] | null = null;
  decoding = false;
  readonly root = $('#app');

  constructor(readonly b: Benchmark) {
    this.store = new TileStore(() => this.schedule());
    this.st = this.validate(readUrl(location.search, initialState()));
    this.stage = new Stage($('#stage'), this.store, {
      view: (v) => this.set({ x: v.x, y: v.y, zoom: v.zoom }, false),
      wipe: (w) => this.set({ wipe: w }),
      key: (e) => this.key(e),
    });
    bindControls(this);
    new ResizeObserver(() => this.schedule()).observe($('#stage'));
    window.addEventListener('popstate', () => { this.st = this.validate(readUrl(location.search, this.st)); this.schedule(); });
    this.root.dataset.state = 'ready';
    this.schedule();
  }

  /** Replace unknown ids from the URL with defaults so a stale link still opens. */
  private validate(s: AppState): AppState {
    const b = this.b;
    const next = { ...s };
    if (!b.sections.some((x) => x.id === next.section)) next.section = b.sections[0].id;
    if (!sourceFor(b, next.a)) next.a = defaultModeId(b);
    if (!sourceFor(b, next.b)) next.b = REFERENCE_ID;
    if (!COLUMN_KEYS.includes(next.sort)) { next.sort = 'bytes'; next.desc = false; }
    return next;
  }

  get section(): Section {
    return this.b.sections.find((s) => s.id === this.st.section)!;
  }

  source(side: Side): SideSource {
    return sourceFor(this.b, this.st[side])!;
  }

  set(patch: Partial<AppState>, cancelAnim = true): void {
    if (cancelAnim && this.anim && ('x' in patch || 'zoom' in patch)) { cancelAnimationFrame(this.anim); this.anim = 0; }
    this.st = { ...this.st, ...patch };
    this.schedule();
    window.clearTimeout(this.urlTimer);
    this.urlTimer = window.setTimeout(() => history.replaceState(null, '', writeUrl(this.st)), 250);
  }

  pick(side: Side, id: string): void {
    this.decode = null;
    this.set({ [side]: id } as Partial<AppState>);
  }

  schedule(): void {
    if (!this.frameReq) this.frameReq = requestAnimationFrame(() => { this.frameReq = 0; this.render(); });
  }

  currentScale(): number {
    const sec = this.section;
    return this.st.zoom ?? fitScale(sec, this.stage.paneSize(this.st.layout));
  }

  /** Animate the view; reduced motion jumps directly. */
  flyTo(x: number, y: number, zoom: number | null): void {
    cancelAnimationFrame(this.anim);
    const from = { x: this.st.x, y: this.st.y, z: this.currentScale() };
    const to = { x, y, z: zoom ?? fitScale(this.section, this.stage.paneSize(this.st.layout)) };
    if (reducedMotion()) { this.set({ x, y, zoom }); this.stage.pingCentre(); return; }
    const t0 = performance.now(), dur = 420;
    const step = (now: number) => {
      const t = Math.min(1, (now - t0) / dur);
      const e = 1 - (1 - t) ** 3;
      const z = Math.exp(Math.log(from.z) + (Math.log(to.z) - Math.log(from.z)) * e);
      this.set({ x: from.x + (to.x - from.x) * e, y: from.y + (to.y - from.y) * e, zoom: t < 1 ? z : zoom }, false);
      if (t < 1) this.anim = requestAnimationFrame(step);
      else { this.anim = 0; this.stage.pingCentre(); }
    };
    this.anim = requestAnimationFrame(step);
  }

  native(): void {
    this.set({ zoom: nativeScale(this.section) });
  }

  zoomBy(factor: number): void {
    const sz = this.stage.paneSize(this.st.layout);
    this.stage.zoom(factor, sz.w / 2, sz.h / 2);
  }

  async measure(): Promise<void> {
    this.decoding = true;
    this.schedule();
    this.decode = await measureDecode(this);
    this.decoding = false;
    this.schedule();
  }

  private key(e: KeyboardEvent): boolean {
    if (e.metaKey || e.ctrlKey || e.altKey) return false;
    const pan = (e.shiftKey ? 0.4 : 0.12) * Math.min(this.stage.el.clientWidth, this.stage.el.clientHeight);
    switch (e.key) {
      case 'ArrowLeft': this.stage.pan(pan, 0); return true;
      case 'ArrowRight': this.stage.pan(-pan, 0); return true;
      case 'ArrowUp': this.stage.pan(0, pan); return true;
      case 'ArrowDown': this.stage.pan(0, -pan); return true;
      case '+': case '=': this.zoomBy(1.5); return true;
      case '-': case '_': this.zoomBy(1 / 1.5); return true;
      case '0': this.set({ zoom: null, x: 0.5, y: 0.5 }); return true;
      case '1': this.native(); return true;
      case 'g': case 'G': this.set({ grid: !this.st.grid }); return true;
      case 'x': case 'X': this.set({ exact: !this.st.exact }); return true;
      case 'w': case 'W': this.set({ layout: this.st.layout === 'wipe' ? 'split' : 'wipe' }); return true;
      case '[': this.set({ wipe: Math.max(0, this.st.wipe - 0.05) }); return true;
      case ']': this.set({ wipe: Math.min(1, this.st.wipe + 0.05) }); return true;
      default: return false;
    }
  }

  private render(): void {
    const b = this.b, st = this.st, sec = this.section;
    const src = { a: this.source('a'), b: this.source('b') };
    this.root.classList.toggle('ledger-open', !!st.ledger);
    this.root.classList.toggle('ledger-wide', st.ledger === 'table');
    const status = this.stage.render({
      scene: sec,
      layers: { a: layerFor(b, sec, src.a), b: layerFor(b, sec, src.b) },
      layout: st.layout,
      wipe: st.wipe,
      view: { x: st.x, y: st.y, zoom: st.zoom },
      grid: st.grid,
      exact: st.exact,
    });
    for (const s of ['a', 'b'] as const) renderStrip($(`.strip[data-side="${s}"]`), s, b, sec, src[s], status[s], st.picker === s);

    const picker = $('#picker');
    picker.hidden = !st.picker;
    const pSig = st.picker ? `${st.picker}|${st.section}|${st[st.picker]}` : '';
    if (st.picker && pSig !== this.pickerSig) {
      const opening = !this.pickerSig;
      const prev = chipKey(document.activeElement);
      renderPicker(picker, st.picker, b, sec, src[st.picker], {
        pick: (side, id) => this.pick(side, id),
        swap: () => this.set({ a: st.b, b: st.a, picker: null }),
        close: () => this.closePicker(),
      });
      const again = prev && [...picker.querySelectorAll<HTMLElement>('.chip')].find((c) => chipKey(c) === prev);
      if (again) again.focus();
      else if (opening || prev) picker.querySelector<HTMLElement>('.chip[aria-pressed="true"]')?.focus();
    }
    this.pickerSig = pSig;

    const ledger = $('#ledger');
    ledger.hidden = !st.ledger;
    const lSig = st.ledger ? JSON.stringify([st.ledger, st.section, st.a, st.b, st.sort, st.desc, st.chartY, st.chartTile, st.chartRes, st.assign, this.decoding, this.decode]) : '';
    if (st.ledger && lSig !== this.ledgerSig) {
      const focusKey = (document.activeElement as HTMLElement | null)?.closest('#ledger') ? focusPath(document.activeElement as HTMLElement) : null;
      renderLedger(ledger, b, sec, st, src, {
        set: (p) => this.set(p),
        pick: (id) => this.pick(st.assign, id),
        method: { decode: this.decode, decoding: this.decoding, measure: () => void this.measure() },
      });
      if (focusKey) restoreFocus(ledger, focusKey);
    }
    this.ledgerSig = lSig;

    renderControls(this);
    this.renderRuler();
  }

  closePicker(): void {
    const side = this.st.picker;
    this.set({ picker: null });
    if (side) $(`.strip[data-side="${side}"]`).focus();
  }

  private renderRuler(): void {
    const scale = this.currentScale();
    const len = niceLength(scale, 110);
    const px = len * scale;
    const r = $('#ruler');
    r.style.setProperty('--major', `${px}px`);
    r.style.setProperty('--minor', `${px / 5}px`);
    r.querySelector<HTMLElement>('.ruler-label')!.textContent = `${len >= 1 ? len : len.toFixed(2)} m`;
    r.dataset.dpr = String(dpr());
  }
}

function chipKey(el: Element | null): string | null {
  const chip = el?.closest?.('#picker .chip');
  if (!chip) return null;
  return `${chip.closest('.pgroup')?.getAttribute('aria-labelledby')}|${chip.querySelector('.chip-v')?.textContent}`;
}

/** Identify the focused ledger control by its text so focus survives a re-render. */
function focusPath(el: HTMLElement): string {
  const tab = el.closest('[role="tab"]');
  if (tab) return `tab:${tab.id}`;
  const row = el.closest('tr[data-mode]') as HTMLElement | null;
  if (row) return `row:${row.dataset.mode}`;
  return `text:${el.textContent ?? ''}`;
}

function restoreFocus(root: HTMLElement, key: string): void {
  const [kind, val] = [key.slice(0, key.indexOf(':')), key.slice(key.indexOf(':') + 1)];
  let el: HTMLElement | null = null;
  if (kind === 'tab') el = root.querySelector(`#${CSS.escape(val)}`);
  else if (kind === 'row') el = root.querySelector(`tr[data-mode="${CSS.escape(val)}"] .row-pick`);
  else el = [...root.querySelectorAll<HTMLElement>('button')].find((b) => b.textContent === val) ?? null;
  el?.focus({ preventScroll: true });
}
