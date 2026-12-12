import { useEffect, useRef, useState } from 'react';
import { useLibrary } from '../../planner/library';
import { downloadBlob } from '../../planner/gpx';
import { archiveCount } from '../../planner/gpxArchive';
import type { ExportUpdate } from '../../planner/export.worker';
import { Action, PageHeader, Section, Switch } from '../common';

export default function ExportGpx() {
  const rows = useLibrary(s => s.rows);
  const [routes, setRoutes] = useState(true);
  const [walks, setWalks] = useState(true);
  const [places, setPlaces] = useState(true);
  const [status, setStatus] = useState('');
  const [error, setError] = useState('');
  const worker = useRef<Worker | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => () => { worker.current?.terminate(); worker.current = null; }, []);
  const walkCount = rows.filter(r => r.type === 'route' && r.walk).length;
  const placeCount = rows.filter(r => r.type === 'place').length;
  const routeCount = rows.length - walkCount - placeCount;
  const count = archiveCount((walks ? walkCount : 0) + (routes ? routeCount : 0),places ? placeCount : 0);
  const files = count === 1 ? '1 GPX file' : count + ' GPX files';

  function stop(message = '', failure = '') {
    worker.current?.terminate();
    worker.current = null;
    setBusy(false);
    setStatus(message);
    setError(failure);
  }

  function save() {
    if (worker.current || !count) return;
    const failure = 'Couldn’t prepare the ZIP. Try exporting fewer items or saving each track separately.';
    try {
      setBusy(true);
      setStatus('Preparing ' + files + '…');
      setError('');
      const job = worker.current = new Worker(new URL('../../planner/export.worker.ts',import.meta.url),{ type:'module' });
      job.onmessage = ({ data }: MessageEvent<ExportUpdate>) => {
        if (worker.current !== job) return;
        if ('error' in data) stop('',data.error);
        else if ('saved' in data) setStatus('Saving GPX files · ' + data.saved + ' of ' + count);
        else {
          try {
            downloadBlob(data.archive,'Bushline GPX.zip');
            stop('Your ZIP is ready. Check your browser’s downloads.');
          } catch { stop('',failure); }
        }
      };
      job.onerror = job.onmessageerror = () => { if (worker.current === job) stop('',failure); };
      job.postMessage(rows.filter(r => r.type === 'place' ? places : r.walk ? walks : routes));
    } catch { stop('',failure); }
  }

  return <>
    <div data-peek>
      <PageHeader title="Export GPX files" meta="Save a ZIP you can open on another device." />
      {status && <p role="status" className="t-body">{status}</p>}
      {error && <p role="alert" className="note warn">{error}</p>}
    </div>
    {busy ? <div className="actions"><Action onClick={() => stop('Export cancelled.')}>Cancel export</Action></div> : <>
      {!!routeCount && <Switch label={'Routes · ' + routeCount} on={routes} onChange={() => setRoutes(!routes)} />}
      {!!walkCount && <Switch label={'Walks · ' + walkCount} detail="Includes recorded times" on={walks} onChange={() => setWalks(!walks)} />}
      {!!placeCount && <Switch label={'Places · ' + placeCount} detail="Includes private notes" on={places} onChange={() => setPlaces(!places)} />}
      <div className="actions">
        <Action icon="download" primary disabled={!count} onClick={save}>Save ZIP</Action>
      </div>
      <Section title={count ? files : 'Choose what to include'}>
        <p className="t-body">Each route and walk gets its own file. Places are grouped together. The ZIP contains exact locations. Keep it private.</p>
      </Section>
      <Section title="On another device">
        <p className="t-body">Unzip the files, then choose Import GPX in the Library. Walks open as tracks and isolated fixes as places. Maps, layers and draft routes stay in this browser.</p>
      </Section>
    </>}
  </>;
}
