// A national collection can take several frames to parse. Decode the two forms
// produced by the release tooling in batches, giving map tiles and search turns
// between them. All files have passed both hashes before reaching this point.
const releases = [
  { prefix:'{"features":[', next:'},{"geometry":', suffix:'],"type":"FeatureCollection"}' },
  { prefix:'{"type":"FeatureCollection","features":[', next:'},{"type":"Feature",', suffix:']}' },
];

function matches(bytes: Uint8Array, at: number, marker: string) {
  for (let j=0; j<marker.length; j++) if (bytes[at+j] !== marker.charCodeAt(j)) return false;
  return true;
}

/** Map each feature to an entry. The mapper must be pure as noncanonical data
 * can fall back to a single parse. Publish the resulting index only on success. */
export async function readFeatures<T, U>(body: ArrayBuffer, count: number, index: (f: T) => U): Promise<U[]> {
  const bytes = new Uint8Array(body), decoder = new TextDecoder();
  const all = (): U[] => JSON.parse(decoder.decode(bytes)).features.map(index);
  if (bytes.length < 1_500_000) return all();
  let n = bytes.length;
  while (n && (bytes[n-1] === 10 || bytes[n-1] === 13)) n--;
  const format = releases.find(f => matches(bytes,0,f.prefix) && matches(bytes,n-f.suffix.length,f.suffix));
  if (!format) return all();
  let start = format.prefix.length, t = performance.now();
  const end = n-format.suffix.length;
  const out: U[] = [];
  while (start < end) {
    // Only cut at an ASCII delimiter, never part-way through a UTF-8 sequence.
    let last = bytes.indexOf(125, start+256*1024);
    while (last !== -1 && !matches(bytes,last,format.next)) last = bytes.indexOf(125,last+1);
    const stop = last === -1 ? end : last+1;
    let part: T[];
    try {
      part = JSON.parse('[' + decoder.decode(bytes.subarray(start,stop)) + ']');
    } catch { return all(); }
    for (const f of part) out.push(index(f));
    start = stop+1;
    if (start < end && performance.now()-t >= 5) {
      await yieldTask();
      t = performance.now();
    }
  }
  return out.length === count ? out : all();
}

// Avoid the extra four-millisecond delay on nested timers.
function yieldTask() {
  return new Promise<void>(resolve => {
    const channel = new MessageChannel();
    channel.port1.onmessage = () => {
      channel.port1.close();
      channel.port2.close();
      resolve();
    };
    channel.port2.postMessage(null);
  });
}
