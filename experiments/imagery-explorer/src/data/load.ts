import type { Benchmark } from './types';
import { DataError, parseBenchmark } from './schema';

export type LoadFailure = { kind: 'missing' | 'network' | 'invalid'; title: string; detail: string };

export const BENCH_PATH = 'bench/benchmark.json';

export async function loadBenchmark(signal?: AbortSignal): Promise<Benchmark | LoadFailure> {
  const url = new URL(BENCH_PATH, document.baseURI);
  let res: Response;
  try {
    res = await fetch(url, { signal, cache: 'no-cache' });
  } catch {
    return { kind: 'network', title: 'Benchmark data could not be reached', detail: `The request for ${BENCH_PATH} failed before a response arrived. Check the connection and reload.` };
  }
  if (res.status === 404) {
    return { kind: 'missing', title: 'This build has no benchmark data', detail: `${BENCH_PATH} was not found. Build with the published bundle from data/imagery-lab/public; no results are shown without it.` };
  }
  if (!res.ok) {
    return { kind: 'network', title: 'Benchmark data could not be loaded', detail: `${BENCH_PATH} returned HTTP ${res.status}. Reload to try again.` };
  }
  let raw: unknown;
  try {
    raw = JSON.parse(await res.text());
  } catch {
    return { kind: 'invalid', title: 'Benchmark data is not valid JSON', detail: `${BENCH_PATH} could not be parsed. Republish the bundle; nothing from it is shown.` };
  }
  try {
    return parseBenchmark(raw, url);
  } catch (e) {
    if (e instanceof DataError) return { kind: 'invalid', title: 'Benchmark data does not match schema version 1', detail: e.message };
    throw e;
  }
}

export const isFailure = (v: Benchmark | LoadFailure): v is LoadFailure => 'kind' in v && 'title' in v;
