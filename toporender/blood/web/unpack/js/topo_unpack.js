// The zstd decoder in WebAssembly. Files take turns in one instance, whose memory has room for the largest both packed and
// unpacked. It goes, with that memory, when none has come for a while, or when a file stops it halfway.

let module;
let live, rest, file;

const REST_MS = 5000;

/** Fetch and compile the module, by default the one beside this file. A failure is not kept: the next call tries again. */
export function load(given) {
  return module ??= compiled(given).catch((err) => {
    module = undefined;
    throw err;
  });
}

async function compiled(given = new URL('topo_unpack_bg.wasm', import.meta.url)) {
  if (!(given instanceof URL)) return WebAssembly.compile(given);
  const res = await fetch(given);
  if (!res.ok) throw Error(`Decoder: HTTP ${res.status}`);
  const typed = res.headers.get('content-type')?.startsWith('application/wasm');
  return typed ? WebAssembly.compileStreaming(res) : WebAssembly.compile(await res.arrayBuffer());
}

const seen = (exports, at, len) => new Uint8Array(exports.memory.buffer, at >>> 0, len >>> 0);

async function begin() {
  const env = { unpack_reply(at, len) { file = seen(exports, at, len).slice().buffer; } };
  const { exports } = await WebAssembly.instantiate(await load(), { env });
  exports.__wasm_call_ctors?.();
  return exports;
}

const drop = () => { live = undefined; };

/** The file in a zstd frame, which must have `size` bytes. */
export async function unpack(frame, size) {
  clearTimeout(rest);
  try {
    const exports = await (live ??= begin()), at = exports.blood_alloc(frame.length, 16);
    if (!at) throw Error('No memory to unpack a file in');
    seen(exports, at, frame.length).set(frame);
    if (!exports.unpack_file(at, frame.length, size)) throw Error('A file could not be unpacked');
    exports.blood_free(at, frame.length);
    return file;
  } catch (err) {
    drop();
    throw err;
  } finally {
    file = undefined;
    clearTimeout(rest);
    rest = setTimeout(drop, REST_MS);
  }
}
