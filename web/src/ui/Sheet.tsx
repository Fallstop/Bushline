import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { setCover } from '../map/controller';
import { startPlan } from '../planner/navigation';
import { currentPage, useApp, visit, type Detent } from '../state/store';
import { Ruler } from './Ruler';

const GRAB = 30;
/** A fling faster than this (px/ms) moves one detent. */
const FLING = 0.6;

export function useWide() {
  const test = () => window.innerWidth >= 560 && window.innerWidth > window.innerHeight;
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
 * by its ruler handle or the page header. Up to 400 px wide in landscape.
 */
export function Sheet({ children, edge, pageKey }: { children: ReactNode; edge: ReactNode; pageKey: string }) {
  const wide = useWide();
  const { detent, setDetent } = useApp();
  const active = useApp(currentPage);
  const home = active.page === 'home';
  const [content, setContent] = useState(0);
  const ref = useRef<HTMLDivElement>(null);
  const bodyRef = useRef<HTMLDivElement>(null);
  const [h, setH] = useState(window.innerHeight);
  const [peek, setPeek] = useState(96);
  const [headerHeight, setHeaderHeight] = useState(0);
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
    const body = bodyRef.current;
    if (!body) return;
    const page = body.firstElementChild;
    const memory = visit(currentPage(useApp.getState()));
    // Results and guide content may arrive after the first layout.
    let restore = memory.scroll ?? 0;
    body.scrollTop = restore;
    const record = () => { if (!restore) memory.scroll = body.scrollTop; };
    const cancel = () => { restore = 0; };
    body.addEventListener('scroll',record);
    body.addEventListener('pointerdown',cancel);
    body.addEventListener('wheel',cancel);
    const header = () => body.querySelector<HTMLElement>('[data-peek]') ?? body.querySelector<HTMLElement>('.page-header');
    const measure = () => {
      if (restore) {
        body.scrollTop = restore;
        if (Math.abs(body.scrollTop - restore) < 1) restore = 0;
      }
      const safe = parseFloat(getComputedStyle(body).paddingBottom) || 0;
      const nextHeight = (page?.scrollHeight ?? 0) + safe + GRAB;
      if (nextHeight > 0) setContent(nextHeight);
      const el = header();
      if (el) {
        // offsetTop may be relative to the sheet or to an animated page. Both rects share
        // the same coordinate system, including while a drag or page transition is running.
        const height = el.classList.contains('search-anchor') ? el.offsetHeight
          : el.getBoundingClientRect().bottom - body.getBoundingClientRect().top + body.scrollTop;
        setHeaderHeight(Math.ceil(height));
        setPeek(GRAB + Math.ceil(height) + Math.max(10, safe - 12));
      } else {
        setHeaderHeight(0);
        setPeek(Math.min(144, nextHeight));
      }
    };
    measure();
    const ro = new ResizeObserver(measure);
    const el = header();
    if (el) ro.observe(el);
    if (page) ro.observe(page);
    return () => {
      ro.disconnect();
      body.removeEventListener('scroll',record);
      body.removeEventListener('pointerdown',cancel);
      body.removeEventListener('wheel',cancel);
    };
  }, [pageKey, wide]);

  const top = useCallback(
    (d: Detent) => {
      const safeTop = 8;
      const positions = { peek: Math.max(safeTop, h - peek), half: Math.max(safeTop, Math.min(h - peek, Math.max(h * 0.5, h - content))), full: Math.max(safeTop, h - Math.max(content, peek)) };
      // A detent within 24 px of the one below it is dropped.
      if (d === 'full' && positions.half - positions.full < 24) return positions.half;
      return positions[d];
    },
    [h, peek, content],
  );

  const y = drag ?? top(detent);

  useLayoutEffect(() => {
    if (detent === 'peek' && !wide) bodyRef.current?.scrollTo({ top: 0 });
    if (!wide) return setCover({ left: 0, bottom: h - top(detent) });
    const sheet = ref.current!;
    const update = () => setCover({ left: sheet.offsetWidth + 16, bottom: 0 });
    update();
    const observer = new ResizeObserver(update);
    observer.observe(sheet);
    return () => observer.disconnect();
  }, [wide, h, detent, top]);

  const handleTap = () => {
    if (home) startPlan({ measuring: true });
    else setDetent(detent === 'peek' ? 'half' : 'peek');
  };
  const tap = useRef(false);
  const swipe = useRef<number | null>(null);
  const onDown = (e: React.PointerEvent) => {
    const target = e.target as HTMLElement;
    tap.current = !!target.closest('.sheet-grab');
    if (wide) return;
    const handle = target.closest('.sheet-grab, [data-grab]');
    if (!handle || target.closest('button, input, a, select')) return;
    handle.setPointerCapture(e.pointerId);
    track.current = { start: e.clientY, from: y, samples: [[e.timeStamp, e.clientY]] };
  };
  const onMove = (e: React.PointerEvent) => {
    const t = track.current;
    if (!t) return;
    if (tap.current && Math.abs(e.clientY - t.start) <= 4) return;
    tap.current = false;
    t.samples.push([e.timeStamp, e.clientY]);
    if (t.samples.length > 6) t.samples.shift();
    const next = t.from + e.clientY - t.start;
    setDrag(Math.min(h - GRAB - 20, Math.max(top('full') - 40, next)));
  };
  const onUp = (e: React.PointerEvent) => {
    const t = track.current;
    track.current = null;
    // Touch browsers can synthesize a click *after* pointerup. Moving the sheet
    // under that click would activate whichever button replaced the ruler.
    if (t && tap.current) return setDrag(null);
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

  // The safe area belongs to the sheet background, outside the visible header.
  // Keep the body scrollable so a swipe or tab into the next section can open it.
  const collapsed = !wide && drag == null && detent === 'peek' && headerHeight > 0;
  const available = Math.max(0, h - y - GRAB);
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
      <div className="sheet-grab" role="button" tabIndex={0}
        aria-label={home ? 'Measure distance on the map' : 'Expand or collapse the panel'}
        title={home ? 'Tap to measure distance' : 'Drag to resize'}
        onClick={(e) => { if (tap.current || e.detail === 0) handleTap(); }}
        aria-keyshortcuts={wide ? undefined : 'ArrowUp ArrowDown'}
        onKeyDown={(e) => {
          if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); handleTap(); }
          if (!wide && (e.key === 'ArrowUp' || e.key === 'ArrowDown')) {
            e.preventDefault();
            setDetent(e.key === 'ArrowUp' ? 'full' : 'peek');
          }
        }}>
        <Ruler />
      </div>
      <div ref={bodyRef} className={collapsed ? 'sheet-body collapsed' : 'sheet-body'}
        style={wide ? undefined : { maxHeight: collapsed ? Math.min(headerHeight, available) : available }}
        onWheel={collapsed ? (e) => { if (e.deltaY > 0) setDetent('half'); } : undefined}
        onTouchStart={collapsed ? (e) => {
          swipe.current = e.touches.length === 1 && !(e.target as HTMLElement).closest('[data-grab]') ? e.touches[0].clientY : null;
        } : undefined}
        onTouchMove={collapsed ? (e) => {
          if (swipe.current != null && e.touches.length === 1 && e.touches[0].clientY < swipe.current - 10) {
            swipe.current = null;
            setDetent('half');
          }
        } : undefined}
        onFocusCapture={collapsed ? (e) => {
          if (e.target.matches(':focus-visible') && !e.target.closest('[data-peek], .page-header')) setDetent('half');
        } : undefined}>
        {children}
      </div>
    </div>
  );
}
