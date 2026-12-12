/// <reference lib="webworker" />
import { readGpxFiles } from './gpxReader';

const ctx = self as unknown as DedicatedWorkerGlobalScope;
ctx.onmessage = async ({ data: files }: MessageEvent<File[]>) => {
  try { ctx.postMessage(await readGpxFiles(files)); }
  catch (e) { ctx.postMessage({ error: e instanceof Error ? e.message : 'Couldn’t read this GPX file.' }); }
};
