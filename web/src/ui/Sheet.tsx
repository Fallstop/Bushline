import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { setCover } from '../map/controller';
import { useApp, type Detent } from '../state/store';
import { Ruler } from './Ruler';

const GRAB = 30;
/** A fling faster than this (px/ms) moves one detent. */
const FLING = 0.6;

export function useWide() {
  const test = () => window.innerWidth >= 600 && window.innerWidth > window.innerHeight;
  const [wide, setWide] = useState(test);
  useEffect(() => {
    const on = () => setWide(test());
    window.addEventListener('resize', on);
    return () => window.removeEventListener('resize', on);
  }, []);
  return wide;
}

/**
 * The bottom sheet (shell/Sheet.kt): three detents sized to content, dragged
 * by its ruler handle or the page header. A 400 px column in landscape.
 */
export function Sheet({ children, edge, pageKey }: { children: ReactNode; edge: ReactNode; pageKey: string }) {
  const wide = useWide();
  const { detent, setDetent } = useApp();
  const ref = useRef<HTMLDivElement>(null);
  const bodyRef = useRef<HTMLDivElement>(null);
  const [h, setH] = useState(window.innerHeight);
  const [peek, setPeek] = useState(96);
  const [drag, setDrag] = useState<number | null>(null);
  const track = useRef<{ start: number; from: number; samples: [number, number][] } | null>(null);

  useEffect(() => {
    const on = () => setH(window.visualViewport?.height ?? window.innerHeight);
    on();
    window.addEventListener('resize', on);
    window.visualViewport?.addEventListener('resize', on);
    return () => {
      window.removeEventListener('resize', on);
      window.visualViewport?.removeEventListener('resize', on);
    };
  }, []);

  // Peek shows the page's [data-peek] part (the search field, a page header).
  useLayoutEffect(() => {
    const el = bodyRef.current?.querySelector<HTMLElement>('[data-peek]');
    if (!el || !bodyRef.current) return;
    const measure = () => setPeek(GRAB + el.offsetTop + el.offsetHeight + 10 + (parseFloat(getComputedStyle(document.documentElement).getPropertyValue('--safe-bottom')) || 0));
    measure();
    const ro = new ResizeObserver(measure);
    ro.observe(el);
    return () => ro.disconnect();
  }, [pageKey]);

  const top = useCallback(
    (d: Detent) => {
      const safeTop = 8;
      const content = (ref.current?.querySelector('.sheet-body')?.scrollHeight ?? h) + GRAB;
      const positions = { peek: h - peek, half: Math.max(h * 0.5, h - content), full: Math.max(safeTop, h - content) };
      // A detent within 24 px of the one below it is dropped.
      if (d === 'full' && positions.half - positions.full < 24) return positions.half;
      return positions[d];
    },
    [h, peek],
  );

  const y = drag ?? top(detent);

  useEffect(() => {
    setCover(wide ? { left: 416, bottom: 0 } : { left: 0, bottom: h - top(detent) });
  }, [wide, h, detent, top]);

  const onDown = (e: React.PointerEvent) => {
    if (wide) return;
    const target = e.target as HTMLElement;
    if (!target.closest('.sheet-grab, [data-grab]') || target.closest('button, input, a')) return;
    (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId);
    track.current = { start: e.clientY, from: y, samples: [[e.timeStamp, e.clientY]] };
  };
  const onMove = (e: React.PointerEvent) => {
    const t = track.current;
    if (!t) return;
    t.samples.push([e.timeStamp, e.clientY]);
    if (t.samples.length > 6) t.samples.shift();
    const next = t.from + e.clientY - t.start;
    setDrag(Math.min(h - GRAB - 20, Math.max(top('full') - 40, next)));
  };
  const onUp = (e: React.PointerEvent) => {
    const t = track.current;
    track.current = null;
    if (!t || drag == null) return setDrag(null);
    const [t0, y0] = t.samples[0];
    const v = (e.clientY - y0) / Math.max(1, e.timeStamp - t0);
    const order: Detent[] = ['full', 'half', 'peek'];
    const at = order.map((d) => [d, top(d)] as const);
    let pick: Detent;
    if (Math.abs(v) > FLING) {
      const i = order.indexOf(detent);
      pick = order[Math.max(0, Math.min(2, i + (v > 0 ? 1 : -1)))];
    } else pick = at.reduce((best, cur) => (Math.abs(cur[1] - drag) < Math.abs(best[1] - drag) ? cur : best))[0];
    setDrag(null);
    setDetent(pick);
  };

  const edgeOpacity = wide ? 1 : Math.max(0, Math.min(1, (y - (top('half') - 96)) / 96));
  return (
    <div
      ref={ref}
      className={`sheet${drag == null ? ' settling' : ''}`}
      style={{ transform: `translateY(${y}px)` }}
      onPointerDown={onDown}
      onPointerMove={onMove}
      onPointerUp={onUp}
      onPointerCancel={onUp}
    >
      <div className="sheet-edge" style={{ opacity: edgeOpacity, visibility: edgeOpacity === 0 ? 'hidden' : 'visible' }}>
        {edge}
      </div>
      <div className="sheet-grab" onDoubleClick={() => setDetent(detent === 'peek' ? 'half' : 'peek')}>
        <Ruler />
      </div>
      <div ref={bodyRef} className="sheet-body" style={wide ? undefined : { maxHeight: h - y - GRAB }}>
        {children}
      </div>
    </div>
  );
}
