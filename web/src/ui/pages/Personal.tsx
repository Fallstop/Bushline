import { useEffect, useRef, useState } from 'react';
import { usePersonal, updateSheet, writeLayer, loadLayers, type Placement } from '../../custom/catalog';
import { bounds, corners, issue, provider, validCorners, type Layer, type Quad, type Sheet, type Tiles } from '../../custom/model';
import { localImage } from '../../custom/image';
import { parseCoordinates, type LngLat } from '../../lib/geo';
import { frame, imageFrame, useMap } from '../../map/controller';
import { bytesText } from '../../offline/jobs';
import { newId, RevisionChanged } from '../../planner/library';
import { useApp, type Page } from '../../state/store';
import { Action, PageHeader, Section } from '../common';
import { LayerSwitch } from '../PersonalLink';
import { collapse, inputFocus } from '../TripTools';
import '../personal.css';

function defaults() {
  return { id:newId(), name:'', credit:'', created:Date.now(), updated:0, visible:true, opacity:0.65 };
}
function explain(e: unknown) {
  return e instanceof RevisionChanged ? 'This layer changed in another tab. Reopen it to see the changes.'
    : 'Couldn’t update the layer. Check the available space in this browser.';
}
function show(sheet: Sheet) {
  collapse();
  frame(bounds(sheet.corners),19,84);
}
function align(draft: Placement) {
  usePersonal.setState({draft});
  useApp.getState().open({page:'align', id:draft.layer.id},'peek');
  if (!draft.blob) show(draft.layer);
}

function Opacity({ value, onChange }: { value: number; onChange: (v:number) => void }) {
  return <label className="opacity">
    <span>Opacity</span>
    <input aria-label="Opacity" type="range" min="5" max="100" step="1" value={Math.round(value*100)}
      aria-valuetext={Math.round(value*100)+'%'} onChange={e => onChange(Number(e.currentTarget.value)/100)} />
    <span>{Math.round(value*100)}%</span>
  </label>;
}

function TileForm({ layer, close }: { layer: Tiles; close: () => void }) {
  const [entry,set] = useState(layer);
  const [message,error] = useState('');
  const [busy,setBusy] = useState(false);
  const host = provider(entry.url);
  const name = entry.name.trim() || host || '';
  async function save() {
    if (busy) return;
    const row = { ...entry,name };
    const reason = host ? issue(row) : 'Use an HTTPS tile address with {z}, {x} and {y} once each.';
    if (reason) return error(reason);
    setBusy(true);
    try {
      await writeLayer(row);
      close();
    } catch (e) { error(explain(e)); }
    finally { setBusy(false); }
  }
  return <form className="tile-form" onSubmit={e => { e.preventDefault(); void save(); }}>
    <h2 className="t-title">{entry.updated ? 'Edit tile layer' : 'Add XYZ tiles'}</h2>
    <label className="entry">Tile URL
      <input className="field" type="text" inputMode="url" autoComplete="off" autoCapitalize="off" spellCheck={false}
        placeholder="https://example.org/{z}/{x}/{y}.png" value={entry.url}
        onChange={e => { set({...entry,url:e.currentTarget.value.trim()}); error(''); }} onFocus={inputFocus} />
    </label>
    <label className="entry">Layer name
      <input className="field" value={entry.name} maxLength={120} placeholder={host || 'My map'}
        onChange={e => set({...entry,name:e.currentTarget.value})} onFocus={inputFocus} />
    </label>
    <label className="entry">Map credit
      <input className="field" value={entry.credit} maxLength={120} placeholder="Provider or licence credit"
        onChange={e => set({...entry,credit:e.currentTarget.value})} onFocus={inputFocus} />
    </label>
    <div className="zoom-range">
      {(['min','max'] as const).map(key => <label className="entry" key={key}>{key === 'min' ? 'Minimum zoom' : 'Maximum zoom'}
        <input className="field" type="number" min="0" max="22" required value={Number.isFinite(entry[key]) ? entry[key] : ''}
          onFocus={inputFocus} onChange={e => set({...entry,[key]:e.currentTarget.valueAsNumber})} />
      </label>)}
    </div>
    <Opacity value={entry.opacity} onChange={opacity => set({...entry,opacity})} />
    <p className="t-small">Use a 256 px XYZ service that permits browser access. When visible, tiles are requested from {host || 'the provider'}, revealing your IP address and the area on screen. The URL is saved in this browser. Keep private keys out of it.</p>
    {message && <p className="note warn" role="alert">{message}</p>}
    <div className="actions trip-actions">
      <button type="submit" className="action primary" disabled={busy}>{entry.updated ? 'Save changes' : 'Add and show'}</button>
      <Action onClick={close} disabled={busy}>Cancel</Action>
    </div>
  </form>;
}

