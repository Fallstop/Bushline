import { create } from 'zustand';
import { persist } from 'zustand/middleware';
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
  | { page: 'about' }
  | { page: 'doc'; id: string }
  | { page: 'place'; hit: SearchHit };

export type Detent = 'peek' | 'half' | 'full';

interface State {
  basemap: Basemap;
  overlays: Overlays;
  stack: Page[];
  detent: Detent;
  /** DOC asset of the track drawn highlighted, if any. */
  selectedTrack: string | null;
  /** The frame-time overlay. */
  hud: boolean;
  setHud: (on: boolean) => void;
  setBasemap: (b: Basemap) => void;
  toggle: (k: keyof Overlays) => void;
  open: (p: Page, detent?: Detent) => void;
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
      // On by default while the web version is being tuned; ?hud=0 hides it.
      hud: new URLSearchParams(location.search).get('hud') !== '0',
      setHud: (hud) => set({ hud }),
      setBasemap: (basemap) => set({ basemap }),
      toggle: (k) => set((s) => ({ overlays: { ...s.overlays, [k]: !s.overlays[k] } })),
      open: (p, detent) =>
        set((s) => {
          // Opening a page of the same kind replaces it rather than stacking copies.
          const top = s.stack[s.stack.length - 1];
          const stack = top.page === p.page && top.page !== 'home' ? [...s.stack.slice(0, -1), p] : [...s.stack, p];
          return { stack, detent: detent ?? (s.detent === 'peek' ? 'half' : s.detent) };
        }),
      back: () => set((s) => ({ stack: s.stack.length > 1 ? s.stack.slice(0, -1) : s.stack, selectedTrack: null })),
      home: () => set({ stack: [{ page: 'home' }], detent: 'peek', selectedTrack: null }),
      setDetent: (detent) => set({ detent }),
      selectTrack: (selectedTrack) => set({ selectedTrack }),
    }),
    {
      name: 'bushline',
      version: 1,
      partialize: (s) => ({ basemap: s.basemap, overlays: s.overlays, hud: s.hud }),
      // Version 1 turned the overlay on by default; earlier saves had it off unasked.
      migrate: (saved, version) => (version < 1 ? { ...(saved as object), hud: true } : saved) as never,
    },
  ),
);

export const currentPage = (s: State) => s.stack[s.stack.length - 1];
