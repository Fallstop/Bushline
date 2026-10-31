'use strict';
// Router, sheet sizing, global actions and boot.
(() => {
  const A = BL.$('#app'), M = BL.map;
  const st = (BL.st = { view: 'explore', tab: 'explore', params: {}, sel: { type: 'hike', id: 'tnc' }, sheet: null });
  const SNAP = { collapsed: 118, peek: 300, mid: 400, tall: 566 };

  const hydrateIcons = (root = A) => root.querySelectorAll('i[data-icon]').forEach((i) => (i.outerHTML = BL.icon(i.dataset.icon)));
  const defaultTop = () => `
    <div class="wordmark" aria-label="Bushline"><i></i><span>Bushline</span></div>
    <button class="search" data-act="search" aria-label="Search huts, tracks and peaks"><i data-icon="search"></i><span class="ellip">Search huts, tracks</span></button>
    <button class="fixchip" data-act="tab" data-tab="gnss" aria-label="Simulated GNSS fix, open satellites"><span class="dotfix"></span><span class="fixv">±${Math.round(BL.sim.acc)} m</span></button>`;

  function fullH() {
    return A.clientHeight - 26 - BL.$('#top').offsetHeight - (A.dataset.nav === 'on' ? 66 : 0);
  }
  function sizeSheet(h) {
    const v = BL.views[st.view];
    const def = typeof v.sheet === 'function' ? v.sheet() : v.sheet;
    const want = h ?? (st.sheet === 'full' ? fullH() : SNAP[st.sheet || def] ?? fullH());
    const px = Math.round(BL.clamp(want, 0, fullH()));
    A.style.setProperty('--sheet-h', px + 'px');
    A.style.setProperty('--top-h', BL.$('#top').offsetHeight + 'px');
    A.classList.toggle('sheet-full', px > 470);
    const hd = BL.$('.handle');
    hd.hidden = v.handle === false;
    hd.setAttribute('aria-expanded', String(!!st.sheet && st.sheet !== 'collapsed'));
    hd.setAttribute('aria-label', st.sheet === 'collapsed' ? 'Expand panel' : 'Collapse panel');
    M.setInset(px, BL.$('#top').offsetHeight);
  }

  function render() {
    const v = BL.views[st.view];
    A.dataset.view = st.view;
    A.dataset.nav = v.nav === false ? 'off' : 'on';
    BL.$$('.nav button').forEach((b) => (b.dataset.tab === st.tab ? b.setAttribute('aria-current', 'page') : b.removeAttribute('aria-current')));
    BL.$('#top').innerHTML = (v.top || defaultTop)();
    BL.$('#sheet-body').innerHTML = v.body();
    BL.$('#sheet').setAttribute('aria-label', v.label || 'Details panel');
    hydrateIcons();
    sizeSheet();
    BL.$('#sheet-body').scrollTop = 0;
    if (v.mount) v.mount();
  }
  function refresh() {
    const v = BL.views[st.view], body = BL.$('#sheet-body'), y = body.scrollTop;
    body.innerHTML = v.body();
    hydrateIcons(body);
    if (v.mount) v.mount();
    body.scrollTop = y;
  }
  function go(view, params = {}) {
    const prev = BL.views[st.view];
    if (prev && prev.leave && view !== st.view) prev.leave();
    st.view = view;
    st.params = params;
    st.sheet = null;
    const v = BL.views[view];
    if (v.tab) st.tab = v.tab;
    closeModal();
    if (v.enter) v.enter(params);
    render();
  }

  let toastT = 0, toastFn = null;
  function toast(msg, action, fn) {
    const t = BL.$('#toast');
    toastFn = fn || null;
    t.innerHTML = `<span>${BL.esc(msg)}</span>` + (action ? `<button data-act="toastAction">${BL.esc(action)}</button>` : '');
    t.hidden = false;
    clearTimeout(toastT);
    toastT = setTimeout(() => (t.hidden = true), action ? 5000 : 2600);
  }
  function openModal(html) {
    const m = BL.$('#modal');
    m.innerHTML = `<div class="modal-scrim" data-act="closeModal" aria-hidden="true"></div><div class="modal-card" role="dialog" aria-modal="true">${html}</div>`;
    m.hidden = false;
    hydrateIcons(m);
    m.querySelector('.modal-card button, .modal-card [tabindex]')?.focus();
  }
  function closeModal() {
    const m = BL.$('#modal');
    m.hidden = true;
    m.innerHTML = '';
  }

  Object.assign(BL, { go, render, refresh, toast, openModal, closeModal, sizeSheet, hydrateIcons });

  Object.assign(BL.act, {
    tab: (el) => go(el.dataset.tab),
    search: () => go('hikes', { focus: true }),
    sheet: () => {
      if (dragged) return void (dragged = false);
      const v = BL.views[st.view];
      const def = typeof v.sheet === 'function' ? v.sheet() : v.sheet;
      st.sheet = st.sheet ? null : def === 'tall' || def === 'full' ? 'collapsed' : 'tall';
      sizeSheet();
    },
    zoomin: () => M.zoomBy(1.6),
    zoomout: () => M.zoomBy(1 / 1.6),
    north: () => M.flyTo({ rot: 0 }),
    locate: () => {
      M.setMark('you', { ...BL.sim, brg: 64 }, 'you');
      M.flyTo({ cx: BL.sim.x, cy: BL.sim.y, s: Math.max(M.view.s, 3), rot: 0 });
      toast(`Simulated position · ±${Math.round(BL.sim.acc)} m`);
    },
    closeModal,
    toastAction: () => {
      BL.$('#toast').hidden = true;
      if (toastFn) toastFn();
    },
  });

  // Delegated clicks: every interactive element routes through BL.act.
  A.addEventListener('click', (e) => {
    const t = e.target.closest('[data-act]');
    if (!t || !A.contains(t) || t.disabled) return;
    const f = BL.act[t.dataset.act];
    if (f) f(t, e);
    else console.warn('Unhandled action', t.dataset.act);
  });
  A.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && !BL.$('#modal').hidden) closeModal();
    const t = e.target;
    // SVG elements acting as buttons need keyboard activation by hand.
    if ((e.key === 'Enter' || e.key === ' ') && t.getAttribute && t.getAttribute('role') === 'button' && t.tagName.toLowerCase() !== 'button') {
      e.preventDefault();
      t.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    }
  });

  // Sheet handle drag, snapping to the nearest stop.
  let dragged = false;
  const handle = BL.$('.handle');
  handle.addEventListener('pointerdown', (e) => {
    const y0 = e.clientY, h0 = BL.$('#sheet').offsetHeight;
    handle.setPointerCapture(e.pointerId);
    BL.$('#sheet').style.transition = 'none';
    const move = (ev) => {
      if (Math.abs(ev.clientY - y0) > 6) dragged = true;
      if (dragged) A.style.setProperty('--sheet-h', BL.clamp(h0 - (ev.clientY - y0), 90, fullH()) + 'px');
    };
    const up = (ev) => {
      handle.removeEventListener('pointermove', move);
      handle.removeEventListener('pointerup', up);
      BL.$('#sheet').style.transition = '';
      if (!dragged) return;
      const h = h0 - (ev.clientY - y0);
      const opts = { collapsed: SNAP.collapsed, peek: SNAP.peek, tall: SNAP.tall, full: fullH() };
      st.sheet = Object.entries(opts).sort((a, b) => Math.abs(a[1] - h) - Math.abs(b[1] - h))[0][0];
      sizeSheet();
      setTimeout(() => (dragged = false), 0);
    };
    handle.addEventListener('pointermove', move);
    handle.addEventListener('pointerup', up);
  });

  M.build(BL.$('#mapwrap'));
  M.setOverlay('grid', false);
  BL.$('#map').addEventListener('userpan', () => BL.followPanned && BL.followPanned());
  M.onTap((x, y, poi) => {
    const v = BL.views[st.view];
    if (v.tap) v.tap(x, y, poi);
    else BL.views.explore.tap(x, y, poi, true);
  });
  let lastS = 0;
  M.onView((view) => {
    const n = BL.$('.north-needle');
    if (n) n.style.transform = `rotate(${-view.rot}deg)`;
    // The corridor outline is drawn in map units, so redraw it when the scale changes.
    if (view.s !== lastS && st.view === 'download' && BL.dl) BL.dl.paintMap();
    lastS = view.s;
  });
  hydrateIcons();
  go('explore');
  M.fitLine(BL.data.hike('tnc').line, undefined, undefined, 34);
})();