const latLon = ([x,y]: LngLat) => y.toFixed(7) + ', ' + x.toFixed(7);
function Corner({ index, quad, entry, set }: {
  index:number; quad:Quad; entry?:string; set: (v?:string) => void;
}) {
  const current = quad[index];
  const point = entry === undefined ? undefined : parseCoordinates(entry);
  const next = quad.slice() as Quad;
  if (point) next[index] = point;
  const valid = !!point && validCorners(next);
  const apply = () => {
    if (!valid) return;
    updateSheet({corners:next});
    set(undefined);
  };
  return <div className="map-corner">
    <label className="entry">{index+1} · {corners[index]}
      <input className="field" aria-label={corners[index]} value={entry ?? latLon(current)}
        onChange={e => set(e.currentTarget.value)} onFocus={inputFocus}
        onKeyDown={e => { if (e.key === 'Enter') apply(); }} />
    </label>
    {entry !== undefined && <div className="minor-actions">
      <button disabled={!valid} onClick={apply}>Apply corner</button>
      <button onClick={() => set(undefined)}>Reset</button>
      {!valid && <span className="t-small">{point ? 'This would fold the image.' : 'Enter lat, lon or NZTM.'}</span>}
    </div>}
  </div>;
}

function Alignment({ id }: { id: string }) {
  const draft = usePersonal(s => s.draft);
  const failure = usePersonal(s => s.problems[id]);
  const [busy,setBusy] = useState(false);
  const [message,error] = useState('');
  const [typed, setTyped] = useState(false);
  const [entries,setEntries] = useState<(string|undefined)[]>([]);
  const unfinished = entries.some(e => e !== undefined);
  const detent = useApp(s => s.detent);
  const sheet = draft?.layer;
  if (!draft || !sheet || sheet.id !== id) return <PageHeader title="Image unavailable" />;
  async function save() {
    if (!draft || busy || unfinished) return;
    const issueText = issue(draft.layer);
    if (issueText) return error(issueText);
    setBusy(true);
    try {
      await writeLayer(draft.layer,{blob:draft.blob});
      const app = useApp.getState();
      if (app.stack.at(-1)?.page === 'align' && usePersonal.getState().draft?.layer.id === id) app.back();
    } catch (e) { error(explain(e)); }
    finally { setBusy(false); }
  }
  function reset() {
    if (!sheet) return;
    try {
      const corners = imageFrame(sheet.width,sheet.height);
      if (!validCorners(corners)) return error('Move the view away from the date line.');
      error('');
      setEntries([]);
      updateSheet({corners});
      collapse();
    } catch (e) { error((e as Error).message); }
  }
  return <div className="align-layer">
    <div data-peek>
      <PageHeader title="Align image" meta="Drag the numbered corners onto the map." />
      <Opacity value={sheet.opacity} onChange={opacity => updateSheet({opacity})} />
      <div className="actions trip-actions">
        <Action primary icon="check" disabled={busy || !!failure || unfinished} onClick={() => void save()}>Save</Action>
        <Action icon="frame" onClick={() => show(sheet)}>Fit image</Action>
        <button className="detail-toggle action" onClick={() => useApp.getState().setDetent(detent === 'peek' ? 'half' : 'peek')}>
          {detent === 'peek' ? 'Details' : 'Map'}</button>
      </div>
      {(message || failure) && <p className="note warn" role="alert">{message || failure}</p>}
      {unfinished && <button className="full-action" onClick={() => { setTyped(true); inputFocus(); }}>Apply or reset the edited corners to save</button>}
    </div>
    <label className="entry">Layer name
      <input className="field" value={sheet.name} maxLength={120} onFocus={inputFocus}
        onChange={e => { updateSheet({name:e.currentTarget.value}); error(''); }} />
    </label>
    <p className="t-small">{sheet.width} × {sheet.height} px · {bytesText(sheet.bytes)} in this browser</p>
    <div className="minor-actions">
      <button onClick={reset}>Place in this view</button>
      <button aria-expanded={typed} onClick={() => setTyped(!typed)}>Enter coordinates</button>
    </div>
    {typed && <>
      <p className="t-small">Enter latitude, longitude or NZTM. Apply each corner before saving.</p>
      {corners.map((_,i) => <Corner index={i} key={i} quad={sheet.corners} entry={entries[i]}
        set={v => setEntries(old => { const next=old.slice(); next[i]=v; return next; })} />)}
    </>}
    <p className="note">This is an approximate overlay. Compare it with known features before using it.</p>
  </div>;
}

