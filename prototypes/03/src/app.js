// App shell: tabs, stacked panels, toasts and boot order.
const $ = (s, r = document) => r.querySelector(s);
const $$ = (s, r = document) => [...r.querySelectorAll(s)];
const icon = (id, cls = '') => `<svg class="ic ${cls}"><use href="#i-${id}"/></svg>`;

const App = {
  tab: 'map',
  routes: [],
  follow: null,
  views: {},
  go(tab) {
    while ($('#overlay').children.length) $('#overlay').lastChild.remove();
    this.tab = tab;
    $$('.tab').forEach(t => t.setAttribute('aria-selected', String(t.dataset.tab === tab)));
    $$('.view').forEach(v => (v.hidden = v.id !== 'v-' + tab));
    const v = this.views[tab];
    if (v && v.show) v.show();
  },
  // Pushes a panel; render(body) fills it and may return a cleanup function.
  open(title, render) {
    const p = document.createElement('section');
    p.className = 'panel';
    p.setAttribute('role', 'dialog');
    p.setAttribute('aria-label', title);
    p.innerHTML = `<div class="panel-head"><button class="icon-btn back" aria-label="Back">${icon('back')}</button>
      <span class="eyebrow">${title}</span></div><div class="scroll"><div class="panel-body"></div></div>`;
    $('#overlay').appendChild(p);
    $('.back', p).onclick = () => this.back();
    p._cleanup = render($('.panel-body', p), p);
    $('.back', p).focus({ preventScroll: true });
    return p;
  },
  back() {
    const p = $('#overlay').lastElementChild;
    if (!p) return;
    if (typeof p._cleanup === 'function') p._cleanup();
    p.classList.add('out');
    setTimeout(() => p.remove(), 200);
  },
  toast(msg, ic = 'check') {
    const t = $('#toast');
    t.innerHTML = icon(ic) + `<span>${msg}</span>`;
    t.classList.add('show');
    clearTimeout(this._t);
    this._t = setTimeout(() => t.classList.remove('show'), 2600);
  },
  setLive(on) {
    const tab = $('.tab[data-tab="follow"]');
    const dot = $('.live', tab);
    if (on && !dot) tab.insertAdjacentHTML('beforeend', '<span class="live" aria-label="Following"></span>');
    if (!on && dot) dot.remove();
  },
};

function openHike(id) {
  const h = HIKES.find(x => x.id === id);
  if (h.mapped) return Guide.openKepler();
  App.open(h.kind, body => {
    body.innerHTML = `<div class="eyebrow">${h.region}</div><h2 class="title">${h.name}</h2>
      <div class="cat"><b>${h.km} km</b> · ${h.days}</div>
      <div class="card empty-card"><p class="serif">This track is listed but not mapped in this concept.</p>
      <p class="prose">The prototype draws one illustrative area around the Kepler Track. Open it to try sections, huts and following.</p>
      <button class="btn primary block" id="to-kepler">Open Kepler Track</button></div>`;
    $('#to-kepler', body).onclick = () => { App.back(); setTimeout(() => Guide.openKepler(), 220); };
  });
}

function boot() {
  const T = buildTerrain();
  Track.init(T);
  MapKit.init(T, $('#app'));
  App.T = T;
  App.views = { map: Explore, guide: Guide, offline: Offline, follow: Follow };
  Explore.init();
  Guide.init();
  Offline.init();
  Follow.init();
  Gnss.init();
  $('#mw-main').classList.remove('loading');
  $$('.tab').forEach(t => (t.onclick = () => App.go(t.dataset.tab)));
  $('.tabbar').addEventListener('keydown', e => {
    if (!['ArrowLeft', 'ArrowRight'].includes(e.key)) return;
    const tabs = $$('.tab'), i = tabs.indexOf(document.activeElement);
    const n = tabs[(i + (e.key === 'ArrowRight' ? 1 : tabs.length - 1)) % tabs.length];
    n.focus();
    n.click();
  });
  document.addEventListener('keydown', e => { if (e.key === 'Escape') App.back(); });
  App.go('map');
  // Paint the other layers when idle so switching feels instant.
  setTimeout(() => ['osm', 'imagery'].forEach(k => MapKit.paint(k)), 1200);
}

requestAnimationFrame(() => setTimeout(boot, 30));
