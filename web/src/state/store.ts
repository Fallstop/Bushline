import type { LngLat } from '../lib/geo';
import { create } from 'zustand';
import { persist } from 'zustand/middleware';
import type { Drawing } from '../offline/boundary';
import type { Step } from '../planner/edits';
import type { Bounds, Waypoint } from '../planner/model';
import type { SearchHit } from '../lib/types';

/** Vector Topo50 (drawn by toporender), the scanned Topo50 sheets, OpenStreetMap and aerial photos. */
export type Basemap = 'topo' | 'scan' | 'osm' | 'aerial';

export interface Overlays {
  tracks: boolean;
  huts: boolean;
  campsites: boolean;
  hillshade: boolean;
}

export type Page =
  | { page: 'home' }
  | { page: 'layers' }
  | { page: 'key' }
  | { page: 'personal' }
  | { page: 'align'; id: string }
  | { page: 'about' }
  | { page: 'plan'; measuring?: boolean }
  | { page: 'choose' }
  | { page: 'library' }
  | { page: 'export' }
  | { page: 'record' }
  | { page: 'saved'; id: string }
  | { page: 'follow'; id: string }
  | { page: 'save-place'; point: Waypoint }
  | { page: 'import'; sequence: number }
  | { page: 'offline' }
  | { page: 'draw'; draft: Drawing }
  | { page: 'keep'; sketch?: boolean; bounds: Bounds; outline?: LngLat[]; rectangle?: boolean; name: string; tripId?: string; id?: string }
  | { page: 'doc'; id: string }
  | { page: 'place'; hit: SearchHit };

export type Detent = 'peek' | 'half' | 'full';

/** Sheet state belongs to a visit, never to a saved place, URL or a future search. */
interface Visit {
  query?: string;
  from?: LngLat;
  /** A late dataset shouldn't move the row someone was reading on Back. */
  searchOrder?: { doc: string[]; docFirst: boolean };
  filter?: 'all' | 'route' | 'place' | 'walk';
  scroll?: number;
  shown?: number;
  /** The points of a plan that isn't kept as a draft. */
  last?: Step & { follow: boolean; name: string };
  detent?: Detent;
}
const visits = new WeakMap<Page, Visit>();
export function visit(page: Page): Visit {
  let state = visits.get(page);
  if (!state) visits.set(page,state = {});
  return state;
}

export function returnDetent(page: Page): Detent {
  return visit(page).detent ?? (['home','plan','follow','align','draw'].includes(page.page) ? 'peek' : 'half');
}

interface State {
  basemap: Basemap;
  overlays: Overlays;
  stack: Page[];
  detent: Detent;
  /** DOC asset of the track drawn highlighted, if any. */
  selectedTrack: string | null;
  /** The frame-time overlay. */
  hud: boolean;
  /** Whether Android visitors may still be told of the app. */
  appHint: boolean;
  setHud: (on: boolean) => void;
  setBasemap: (b: Basemap) => void;
  toggle: (k: keyof Overlays) => void;
  open: (p: Page, detent?: Detent, linked?: boolean) => void;
  back: () => void;
  home: () => void;
  setDetent: (d: Detent) => void;
  selectTrack: (assetId: string | null) => void;
}

export const useApp = create<State>()(
  persist(
    (set) => ({
      basemap: 'topo',
      overlays: { tracks: true, huts: true, campsites: true, hillshade: true },
      stack: [{ page: 'home' }],
      detent: 'peek',
      selectedTrack: null,
      hud: false,
      appHint: true,
      setHud: (hud) => set({ hud }),
      setBasemap: (basemap) => set({ basemap }),
      toggle: (k) => set((s) => ({ overlays: { ...s.overlays, [k]: !s.overlays[k] } })),
      open: (p, detent, linked) =>
        set((s) => {
          // Opening a page of the same kind replaces it rather than stacking copies.
          const top = s.stack[s.stack.length - 1];
          visit(top).detent = s.detent;
          if (linked && p.page === 'doc') {
            // Keep the trip behind a stop. Following a link back to it must not create a cycle.
            const plan = s.stack.findIndex(page => page.page === 'plan');
            const at = s.stack.findIndex((page, i) => i > plan && page.page === 'doc' && page.id === p.id);
            const stack = at < 0 ? [...s.stack, p] : s.stack.slice(0, at+1);
            return { stack, detent: detent ?? 'half' };
          }
          const stack = top.page === p.page && top.page !== 'home' ? [...s.stack.slice(0, -1), p] : [...s.stack, p];
          return { stack, detent: detent ?? (s.detent === 'peek' ? 'half' : s.detent) };
        }),
      back: () => set((s) => {
        const stack = s.stack.length > 1 ? s.stack.slice(0, -1) : s.stack;
        return { stack, selectedTrack: null, detent: returnDetent(stack.at(-1)!) };
      }),
      home: () => set({ stack: [{ page: 'home' }], detent: 'peek', selectedTrack: null }),
      setDetent: (detent) => set({ detent }),
      selectTrack: (selectedTrack) => set({ selectedTrack }),
    }),
    {
      name: 'bushline',
      version: 2,
      partialize: (s) => ({ basemap: s.basemap, overlays: s.overlays, hud: s.hud, appHint: s.appHint }),
      // v1 enabled the profiler for everyone.
      migrate: (saved) => ({ ...(saved as object), hud: false }) as never,
      merge: (saved, state) => {
        const next = { ...state, ...(saved as Partial<State>) };
        const hud = new URLSearchParams(location.search).get('hud');
        if (hud != null) next.hud = hud === '1';
        return next;
      },
    },
  ),
);

export const currentPage = (s: State) => s.stack[s.stack.length - 1];
