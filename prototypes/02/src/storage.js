// Storage: simulated device usage, magnified pack breakdown and per-pack management.
window.BL = window.BL || {};
BL.storage = (() => {
  const G = BL.geo, V = BL.view, M = BL.map, D = BL.data, A = BL.app, S = BL.state;
  const list = [];
  let confirmId = null, checking = null, seq = 0;
  const layer = (id) => D.LAYERS.find((l) => l.id === id);
  const size = (p) => Object.values(p.mb).reduce((s, v) => s + v, 0);
  const totalMb = () => list.reduce((s, p) => s + size(p), 0);
  const freeGb = () => D.DEVICE.totalGb - D.DEVICE.otherGb - totalMb() / 1000;

  function add(p) {
    list.unshift({ id: `pk-${++seq}`, date: 'Today', onMap: true, ...p });
    coverage();
  }
  function coverage() {
    const ids = new Set();
    list.filter((p) => p.onMap).forEach((p) => p.cells.forEach((c) => ids.add(c)));
    M.coverage([...ids]);
  }

  function byLayer() {
    const out = {};
    list.forEach((p) => { for (const k in p.mb) out[k] = (out[k] || 0) + p.mb[k]; });
    return out;
  }
  function deviceBlock() {
    const used = totalMb(), dev = D.DEVICE, other = dev.otherGb / dev.totalGb * 100, mine = Math.max(used / 1000 / dev.totalGb * 100, 1.2);
    const bl = byLayer();
    return `<div class="device">
      <div class="dev-top"><div><small>Bushline packs</small><b>${G.fmt.mb(used)}</b></div>
        <div class="dev-free"><small>Free on device</small><b>${freeGb().toFixed(1)} GB</b></div></div>
      <div class="devbar" role="img" aria-label="Device storage: other apps ${dev.otherGb} GB, Bushline ${G.fmt.mb(used)}, ${freeGb().toFixed(1)} GB free of ${dev.totalGb} GB">
        <i class="other" style="width:${other}%"></i><i class="mine" style="width:${mine}%"></i></div>
      <svg class="loupe" viewBox="0 0 100 14" preserveAspectRatio="none" aria-hidden="true">
        <path d="M${other} 0L0 14H100L${other + mine} 0Z"/></svg>
      <div class="stack big" role="img" aria-label="Bushline storage by layer">${D.LAYERS.filter((L) => bl[L.id]).map((L) => `<i style="flex:${bl[L.id]};--c:${L.color};--f:100%"></i>`).join('') || '<i class="none"></i>'}</div>
      <ul class="legend">${D.LAYERS.filter((L) => bl[L.id]).map((L) => `<li><i class="sw" style="--c:${L.color}"></i>${L.name}<b>${G.fmt.mb(bl[L.id])}</b></li>`).join('')}</ul>
      <p class="fine">Simulated device · ${dev.otherGb} GB used by other apps of ${dev.totalGb} GB.</p></div>`;
  }

  function packCard(p) {
    const total = size(p), names = Object.keys(p.mb).map((k) => layer(k).name).join(' · ');
    const confirm = confirmId === p.id;
    return `<article class="pack" aria-label="${G.esc(p.name)}">
      <header><h3>${G.esc(p.name)}</h3><b>${G.fmt.mb(total)}</b></header>
      <div class="stack thin">${Object.keys(p.mb).map((k) => `<i style="flex:${p.mb[k]};--c:${layer(k).color};--f:100%"></i>`).join('')}</div>
      <p class="meta">${names} · z8–${p.maxZ} · ${Math.round(p.areaKm2)} km² · Saved ${p.date}</p>
      ${p.onMap ? '' : '<p class="meta note">Outside this demo map, so it cannot be shown.</p>'}
      ${confirm ? `<div class="confirm" role="alertdialog" aria-label="Delete pack"><p>Delete ${G.fmt.mb(total)} from this device? You can download it again later.</p>
        <div class="btn-row two"><button class="btn danger" data-act="st-del-yes" data-id="${p.id}">Delete pack</button>
        <button class="btn" data-act="st-del-no">Keep pack</button></div></div>`
    : `<div class="btn-row wrap">
        ${p.onMap ? `<button class="btn sm" data-act="st-show" data-id="${p.id}"><svg class="ic"><use href="#i-map"/></svg>Show on map</button>` : ''}
        <button class="btn sm" data-act="st-update" data-id="${p.id}" ${checking === p.id ? 'disabled' : ''}><svg class="ic"><use href="#i-refresh"/></svg>${checking === p.id ? 'Checking…' : 'Check updates'}</button>
        ${p.mb.img ? `<button class="btn sm" data-act="st-noimg" data-id="${p.id}">Remove imagery · ${G.fmt.mb(p.mb.img)}</button>` : ''}
        <button class="btn sm icon-only" data-act="st-del" data-id="${p.id}" aria-label="Delete ${G.esc(p.name)}"><svg class="ic"><use href="#i-trash"/></svg></button></div>`}
    </article>`;
  }

  function render(host) {
    host = host || document.getElementById('storageHost');
    if (!host) return;
    host.innerHTML = deviceBlock() + `<h3 class="eyebrow sect">Packs on this device</h3>`
      + (list.length ? list.map(packCard).join('') : `<div class="empty-card"><p>No offline packs yet.</p>
        <button class="btn primary" data-act="pk-view" data-v="plan">Plan a pack</button></div>`);
  }
  const find = (el) => list.find((p) => p.id === el.dataset.id);

  Object.assign(A.actions, {
    'st-show': (el) => {
      const p = find(el), cs = p.cells.map(G.cellCenter);
      S.overlays.coverage = true; document.getElementById('app').classList.remove('no-coverage');
      A.setTab('map');
      V.fit(cs.map((c) => c.x), cs.map((c) => c.y), 30);
      A.toast('Hatched area shows simulated offline coverage');
    },
    'st-update': (el) => {
      checking = el.dataset.id; render();
      setTimeout(() => { checking = null; render(); A.toast('Up to date · no newer tiles (simulated)'); }, 1100);
    },
    'st-noimg': (el) => {
      const p = find(el), mb = p.mb.img;
      delete p.mb.img; render();
      A.toast(`Imagery removed · ${G.fmt.mb(mb)} freed`, () => { p.mb.img = mb; render(); });
    },
    'st-del': (el) => { confirmId = el.dataset.id; render(); },
    'st-del-no': () => { confirmId = null; render(); },
    'st-del-yes': (el) => {
      const i = list.findIndex((p) => p.id === el.dataset.id), [p] = list.splice(i, 1);
      confirmId = null; coverage(); BL.packs.state.view = 'storage';
      A.actions['pk-view']({ dataset: { v: 'storage' } });
      A.toast(`Deleted · ${G.fmt.mb(size(p))} freed`, () => { list.splice(i, 0, p); coverage(); A.actions['pk-view']({ dataset: { v: 'storage' } }); });
    },
  });

  function init() {
    D.PACKS.forEach((p) => {
      if (p.area) {
        const cells = G.corridorCells(A.route(p.area.route), p.area.width), est = BL.packs.estimate(cells, p.layers, p.maxZ);
        list.push({ ...p, cells, mb: est.mb, areaKm2: est.areaKm2 });
      } else list.push({ ...p, cells: [], mb: { ...p.fixedMb } });
    });
    coverage();
  }
  return { init, add, render, freeGb, list };
})();
