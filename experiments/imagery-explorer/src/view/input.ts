/**
 * Pointer, wheel and keyboard gestures on the stage. Reports intent in screen
 * pixels; the stage converts them into camera changes.
 */
export interface Gestures {
  pan(dx: number, dy: number): void;
  zoom(factor: number, sx: number, sy: number): void;
  key(e: KeyboardEvent): boolean;
}

export function attachInput(el: HTMLElement, g: Gestures): void {
  const pts = new Map<number, { x: number; y: number }>();
  let lastTap = 0;
  let moved = false;

  const local = (e: { clientX: number; clientY: number }) => {
    const r = el.getBoundingClientRect();
    return { x: e.clientX - r.left, y: e.clientY - r.top };
  };

  el.addEventListener('pointerdown', (e) => {
    if ((e.target as HTMLElement).closest('[data-no-pan]')) return;
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    el.setPointerCapture(e.pointerId);
    pts.set(e.pointerId, local(e));
    moved = false;
    el.classList.add('dragging');
  });

  el.addEventListener('pointermove', (e) => {
    const prev = pts.get(e.pointerId);
    if (!prev) return;
    const cur = local(e);
    if (pts.size === 1) {
      if (Math.abs(cur.x - prev.x) + Math.abs(cur.y - prev.y) > 0) moved = true;
      g.pan(cur.x - prev.x, cur.y - prev.y);
    } else if (pts.size === 2) {
      const other = [...pts.entries()].find(([id]) => id !== e.pointerId)?.[1];
      if (other) {
        const d0 = Math.hypot(prev.x - other.x, prev.y - other.y);
        const d1 = Math.hypot(cur.x - other.x, cur.y - other.y);
        const mx0 = (prev.x + other.x) / 2, my0 = (prev.y + other.y) / 2;
        const mx1 = (cur.x + other.x) / 2, my1 = (cur.y + other.y) / 2;
        g.pan(mx1 - mx0, my1 - my0);
        if (d0 > 0) g.zoom(d1 / d0, mx1, my1);
        moved = true;
      }
    }
    pts.set(e.pointerId, cur);
  });

  const end = (e: PointerEvent) => {
    if (!pts.has(e.pointerId)) return;
    const p = pts.get(e.pointerId)!;
    pts.delete(e.pointerId);
    if (pts.size === 0) {
      el.classList.remove('dragging');
      if (!moved && e.type === 'pointerup') {
        const now = performance.now();
        if (now - lastTap < 320) { g.zoom(2, p.x, p.y); lastTap = 0; }
        else lastTap = now;
      }
    }
  };
  el.addEventListener('pointerup', end);
  el.addEventListener('pointercancel', end);

  el.addEventListener('wheel', (e) => {
    e.preventDefault();
    const p = local(e);
    const delta = e.deltaMode === 1 ? e.deltaY * 16 : e.deltaY;
    g.zoom(Math.exp(-delta * 0.0018), p.x, p.y);
  }, { passive: false });

  el.addEventListener('keydown', (e) => {
    if (e.target !== el) return;
    if (g.key(e)) e.preventDefault();
  });
}
