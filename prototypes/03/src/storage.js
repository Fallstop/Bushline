// Storage: what is on the device, updates, deletion and cache.
const Storage = {
  confirm: null,
  autoClear: true,
  usedMb() { return Offline.packs.reduce((s, p) => s + p.mb, 0); },
  freeGb() { return DEVICE.totalGb - DEVICE.otherGb - (this.usedMb() + Offline.cacheMb) / 1000; },
  render() {
    const host = $('#off-st'), used = this.usedMb(), cache = Offline.cacheMb;
    const pct = v => ((v / DEVICE.totalGb) * 100).toFixed(2) + '%';
    host.innerHTML = `<div class="pad">
      <div class="meter-card card">
        <div class="eyebrow">This device · ${DEVICE.totalGb} GB</div>
        <div class="meter" role="img" aria-label="Storage: Bushline ${mbText(used + cache)}, other apps ${DEVICE.otherGb} GB, ${this.freeGb().toFixed(1)} GB free">
          <i class="m-other" style="width:${pct(DEVICE.otherGb)}"></i><i class="m-packs" style="width:max(6px, ${pct(used / 1000)})"></i>
          <i class="m-cache" style="width:max(3px, ${pct(cache / 1000)})"></i></div>
        <div class="meter-key"><span><i class="m-packs"></i>Map packs <b>${mbText(used)}</b></span><span><i class="m-cache"></i>Cache <b>${mbText(cache)}</b></span>
          <span><i class="m-other"></i>Other <b>${DEVICE.otherGb} GB</b></span><span><i class="m-free"></i>Free <b>${this.freeGb().toFixed(1)} GB</b></span></div>
      </div>
      <h3 class="h3">Map packs</h3>
      <div class="packs">${Offline.packs.length ? Offline.packs.map(p => this.pack(p)).join('')
        : `<div class="empty"><p class="serif">No map packs on this device.</p><p class="prose">Save an area before you lose signal.</p>
           <button class="btn primary" id="st-dl">${icon('offline', 'sm')}Choose an area</button></div>`}</div>
      <h3 class="h3">Cache</h3>
      <div class="card cache-row"><div><b>Recently viewed tiles</b><span class="cat">${mbText(cache)} · rebuilt as you browse</span></div>
        <button class="btn ghost" id="st-clear" ${cache ? '' : 'disabled'}>Clear</button></div>
      <div class="switch-row"><span>Remove cached tiles after 30 days</span><button class="switch" role="switch" id="st-auto" aria-checked="${this.autoClear}" aria-label="Remove cached tiles after 30 days"></button></div>
      <p class="caveat">Simulated storage figures.</p></div>`;
    const dl = $('#st-dl', host);
    if (dl) dl.onclick = () => { Offline.seg = 'download'; Offline.show(); };
    $('#st-clear', host).onclick = () => { Offline.cacheMb = 0; App.toast('Cache cleared'); this.render(); };
    $('#st-auto', host).onclick = () => { this.autoClear = !this.autoClear; this.render(); };
    $$('[data-act]', host).forEach(b => (b.onclick = () => this.act(b.dataset.act, b.dataset.id)));
  },
  pack(p) {
    const state = p.updating != null ? `<div class="bar sm"><i style="width:${p.updating}%"></i></div><span class="cat">Updating · simulated</span>`
      : p.state === 'update' ? `<span class="pill warn">Update available · 18 MB</span>` : `<span class="pill ok">${icon('check', 'sm')}Up to date</span>`;
    const confirm = this.confirm === p.id ? `<div class="confirm" role="alert"><span>Delete ${mbText(p.mb)}? You will need signal to get it back.</span>
        <div class="btn-row"><button class="btn ghost" data-act="keep" data-id="${p.id}">Keep</button>
        <button class="btn danger" data-act="del" data-id="${p.id}">${icon('trash', 'sm')}Delete</button></div></div>` : '';
    return `<div class="card pack ${p.fresh ? 'fresh' : ''}">
      <div class="pack-top"><div><span class="pack-name">${p.name}</span><span class="cat">${p.layers}</span>
        <span class="cat"><b>${mbText(p.mb)}</b> · saved ${p.date}</span></div></div>
      <div class="pack-state">${state}</div>
      ${confirm || `<div class="btn-row">
        ${p.state === 'update' && p.updating == null ? `<button class="btn ghost" data-act="update" data-id="${p.id}">${icon('refresh', 'sm')}Update</button>` : ''}
        <button class="btn ghost" data-act="map" data-id="${p.id}">${icon('map', 'sm')}On map</button>
        <button class="btn ghost" data-act="ask" data-id="${p.id}" aria-label="Delete ${p.name}">${icon('trash', 'sm')}Delete</button></div>`}
    </div>`;
  },
  act(a, id) {
    const p = Offline.packs.find(x => x.id === id);
    if (a === 'ask') this.confirm = id;
    if (a === 'keep') this.confirm = null;
    if (a === 'del') {
      Offline.packs = Offline.packs.filter(x => x !== p);
      this.confirm = null;
      App.toast(`${p.name} deleted · ${mbText(p.mb)} freed`, 'trash');
    }
    if (a === 'map') {
      App.go('map');
      Explore.M.fit(250, 400, 880, 1110);
      return App.toast(p.name.startsWith('Kepler') ? `Showing ${p.name}` : `${p.name} sits outside this concept's map`, 'map');
    }
    if (a === 'update') {
      p.updating = 0;
      const step = () => {
        p.updating += 12;
        if (p.updating >= 100) { p.updating = null; p.state = 'ok'; p.mb += 18; p.date = 'Today'; App.toast(`${p.name} updated`); }
        else setTimeout(step, 160);
        if (Offline.seg === 'storage' && App.tab === 'offline') this.render();
      };
      setTimeout(step, 160);
    }
    this.render();
  },
};
