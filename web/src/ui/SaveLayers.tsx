import { useEffect, useMemo, useState } from 'react';
import { useMap } from '../map/controller';
import { cellsOf } from '../map/credits';
import { addresses, layerBytes, payloads, planLayer, SPECS, storedTiles, type Layer, type LayerPlan } from '../offline/layers';
import type { Area } from '../offline/catalog';
import type { Quote } from '../offline/download';
import { bytesText, errorText } from '../offline/jobs';
import { Fact, Row, Switch } from './common';

const kinds = ['osm','satellite','aerial'] as const;
const hint = { osm:'Roads, tracks and place names', satellite:'Wide views and a backdrop for aerial photos',
  aerial:'Close-up photos, with satellite underneath' };

type Answer = { base: Quote; plan?: LayerPlan; bytes?: number; error?: string };

/** One independently cancellable quote per optional layer. Keep a finished
 * answer while toggling it or a neighbour, but never use it for a new shape. */
function useChoice(id: Layer, base: Quote | undefined, selected: boolean) {
  const layer = useMap(s => s.layers.get(id));
  const saved = base?.area.layers?.find(l => l.layer === id);
  const tiles = useMemo(() => base && !saved && addresses(id,layer,base.area.bounds,base.area.outline),[base,id,layer,saved]);
  const [answer, setAnswer] = useState<Answer>();
  const result = answer?.base === base ? answer : undefined;
  const needed = selected && !!tiles;
  useEffect(() => {
    if (!needed || !base || !tiles || !layer || result) return;
    const stop = new AbortController();
    const signal = stop.signal;
    const check = async () => {
      const set = await cellsOf(id,layer);
      signal.throwIfAborted();
      if (!set) throw Error('Couldn’t read the map index.');
      const plan = await planLayer(id,base.kit.release.release,layer,set,tiles,signal);
      const bytes = layerBytes(payloads([plan],await storedTiles()));
      if (!signal.aborted) setAnswer({base,plan,bytes});
    };
    check().catch(e => { if (!signal.aborted) setAnswer({base,error:errorText(e)}); });
    return () => stop.abort();
  },[needed,base,id,layer,result,tiles]);
  return { id, saved, available: !!tiles, selected: needed, result: needed ? result : undefined,
    retry: () => setAnswer(undefined) };
}

export function useLayerQuote(base: Quote | undefined, heightQuote: Quote | undefined, busy: boolean) {
  const [flags,set] = useState({osm:false,satellite:false,aerial:false});
  const osm = useChoice('osm',base,flags.osm);
  const satellite = useChoice('satellite',base,flags.satellite || flags.aerial);
  const aerial = useChoice('aerial',base,flags.aerial && !!(satellite.saved || satellite.available));
  const choices = [osm,satellite,aerial];
  const additions = choices.flatMap(c => c.result?.plan ?? []);
  let quote = heightQuote;
  if (additions.length && quote) {
    const layers = [...(quote.area.layers ?? []), ...additions];
    const bytes = quote.area.bytes + layerBytes(payloads(additions));
    quote = { ...quote, maps: quote.maps + choices.reduce((sum,c) => sum+(c.result?.bytes ?? 0),0),
      area: { ...quote.area, layers, bytes } };
  }
  const blocked = choices.some(c => c.selected && !c.result?.plan);
  const failed = choices.some(c => c.result?.error);
  const rows = choices.map(({id,saved,available,selected,result,retry}) => {
    const label = SPECS[id].title;
    if (saved) return <Fact key={id} k={label} v="Included" />;
    if (!available || (id === 'aerial' && !satellite.saved && !satellite.available)) return null;
    const detail = !selected ? hint[id] : result?.error || (result?.bytes === undefined ? 'Checking size…'
      : result.bytes ? bytesText(result.bytes) : 'Already stored');
    return <div key={id}>
      <Switch label={label} on={selected} detail={detail} disabled={busy} onChange={() => {
        const next = { ...flags, [id]: !selected };
        if (id === 'satellite' && selected) next.aerial = false;
        set(next);
      }} />
      {result?.error && <button className="full-action" onClick={retry}>Retry {label.toLowerCase()}</button>}
    </div>;
  });
  const options = <>
    {rows}
    {!rows[2] && <p className="t-small">Zoom in or draw a smaller area to include aerial photos.</p>}
  </>;
  return { quote, options, blocked, failed, reset: () => set({osm:false,satellite:false,aerial:false}) };
}

export function canAddLayers(area: Area) {
  return kinds.some(id => !area.layers?.some(l => l.layer === id) &&
    !!addresses(id,useMap.getState().layers.get(id),area.bounds,area.outline));
}

export function SavedLayers({area,show}: {area: Area; show: (osm: boolean) => void}) {
  if (!area.layers?.length) return null;
  const osm = area.layers.filter(l => l.layer === 'osm');
  const photos = area.layers.filter(l => l.layer !== 'osm');
  return <>
    {!!osm.length && <Row title="Open streets & paths" trail={bytesText(layerBytes(payloads(osm)))} onClick={() => show(true)} />}
    {!!photos.length && <Row title={photos.some(l => l.layer === 'aerial') ? 'Open aerial photos' : 'Open satellite'}
      trail={bytesText(layerBytes(payloads(photos)))} onClick={() => show(false)} />}
  </>;
}
