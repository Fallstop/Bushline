import type { App } from '../app';
import type { Menu, Side } from '../state';
import { nativeScale } from '../view/camera';
import { h } from './dom';

const $ = <T extends HTMLElement>(sel: string) => document.querySelector<T>(sel)!;
let jumpFor = '';

export function bindControls(app: App): void {
  const select = $<HTMLSelectElement>('#scene');
  select.replaceChildren(...app.b.sections.map((s) => h('option', { value: s.id }, s.label)));
  select.disabled = false;
  select.addEventListener('change', () => app.set({ section: select.value, x: 0.5, y: 0.5, zoom: null, picker: null }));

  for (const strip of document.querySelectorAll<HTMLButtonElement>('.strip')) {
    strip.addEventListener('click', () => {
      const side = strip.dataset.side as Side;
      app.set({ picker: app.st.picker === side ? null : side, menu: null });
    });
  }

  document.addEventListener('click', (e) => {
    const t = e.target as HTMLElement;
    const act = t.closest<HTMLElement>('[data-act]');
    const menu = t.closest<HTMLElement>('button[data-menu]');
    if (act) run(app, act.dataset.act!, act.dataset.v);
    if (menu) {
      const m = menu.dataset.menu as Menu;
      app.set({ menu: app.st.menu === m ? null : m, picker: null });
      return;
    }
    // Clicking outside an open popover closes it.
    if (app.st.menu && !t.closest('.pop')) app.set({ menu: null });
  });

  $('#stage').addEventListener('pointerdown', () => {
    if (app.st.picker || app.st.menu) app.set({ picker: null, menu: null });
  });

  document.addEventListener('keydown', (e) => {
    if (e.key !== 'Escape') return;
    if (app.st.picker) app.closePicker();
    else if (app.st.menu) {
      const m = app.st.menu;
      app.set({ menu: null });
      document.querySelector<HTMLElement>(`[data-menu="${m}"]`)?.focus();
    } else if (app.st.ledger) {
      app.set({ ledger: null });
      $('.ledger-btn').focus();
    } else return;
    e.preventDefault();
  });
}

function run(app: App, act: string, v?: string): void {
  switch (act) {
    case 'layout': app.set({ layout: v === 'split' ? 'split' : 'wipe' }); break;
    case 'grid': app.set({ grid: !app.st.grid }); break;
    case 'exact': app.set({ exact: !app.st.exact }); break;
    case 'zoom-in': app.zoomBy(1.6); break;
    case 'zoom-out': app.zoomBy(1 / 1.6); break;
    case 'native': app.native(); break;
    case 'fit': app.flyTo(0.5, 0.5, null); break;
    case 'ledger': app.set({ ledger: app.st.ledger ? null : 'chart', picker: null, menu: null }); break;
    case 'jump': {
      const hs = app.section.hotspots.find((x) => x.id === v);
      if (hs) {
        app.set({ menu: null });
        app.flyTo(hs.x, hs.y, nativeScale(app.section) * 2);
      }
      break;
    }
    default: break;
  }
}

export function renderControls(app: App): void {
  const st = app.st, sec = app.section;
  $<HTMLSelectElement>('#scene').value = st.section;
  const jump = $('#jump');
  if (jumpFor !== sec.id) {
    jumpFor = sec.id;
    jump.replaceChildren(
      ...sec.hotspots.map((hs) => h('button', { type: 'button', class: 'hot', 'data-act': 'jump', 'data-v': hs.id, title: `Centre on ${hs.label} at 2× native pixels` }, hs.label)),
    );
    if (!sec.hotspots.length) jump.append(h('span', { class: 'hot-none' }, 'No features listed for this scene'));
  }
  for (const b of document.querySelectorAll<HTMLElement>('[data-act="layout"]')) b.setAttribute('aria-pressed', String(b.dataset.v === st.layout));
  $('[data-act="grid"]').setAttribute('aria-pressed', String(st.grid));
  $('[data-act="exact"]').setAttribute('aria-pressed', String(st.exact));
  $('.ledger-btn').setAttribute('aria-expanded', String(!!st.ledger));
  for (const b of document.querySelectorAll<HTMLElement>('button[data-menu]')) b.setAttribute('aria-expanded', String(st.menu === b.dataset.menu));
  app.root.dataset.openMenu = st.menu ?? '';
  app.root.dataset.openPicker = st.picker ?? '';
  app.root.dataset.layout = st.layout;
  const credit = $('#credit-text');
  const text = app.b.attribution || 'Attribution missing from this benchmark bundle.';
  if (credit.textContent !== text) credit.textContent = text;
}