function PersonalLayers() {
  const {rows,ready,error,problems} = usePersonal();
  const file = useRef<HTMLInputElement>(null);
  const reading = useRef<AbortController | undefined>(undefined);
  const [busy,setBusy] = useState(false);
  const [message,warn] = useState('');
  const [edit,set] = useState<Tiles | undefined>();
  const mapReady = useMap(s => s.ready);
  useEffect(() => () => reading.current?.abort(), []);
  async function importImage(image: File) {
    const job = reading.current = new AbortController();
    setBusy(true);
    warn('');
    try {
      const {blob,width,height} = await localImage(image,job.signal);
      if (job.signal.aborted) return;
      const quad = imageFrame(width,height);
      if (!validCorners(quad)) return warn('Move the map away from the date line before adding an image.');
      const name = image.name.replace(/\.[^.]+$/, '').slice(0,120) || 'Map image';
      align({ layer:{ ...defaults(), kind:'image', name, width,height, bytes:blob.size, corners:quad },blob });
    } catch (e) {
      if (!job.signal.aborted) warn(e instanceof Error ? e.message : 'Can’t open this image.');
    } finally {
      if (!job.signal.aborted) setBusy(false);
    }
  }
  async function remove(layer: Layer) {
    if (!window.confirm('Delete “'+layer.name+'” from this browser?')) return;
    try { await writeLayer(layer,{remove:true}); }
    catch (e) { warn(explain(e)); }
  }
  return <div className="personal-layers">
    <div data-peek>
      <PageHeader title="Your layers" meta={rows.length ? rows.length + (rows.length === 1 ? ' layer' : ' layers') + ' on this device' : 'Add an image or a tile source'} />
      {!edit && <div className="actions trip-actions">
        <input ref={file} type="file" accept="image/jpeg,image/png,image/webp" hidden aria-label="Choose map image"
          onChange={e => {
            const input = e.currentTarget, chosen = input.files?.[0];
            input.value = '';
            if (chosen) void importImage(chosen);
          }} />
        <Action primary icon="plus" disabled={busy || !ready || !mapReady} onClick={() => file.current?.click()}>
          {busy ? 'Preparing…' : 'Add image'}</Action>
        <Action icon="layers" disabled={busy || !ready} onClick={() => {
          set({ ...defaults(), kind:'tiles', url:'',min:0,max:18 }); inputFocus();
        }}>Add tiles</Action>
      </div>}
    </div>
    {error && <p role="alert" className="note warn">{error} <button onClick={() => void loadLayers()}>Retry</button></p>}
    {message && <p role="alert" className="note warn">{message}</p>}
    {edit ? <TileForm layer={edit} close={() => set(undefined)} /> : <>
      {!rows.length && !busy && <Section title="Map images">
        <p className="t-body">Pan to the area first. Choose a cropped map as a PNG, JPEG or WebP, then line up its four corners. Saved images stay on this device and work offline.</p>
        <p className="t-small">Tile layers come from an online provider of your choice.</p>
      </Section>}
      {rows.map(l => <div key={l.id} className="personal-row">
        <LayerSwitch layer={l} />
        <div className="minor-actions">
          {l.kind === 'image' ? <>
            <button onClick={() => show(l)}>Show area</button>
            <button onClick={() => align({layer:l})}>Align image</button>
            <span className="t-small">{bytesText(l.bytes)}</span>
          </> : <button onClick={() => { set(l); inputFocus(); }}>Edit tiles</button>}
          {l.kind === 'tiles' && problems[l.id] && <button onClick={() => void writeLayer(l).catch(e => warn(explain(e)))}>Retry</button>}
          <button className="danger" onClick={() => void remove(l)}>Delete</button>
        </div>
      </div>)}
    </>}
  </div>;
}

export default function Personal({ page }: {page: Extract<Page,{page:'align'|'personal'}>}) {
  return page.page === 'align' ? <Alignment id={page.id} /> : <PersonalLayers />;
}
