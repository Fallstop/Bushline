export type Layout = 'wipe' | 'split';
export type LedgerTab = 'chart' | 'table' | 'method';
export type Side = 'a' | 'b';
export type Menu = 'jump' | 'view' | null;
export type ChartY = 'rgbRmse' | 'encodeSumS' | 'decodeSumS' | 'wallS';

export interface AppState {
  section: string;
  a: string;
  b: string;
  layout: Layout;
  /** Wipe edge, 0–1 of stage width. */
  wipe: number;
  /** View centre, normalized 0–1 of scene width/height. */
  x: number;
  y: number;
  /** CSS px per ground metre; null means fit to window. */
  zoom: number | null;
  grid: boolean;
  exact: boolean;
  ledger: LedgerTab | null;
  assign: Side;
  /** Column key; validated against the table's columns by the app. */
  sort: string;
  desc: boolean;
  chartY: ChartY;
  chartTile: number | null;
  /** Chart pixel-spacing filter; null follows side A. */
  chartRes: number | null;
  picker: Side | null;
  menu: Menu;
}

export const initialState = (): AppState => ({
  section: '', a: '', b: 'original', layout: 'wipe', wipe: 0.5, x: 0.5, y: 0.5, zoom: null,
  grid: false, exact: false, ledger: null, assign: 'b', sort: 'bytes', desc: false,
  chartY: 'rgbRmse', chartTile: null, chartRes: null, picker: null, menu: null,
});

const TABS: LedgerTab[] = ['chart', 'table', 'method'];
const CHART_Y: ChartY[] = ['rgbRmse', 'encodeSumS', 'decodeSumS', 'wallS'];

const clamp01 = (n: number) => Math.min(1, Math.max(0, n));

function numParam(p: URLSearchParams, k: string): number | null {
  const v = p.get(k);
  if (v === null || v === '') return null;
  const n = Number(v);
  return Number.isFinite(n) ? n : null;
}

export function readUrl(search: string, s: AppState): AppState {
  const p = new URLSearchParams(search);
  const next = { ...s };
  next.section = p.get('s') ?? s.section;
  next.a = p.get('a') ?? s.a;
  next.b = p.get('b') ?? s.b;
  const l = p.get('l');
  if (l === 'wipe' || l === 'split') next.layout = l;
  const w = numParam(p, 'w');
  if (w !== null) next.wipe = clamp01(w);
  const x = numParam(p, 'x'), y = numParam(p, 'y');
  if (x !== null) next.x = clamp01(x);
  if (y !== null) next.y = clamp01(y);
  const z = numParam(p, 'z');
  if (z !== null && z > 0) next.zoom = z;
  next.grid = p.get('g') === '1';
  next.exact = p.get('px') === '1';
  const led = p.get('led') as LedgerTab | null;
  next.ledger = led && TABS.includes(led) ? led : null;
  const sort = p.get('sort');
  if (sort) {
    const desc = sort.startsWith('-');
    const key = desc ? sort.slice(1) : sort;
    if (/^[A-Za-z]+$/.test(key)) { next.sort = key; next.desc = desc; }
  }
  const cy = p.get('cy') as ChartY | null;
  if (cy && CHART_Y.includes(cy)) next.chartY = cy;
  const ct = numParam(p, 'ct');
  next.chartTile = ct && ct > 0 ? ct : null;
  const cr = numParam(p, 'cr');
  next.chartRes = cr && cr > 0 ? cr : null;
  return next;
}

export function writeUrl(s: AppState): string {
  const p = new URLSearchParams();
  p.set('s', s.section);
  p.set('a', s.a);
  p.set('b', s.b);
  p.set('l', s.layout);
  if (s.layout === 'wipe') p.set('w', s.wipe.toFixed(3));
  p.set('x', s.x.toFixed(5));
  p.set('y', s.y.toFixed(5));
  if (s.zoom !== null) p.set('z', s.zoom.toPrecision(4));
  if (s.grid) p.set('g', '1');
  if (s.exact) p.set('px', '1');
  if (s.ledger) p.set('led', s.ledger);
  if (s.sort !== 'bytes' || s.desc) p.set('sort', `${s.desc ? '-' : ''}${s.sort}`);
  if (s.chartY !== 'rgbRmse') p.set('cy', s.chartY);
  if (s.chartTile) p.set('ct', String(s.chartTile));
  if (s.chartRes) p.set('cr', String(s.chartRes));
  return `?${p.toString()}`;
}
