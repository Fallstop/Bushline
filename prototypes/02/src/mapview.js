// Map viewport: transform, gestures, screen↔world conversion and the scale ruler.
window.BL = window.BL || {};
BL.view = (() => {
  const G = BL.geo;
  const v = { cx: 560, cy: 560, s: 0.6, rot: 0, tilt: 0, top: 96, bottom: 220 };
  let vp, world, listeners = [], tapHandler = null, animId = 0;

  function focus() {
    const w = vp.clientWidth, h = vp.clientHeight;
    return { x: w / 2, y: v.top + (h - v.top - v.bottom) / 2 };
  }
  function apply() {
    const f = focus();
    vp.style.perspectiveOrigin = `${f.x}px ${f.y}px`;
    world.style.transform = `translate(${f.x}px,${f.y}px) rotateX(${v.tilt}deg) rotate(${-v.rot}deg) scale(${v.s}) translate(${-v.cx}px,${-v.cy}px)`;
    listeners.forEach((fn) => fn(v));
  }
  function toWorld(px, py) {
    const f = focus(), r = (v.rot * Math.PI) / 180, qx = (px - f.x) / v.s, qy = (py - f.y) / v.s;
    return { x: v.cx + qx * Math.cos(r) - qy * Math.sin(r), y: v.cy + qx * Math.sin(r) + qy * Math.cos(r) };
  }
  const clampS = (s) => Math.max(0.42, Math.min(3.2, s));
  function zoomAt(px, py, factor) {
    const before = toWorld(px, py);
    v.s = clampS(v.s * factor);
    const after = toWorld(px, py);
    v.cx += before.x - after.x; v.cy += before.y - after.y;
    bound(); apply();
  }
  // Keep the map filling the viewport when north-up and flat; looser limits otherwise.
  function bound() {
    const W = BL.terrain.W, H = BL.terrain.H, f = focus();
    if (v.rot || v.tilt) { v.cx = Math.max(0, Math.min(W, v.cx)); v.cy = Math.max(0, Math.min(H, v.cy)); return; }
    const clamp = (c, lo, hi) => (lo > hi ? (lo + hi) / 2 : Math.max(lo, Math.min(hi, c)));
    v.cx = clamp(v.cx, f.x / v.s, W - (vp.clientWidth - f.x) / v.s);
    v.cy = clamp(v.cy, f.y / v.s, H - (vp.clientHeight - f.y) / v.s);
  }
  function set(next, animate = true) {
    cancelAnimationFrame(animId);
    const reduce = matchMedia('(prefers-reduced-motion: reduce)').matches;
    if (!animate || reduce) { Object.assign(v, next); bound(); apply(); return; }
    const from = { ...v }, t0 = performance.now(), dur = 520;
    let dRot = ((next.rot ?? v.rot) - from.rot + 540) % 360 - 180;
    const step = (t) => {
      const k = Math.min(1, (t - t0) / dur), e = 1 - Math.pow(1 - k, 3);
      for (const key of ['cx', 'cy', 's', 'tilt']) if (next[key] !== undefined) v[key] = from[key] + (next[key] - from[key]) * e;
      if (next.rot !== undefined) v.rot = (from.rot + dRot * e + 360) % 360;
      bound(); apply();
      if (k < 1) animId = requestAnimationFrame(step);
    };
    animId = requestAnimationFrame(step);
  }
  function fit(xs, ys, pad = 40) {
    const w = vp.clientWidth - pad * 2, h = vp.clientHeight - v.top - v.bottom - pad * 2;
    const minX = Math.min(...xs), maxX = Math.max(...xs), minY = Math.min(...ys), maxY = Math.max(...ys);
    const s = clampS(Math.min(w / Math.max(maxX - minX, 40), h / Math.max(maxY - minY, 40)));
    set({ cx: (minX + maxX) / 2, cy: (minY + maxY) / 2, s, rot: 0 });
  }

  function gestures() {
    const ptrs = new Map();
    let start = null, moved = false, pinch = null;
    vp.addEventListener('pointerdown', (e) => {
      if (e.target.closest('button')) return;
      vp.setPointerCapture(e.pointerId);
      ptrs.set(e.pointerId, { x: e.clientX, y: e.clientY });
      cancelAnimationFrame(animId);
      if (ptrs.size === 1) { start = { x: e.clientX, y: e.clientY, cx: v.cx, cy: v.cy }; moved = false; }
      if (ptrs.size === 2) {
        const [a, b] = [...ptrs.values()];
        pinch = { d: Math.hypot(a.x - b.x, a.y - b.y), s: v.s };
        moved = true;
      }
    });
    vp.addEventListener('pointermove', (e) => {
      if (!ptrs.has(e.pointerId)) return;
      ptrs.set(e.pointerId, { x: e.clientX, y: e.clientY });
      const rect = vp.getBoundingClientRect();
      if (pinch && ptrs.size === 2) {
        const [a, b] = [...ptrs.values()], d = Math.hypot(a.x - b.x, a.y - b.y);
        zoomAt((a.x + b.x) / 2 - rect.left, (a.y + b.y) / 2 - rect.top, clampS(pinch.s * (d / pinch.d)) / v.s);
        return;
      }
      if (!start) return;
      const dx = e.clientX - start.x, dy = e.clientY - start.y;
      if (!moved && Math.hypot(dx, dy) < 7) return;
      moved = true;
      if (v.tilt) { v.cx = start.cx - dx / v.s; v.cy = start.cy - dy / (v.s * 0.6); bound(); apply(); return; }
      const r = (v.rot * Math.PI) / 180;
      v.cx = start.cx - (dx * Math.cos(r) - dy * Math.sin(r)) / v.s;
      v.cy = start.cy - (dx * Math.sin(r) + dy * Math.cos(r)) / v.s;
      bound(); apply();
      BL.app && BL.app.emit('pan');
    });
    const end = (e) => {
      if (!ptrs.has(e.pointerId)) return;
      ptrs.delete(e.pointerId);
      if (ptrs.size < 2) pinch = null;
      if (ptrs.size === 0) {
        if (!moved && tapHandler) {
          const rect = vp.getBoundingClientRect();
          const target = document.elementsFromPoint(e.clientX, e.clientY).find((el) => el.dataset && (el.dataset.cell || el.dataset.poi));
          tapHandler(toWorld(e.clientX - rect.left, e.clientY - rect.top), target || null);
        }
        start = null;
      }
    };
    vp.addEventListener('pointerup', end);
    vp.addEventListener('pointercancel', end);
    vp.addEventListener('wheel', (e) => {
      e.preventDefault();
      const rect = vp.getBoundingClientRect();
      zoomAt(e.clientX - rect.left, e.clientY - rect.top, Math.exp(-e.deltaY * 0.0016));
    }, { passive: false });
    vp.addEventListener('dblclick', (e) => {
      const rect = vp.getBoundingClientRect();
      zoomAt(e.clientX - rect.left, e.clientY - rect.top, 1.8);
    });
    vp.addEventListener('keydown', (e) => {
      const step = 60 / v.s, keys = { ArrowLeft: [-step, 0], ArrowRight: [step, 0], ArrowUp: [0, -step], ArrowDown: [0, step] };
      if (keys[e.key]) { v.cx += keys[e.key][0]; v.cy += keys[e.key][1]; bound(); apply(); e.preventDefault(); }
      if (e.key === '+' || e.key === '=') zoomAt(vp.clientWidth / 2, focus().y, 1.4);
      if (e.key === '-') zoomAt(vp.clientWidth / 2, focus().y, 1 / 1.4);
    });
  }

  // Scale ruler on the baseplate edge: tick spacing is the real map scale at this zoom.
  function ruler(el) {
    const draw = () => {
      const pxPerM = v.s / G.MPU, width = Math.min(el.clientWidth - 70, 260);
      if (v.tilt) { el.innerHTML = '<span class="ruler-note">Scale varies in 3D</span>'; return; }
      const steps = [100, 200, 250, 500, 1000, 2000, 2500, 5000];
      const major = steps.find((m) => m * pxPerM >= 52) || 5000, minor = major / 5;
      let html = '';
      for (let m = 0; m * pxPerM <= width; m += minor) {
        const x = m * pxPerM, isMajor = Math.abs(m % major) < 1e-6;
        html += `<i class="tick${isMajor ? ' major' : ''}" style="left:${x.toFixed(1)}px"></i>`;
        if (isMajor) html += `<b style="left:${x.toFixed(1)}px">${m === 0 ? '0' : m >= 1000 ? m / 1000 + ' km' : m + ' m'}</b>`;
      }
      el.innerHTML = `<span class="ruler-scale">${html}</span>`;
    };
    listeners.push(draw);
    draw();
  }

  function init() {
    vp = document.getElementById('viewport');
    world = document.getElementById('world');
    gestures();
    new ResizeObserver(apply).observe(vp);
    apply();
  }
  return {
    init, apply, set, fit, toWorld, zoomAt, focus, ruler, state: v,
    onChange: (fn) => listeners.push(fn),
    onTap: (fn) => { tapHandler = fn; },
    setInsets: (top, bottom) => { v.top = top; v.bottom = bottom; apply(); },
    zoomBy: (f) => zoomAt(vp.clientWidth / 2, focus().y, f),
  };
})();
