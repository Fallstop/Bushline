import { useEffect, useRef, useState } from 'react';
import { readArea, type Area } from '../offline/catalog';
import { exclusive } from '../offline/download';
import { inventory } from '../offline/jobs';
import { hasKit } from '../offline/kit';
import { Action } from './common';

type Status = {done: number; phase?: string};
function scan(area: Area, signal: AbortSignal, report: (value: Status) => void) {
  const worker = new Worker(new URL('../offline/check.worker.ts', import.meta.url), {type:'module'});
  return new Promise<{bad: number; routing: boolean}>((resolve,reject) => {
    signal.throwIfAborted();
    signal.addEventListener('abort',() => reject(signal.reason),{once:true});
    worker.onmessage = ({data}) => {
      if (data.failed) reject(Error('check'));
      else if (data.bad != null) resolve(data);
      else report(data);
    };
    worker.onerror = e => { e.preventDefault(); reject(Error('worker')); };
    worker.postMessage(area);
  }).finally(() => worker.terminate());
}

export function CheckMap({area,busy,repair}: {area: Area; busy: boolean; repair: (routing: boolean) => void}) {
  const task = useRef<AbortController | null>(null);
  const [progress,setProgress] = useState<Status>();
  const [message,setMessage] = useState('');
  useEffect(() => () => { task.current?.abort(); task.current = null; },[]);
  async function run() {
    if (task.current || busy) return;
    const ctrl = task.current = new AbortController();
    setProgress({done:0});
    setMessage('');
    try {
      const result = await exclusive(async () => {
        const saved = await readArea(area.id);
        if (saved?.updated !== area.updated) throw Error('changed');
        const report = await scan(area,ctrl.signal,setProgress);
        return { ...report, bad: report.bad > 0 || !await hasKit() };
      });
      if (task.current !== ctrl) return;
      if (result.bad || result.routing) {
        await inventory();
        if (task.current === ctrl) repair(result.routing);
      } else setMessage('All map files passed the check.');
    } catch {
      if (task.current !== ctrl) return;
      setMessage(ctrl.signal.aborted ? 'Check stopped.' : 'Couldn’t check every file. Reopen Offline maps and try again.');
      await inventory();
    } finally {
      if (task.current === ctrl) { task.current = null; setProgress(undefined); }
    }
  }
  return <div>
    {progress != null ? <div className="map-progress" role="status">
      <div className="t-label">{progress.phase || 'Checking map files'}</div>
      <progress max={area.bytes || 1} value={progress.phase ? undefined : progress.done} />
      <button className="t-label" onClick={() => task.current?.abort()}>Stop checking</button>
    </div> : <>
      <div className="actions"><Action icon="check" disabled={busy} onClick={() => void run()}>Check map files</Action></div>
      <p className="t-small" role="status">{message || 'Check saved tiles before heading out. No connection needed.'}</p>
    </>}
  </div>;
}
